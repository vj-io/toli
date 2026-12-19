package dev.toli.core.github

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Why a GitHub call failed. Messages never contain the token. */
sealed class GitHubError(message: String) : Exception(message) {
    class Unauthorized : GitHubError("GitHub refused the sign-in.")
    /** The ref update was not a fast-forward: re-read the head. Never shown to the person. */
    class Moved : GitHubError("The branch moved on GitHub.")
    class RateLimited(val resetAt: Long) : GitHubError("GitHub's request limit is used up.")
    class NotFound : GitHubError("GitHub could not find it.")
    class Conflict : GitHubError("GitHub reports a conflict.")
    class Invalid(message: String) : GitHubError(message)
    class Failed(val status: Int, message: String) : GitHubError(message)
    /** A file Toli will not import (symlink, submodule, binary, too large, truncated tree). [reason] is fixed English that names the path. */
    class Unsupported(val reason: String) : GitHubError(reason)
}

data class Head(val sha: String, val etag: String?)
data class CommitInfo(val sha: String, val parents: List<String>, val tree: String, val message: String)
data class Pages(val url: String, val status: String?)
data class Issue(val number: Int, val title: String, val body: String, val association: String)

private const val NOT_UNDERSTOOD = "GitHub's answer was not understood."
private const val MAX_BODY = 5 * 1024 * 1024
private const val MAX_FILE = 1024 * 1024
/** A whole request, answer included: a body that trickles in never trips the read timeout. */
private const val TOTAL_MS = 60_000L

private class Raw(val status: Int, val etag: String?, val text: String) {
    fun bad(): Nothing = throw GitHubError.Failed(status, NOT_UNDERSTOOD)
    val json: JsonElement get() = try { Json.parseToJsonElement(text) } catch (e: Exception) { bad() }
    val obj: JsonObject get() = json as? JsonObject ?: bad()
    val arr: JsonArray get() = json as? JsonArray ?: bad()
    /** A field that must be there and not blank. */
    fun must(e: JsonElement?): String = e.str().ifBlank { bad() }
    fun int(e: JsonElement?): Int = (e as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: bad()
}

private fun JsonElement?.str(): String = (this as? JsonPrimitive)?.contentOrNull ?: ""
private operator fun JsonElement?.get(k: String): JsonElement? = (this as? JsonObject)?.get(k)

/**
 * The few GitHub REST calls Toli needs, over plain HttpURLConnection and the Git Data API (no git binary).
 * HttpURLConnection cannot send PATCH, and GitHub accepts POST for the one PATCH call used here (the ref update).
 * The token is sent only in the Authorization header and is in no message or toString().
 */
/** The calls the sync loop makes, so its tests can run against an in-memory repository. [GitHub] is the real one. */
interface GitHubApi {
    suspend fun createRepo(name: String, private: Boolean = true): String
    suspend fun head(full: String, branch: String = "main", etag: String? = null): Head?
    suspend fun commit(full: String, sha: String): CommitInfo
    suspend fun ancestors(full: String, sha: String, max: Int = 20): List<String>
    suspend fun files(full: String, treeSha: String): Map<String, String>
    suspend fun write(full: String, branch: String, parent: String, files: Map<String, String>, message: String, newBranch: Boolean = false): String
    suspend fun status(full: String, sha: String, state: String, description: String)
    suspend fun enablePages(full: String): String
    suspend fun pages(full: String): Pages
    suspend fun issues(full: String, label: String = "toli"): List<Issue>
    suspend fun comment(full: String, number: Int, body: String)
    suspend fun pull(full: String, head: String, title: String, body: String, base: String = "main"): Int
}

class GitHub(private val token: String, val api: String = "https://api.github.com", private val deadlineMs: Long = TOTAL_MS) : GitHubApi {
    override fun toString() = "GitHub($api)"

    private suspend fun call(method: String, path: String, body: JsonObject? = null, etag: String? = null, moved422: Boolean = false): Raw =
        withContext(Dispatchers.IO) {
            val conn = try { URL(api.trimEnd('/') + path).openConnection() as HttpURLConnection } catch (e: IOException) {
                throw GitHubError.Failed(0, "The GitHub address is not valid.")
            }
            val deadline = System.nanoTime() + deadlineMs * 1_000_000
            try {
                conn.requestMethod = method
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 20_000
                conn.readTimeout = 20_000
                conn.setRequestProperty("Authorization", "Bearer $token")
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                conn.setRequestProperty("User-Agent", "Toli")
                if (etag != null) conn.setRequestProperty("If-None-Match", etag)
                if (body != null) {
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.outputStream.use { it.write(body.toString().toByteArray()) }
                }
                val status = conn.responseCode
                if (status == 304) return@withContext Raw(304, conn.getHeaderField("ETag"), "")
                if (status in 300..399) throw GitHubError.Failed(status, "GitHub moved this repository.")
                val bytes = (if (status < 400) conn.inputStream else conn.errorStream)?.use { body(it, deadline) } ?: ByteArray(0)
                if (bytes.size > MAX_BODY) throw GitHubError.Failed(0, "GitHub's answer was too large.")
                val text = bytes.toString(Charsets.UTF_8)
                if (status < 400) return@withContext Raw(status, conn.getHeaderField("ETag"), text)
                // A 422 often gives its reason only in errors[] ("name already exists on this account"), so those messages are kept too.
                val message = runCatching {
                    val j = Json.parseToJsonElement(text)
                    (listOf(j["message"].str()) + (j["errors"] as? JsonArray).orEmpty().map { it["message"].str() }).filter { it.isNotBlank() }.joinToString(" ")
                }.getOrDefault("").ifBlank { "GitHub answered $status." }
                throw when {
                    status == 401 -> GitHubError.Unauthorized()
                    status == 403 && conn.getHeaderField("X-RateLimit-Remaining") == "0" ->
                        GitHubError.RateLimited(conn.getHeaderField("X-RateLimit-Reset")?.toLongOrNull() ?: (now() + 60))
                    status == 429 || status == 403 && conn.getHeaderField("Retry-After") != null ->
                        GitHubError.RateLimited(now() + (conn.getHeaderField("Retry-After")?.trim()?.toLongOrNull()?.takeIf { it >= 0 } ?: 60))
                    status == 404 -> GitHubError.NotFound()
                    status == 409 -> GitHubError.Conflict()
                    status == 422 && moved422 && Regex("fast.forward", RegexOption.IGNORE_CASE).containsMatchIn(message) -> GitHubError.Moved()
                    status == 422 -> GitHubError.Invalid(message)
                    else -> GitHubError.Failed(status, message)
                }
            } catch (e: IOException) {
                throw GitHubError.Failed(0, "The connection to GitHub was lost.")
            } finally { conn.disconnect() }
        }

    /** At most MAX_BODY + 1 bytes, read in chunks so the deadline is looked at between them; the one read that is waiting is cut by the read timeout. */
    private fun body(input: InputStream, deadline: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        while (out.size() <= MAX_BODY) {
            val n = input.read(chunk, 0, minOf(chunk.size, MAX_BODY + 1 - out.size()))
            if (n < 0) break
            out.write(chunk, 0, n)
            if (System.nanoTime() > deadline) throw GitHubError.Failed(0, "GitHub took too long to answer.")
        }
        return out.toByteArray()
    }

    private fun now() = System.currentTimeMillis() / 1000

    suspend fun user(): String = call("GET", "/user").let { it.must(it.obj["login"]) }

    /** Returns the full name, owner/name. The repository starts with one commit (auto_init) so it has a head. */
    override suspend fun createRepo(name: String, private: Boolean): String =
        call("POST", "/user/repos", buildJsonObject { put("name", name); put("private", private); put("auto_init", true) }).let { it.must(it.obj["full_name"]) }

    /** The branch's head commit, or null when [etag] still matches (HTTP 304). */
    override suspend fun head(full: String, branch: String, etag: String?): Head? {
        val r = call("GET", "/repos/$full/git/ref/heads/$branch", etag = etag)
        return if (r.status == 304) null else Head(r.must(r.obj["object"]["sha"]), r.etag)
    }

    override suspend fun commit(full: String, sha: String): CommitInfo {
        val r = call("GET", "/repos/$full/git/commits/$sha")
        val o = r.obj
        return CommitInfo(
            r.must(o["sha"]),
            (o["parents"] as? JsonArray ?: r.bad()).map { r.must(it["sha"]) },
            r.must(o["tree"]["sha"]),
            o["message"].str(),
        )
    }

    /** First-parent shas of [sha], nearest first, not including it: one commit read per step, at most [max], stopping at a root. */
    override suspend fun ancestors(full: String, sha: String, max: Int): List<String> {
        val out = ArrayList<String>()
        var at = sha
        while (out.size < max) {
            at = commit(full, at).parents.firstOrNull() ?: break
            out += at
        }
        return out
    }

    /**
     * Every file of a tree, path to UTF-8 text. Anything Toli cannot carry through unchanged is [GitHubError.Unsupported]:
     * a truncated tree, a submodule, a symlink, a file over 1 MB, a file that is not UTF-8. The tree is checked whole, in tree order, before any file is downloaded.
     */
    override suspend fun files(full: String, treeSha: String): Map<String, String> {
        val r = call("GET", "/repos/$full/git/trees/$treeSha?recursive=1")
        val o = r.obj
        if ((o["truncated"] as? JsonPrimitive)?.contentOrNull == "true") throw GitHubError.Unsupported("The file list is too large to read.")
        val blobs = ArrayList<Pair<String, String>>()
        for (e in o["tree"] as? JsonArray ?: r.bad()) {
            val path = r.must(e["path"])
            val mode = e["mode"].str()
            when {
                e["type"].str() == "tree" -> continue
                e["type"].str() == "commit" || mode == "160000" -> throw GitHubError.Unsupported("$path is a submodule.")
                mode == "120000" -> throw GitHubError.Unsupported("$path is a symbolic link.")
                mode != "100644" && mode != "100755" -> throw GitHubError.Unsupported("$path is not an ordinary file.")
                ((e["size"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L) > MAX_FILE -> throw GitHubError.Unsupported("$path is over 1 MB.")
            }
            blobs += path to r.must(e["sha"])
        }
        val out = LinkedHashMap<String, String>()
        for ((path, sha) in blobs) {
            val b = call("GET", "/repos/$full/git/blobs/$sha")
            val bytes = try { Base64.getDecoder().decode(((b.obj["content"] as? JsonPrimitive)?.takeIf { it.isString } ?: b.bad()).content.replace("\n", "")) } catch (e: IllegalArgumentException) { b.bad() }
            if (bytes.size > MAX_FILE) throw GitHubError.Unsupported("$path is over 1 MB.")
            out[path] = try {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
            } catch (e: CharacterCodingException) { throw GitHubError.Unsupported("$path is not a text file.") }
        }
        return out
    }

    /**
     * One commit with exactly [files] (a tree without base_tree, so removed files disappear) on top of [parent], then the ref.
     * [newBranch] creates the branch; otherwise [branch] is moved, and a refused move is [GitHubError.Moved]. Returns the commit sha.
     */
    override suspend fun write(full: String, branch: String, parent: String, files: Map<String, String>, message: String, newBranch: Boolean): String {
        val blobs = files.map { (path, text) ->
            path to call("POST", "/repos/$full/git/blobs", buildJsonObject { put("content", text); put("encoding", "utf-8") }).let { it.must(it.obj["sha"]) }
        }
        val tree = call("POST", "/repos/$full/git/trees", buildJsonObject {
            putJsonArray("tree") { blobs.forEach { (p, s) -> add(buildJsonObject { put("path", p); put("mode", "100644"); put("type", "blob"); put("sha", s) }) } }
        }).let { it.must(it.obj["sha"]) }
        val commit = call("POST", "/repos/$full/git/commits", buildJsonObject {
            put("message", message); put("tree", tree); putJsonArray("parents") { add(parent) }
        }).let { it.must(it.obj["sha"]) }
        if (newBranch) call("POST", "/repos/$full/git/refs", buildJsonObject { put("ref", "refs/heads/$branch"); put("sha", commit) })
        else call("POST", "/repos/$full/git/refs/heads/$branch", buildJsonObject { put("sha", commit); put("force", false) }, moved422 = true)
        return commit
    }

    /** A commit status in the context `toli/proved`. */
    override suspend fun status(full: String, sha: String, state: String, description: String) {
        call("POST", "/repos/$full/statuses/$sha", buildJsonObject { put("state", state); put("description", description.take(140).dropLastWhile { it.isHighSurrogate() }); put("context", "toli/proved") })
    }

    /** Turns Pages on for main and returns the site address. Pages that is on already is [GitHubError.Conflict] (409): read it with [pages]. */
    override suspend fun enablePages(full: String): String =
        call("POST", "/repos/$full/pages", buildJsonObject { putJsonObject("source") { put("branch", "main"); put("path", "/") } }).let { it.must(it.obj["html_url"]) }

    override suspend fun pages(full: String): Pages {
        val r = call("GET", "/repos/$full/pages")
        return Pages(r.must(r.obj["html_url"]), (r.obj["status"] as? JsonPrimitive)?.contentOrNull)
    }

    /** Open issues with [label]. Pull requests share this list on GitHub and are left out. */
    override suspend fun issues(full: String, label: String): List<Issue> {
        val r = call("GET", "/repos/$full/issues?labels=$label&state=open&per_page=100")
        return r.arr.map { it as? JsonObject ?: r.bad() }.filter { it["pull_request"] == null }
            .map { Issue(r.int(it["number"]), r.must(it["title"]), it["body"].str(), it["author_association"].str()) }
    }

    override suspend fun comment(full: String, number: Int, body: String) {
        call("POST", "/repos/$full/issues/$number/comments", buildJsonObject { put("body", body) })
    }

    /** Opens a pull request from [head] into [base] and returns its number. */
    override suspend fun pull(full: String, head: String, title: String, body: String, base: String): Int {
        val r = call("POST", "/repos/$full/pulls", buildJsonObject { put("title", title); put("head", head); put("base", base); put("body", body) })
        return r.int(r.obj["number"])
    }
}
