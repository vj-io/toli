package dev.toli.core.github

import java.io.IOException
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
}

data class Head(val sha: String, val etag: String?)
data class CommitInfo(val sha: String, val parents: List<String>, val tree: String, val message: String)
data class Pages(val url: String, val status: String?)
data class Issue(val number: Int, val title: String, val body: String, val association: String)

private class Raw(val status: Int, val etag: String?, val text: String) {
    val json: JsonElement get() = Json.parseToJsonElement(text)
    val obj: JsonObject get() = json as JsonObject
}

private fun JsonElement?.str(): String = (this as? JsonPrimitive)?.contentOrNull ?: ""
private operator fun JsonElement?.get(k: String): JsonElement? = (this as? JsonObject)?.get(k)

/**
 * The few GitHub REST calls Toli needs, over plain HttpURLConnection and the Git Data API (no git binary).
 * HttpURLConnection cannot send PATCH, and GitHub accepts POST for the one PATCH call used here (the ref update).
 * The token is sent only in the Authorization header and is in no message or toString().
 */
class GitHub(private val token: String, val api: String = "https://api.github.com") {
    override fun toString() = "GitHub($api)"

    private suspend fun call(method: String, path: String, body: JsonObject? = null, etag: String? = null, moved422: Boolean = false): Raw =
        withContext(Dispatchers.IO) {
            val conn = try { URL(api.trimEnd('/') + path).openConnection() as HttpURLConnection } catch (e: IOException) {
                throw GitHubError.Failed(0, "The GitHub address is not valid.")
            }
            try {
                conn.requestMethod = method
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
                val text = ((if (status < 400) conn.inputStream else conn.errorStream)?.use { it.readBytes() } ?: ByteArray(0)).toString(Charsets.UTF_8)
                if (status < 400) return@withContext Raw(status, conn.getHeaderField("ETag"), text)
                val message = runCatching { Json.parseToJsonElement(text)["message"].str() }.getOrDefault("").ifBlank { "GitHub answered $status." }
                throw when {
                    status == 401 -> GitHubError.Unauthorized()
                    status == 403 && conn.getHeaderField("X-RateLimit-Remaining") == "0" ->
                        GitHubError.RateLimited(conn.getHeaderField("X-RateLimit-Reset")?.toLongOrNull() ?: 0L)
                    status == 404 -> GitHubError.NotFound()
                    status == 409 -> GitHubError.Conflict()
                    status == 422 && moved422 -> GitHubError.Moved()
                    status == 422 -> GitHubError.Invalid(message)
                    else -> GitHubError.Failed(status, message)
                }
            } catch (e: IOException) {
                throw GitHubError.Failed(0, "The connection to GitHub was lost.")
            } finally { conn.disconnect() }
        }

    suspend fun user(): String = call("GET", "/user").obj["login"].str()

    /** Returns the full name, owner/name. The repository starts with one commit (auto_init) so it has a head. */
    suspend fun createRepo(name: String, private: Boolean = true): String =
        call("POST", "/user/repos", buildJsonObject { put("name", name); put("private", private); put("auto_init", true) }).obj["full_name"].str()

    /** The branch's head commit, or null when [etag] still matches (HTTP 304). */
    suspend fun head(full: String, branch: String = "main", etag: String? = null): Head? {
        val r = call("GET", "/repos/$full/git/ref/heads/$branch", etag = etag)
        return if (r.status == 304) null else Head(r.obj["object"]["sha"].str(), r.etag)
    }

    suspend fun commit(full: String, sha: String): CommitInfo {
        val o = call("GET", "/repos/$full/git/commits/$sha").obj
        return CommitInfo(
            o["sha"].str(),
            (o["parents"] as? JsonArray).orEmpty().map { it["sha"].str() },
            o["tree"]["sha"].str(),
            o["message"].str(),
        )
    }

    /** First-parent shas of [sha], nearest first, not including it. The commit list is in date order across all parents, so the chain is followed through a map. */
    suspend fun ancestors(full: String, sha: String, max: Int = 20): List<String> {
        val list = call("GET", "/repos/$full/commits?sha=$sha&per_page=${(max + 1).coerceAtMost(100)}").json as JsonArray
        val first = list.associate { it["sha"].str() to ((it["parents"] as? JsonArray)?.firstOrNull()["sha"].str()) }
        val out = ArrayList<String>()
        var at = first[sha]
        while (!at.isNullOrEmpty() && out.size < max) { out += at; at = first[at] }
        return out
    }

    /** Every file of a tree, path to UTF-8 text. */
    suspend fun files(full: String, treeSha: String): Map<String, String> {
        val tree = call("GET", "/repos/$full/git/trees/$treeSha?recursive=1").obj["tree"] as? JsonArray ?: return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (e in tree) if (e["type"].str() == "blob") {
            val b = call("GET", "/repos/$full/git/blobs/${e["sha"].str()}").obj["content"].str().replace("\n", "")
            out[e["path"].str()] = String(Base64.getDecoder().decode(b), Charsets.UTF_8)
        }
        return out
    }

    /**
     * One commit with exactly [files] (a tree without base_tree, so removed files disappear) on top of [parent], then the ref.
     * [newBranch] creates the branch; otherwise [branch] is moved, and a refused move is [GitHubError.Moved]. Returns the commit sha.
     */
    suspend fun write(full: String, branch: String, parent: String, files: Map<String, String>, message: String, newBranch: Boolean = false): String {
        val blobs = files.map { (path, text) ->
            path to call("POST", "/repos/$full/git/blobs", buildJsonObject { put("content", text); put("encoding", "utf-8") }).obj["sha"].str()
        }
        val tree = call("POST", "/repos/$full/git/trees", buildJsonObject {
            putJsonArray("tree") { blobs.forEach { (p, s) -> add(buildJsonObject { put("path", p); put("mode", "100644"); put("type", "blob"); put("sha", s) }) } }
        }).obj["sha"].str()
        val commit = call("POST", "/repos/$full/git/commits", buildJsonObject {
            put("message", message); put("tree", tree); putJsonArray("parents") { add(parent) }
        }).obj["sha"].str()
        if (newBranch) call("POST", "/repos/$full/git/refs", buildJsonObject { put("ref", "refs/heads/$branch"); put("sha", commit) })
        else call("POST", "/repos/$full/git/refs/heads/$branch", buildJsonObject { put("sha", commit); put("force", false) }, moved422 = true)
        return commit
    }

    /** A commit status in the context `toli/proved`. */
    suspend fun status(full: String, sha: String, state: String, description: String) {
        call("POST", "/repos/$full/statuses/$sha", buildJsonObject { put("state", state); put("description", description.take(140)); put("context", "toli/proved") })
    }

    /** Turns Pages on for main; a 409 means it already is, so the site is read instead. Returns the site address. */
    suspend fun enablePages(full: String): String = try {
        call("POST", "/repos/$full/pages", buildJsonObject { putJsonObject("source") { put("branch", "main"); put("path", "/") } }).obj["html_url"].str()
    } catch (e: GitHubError.Conflict) { pages(full).url }

    suspend fun pages(full: String): Pages {
        val o = call("GET", "/repos/$full/pages").obj
        return Pages(o["html_url"].str(), (o["status"] as? JsonPrimitive)?.contentOrNull)
    }

    /** Open issues with [label]. Pull requests share this list on GitHub and are left out. */
    suspend fun issues(full: String, label: String = "toli"): List<Issue> =
        (call("GET", "/repos/$full/issues?labels=$label&state=open&per_page=100").json as JsonArray)
            .filter { it["pull_request"] == null }
            .map { Issue((it["number"] as JsonPrimitive).content.toInt(), it["title"].str(), it["body"].str(), it["author_association"].str()) }

    suspend fun comment(full: String, number: Int, body: String) {
        call("POST", "/repos/$full/issues/$number/comments", buildJsonObject { put("body", body) })
    }

    /** Opens a pull request from [head] into [base] and returns its number. */
    suspend fun pull(full: String, head: String, title: String, body: String, base: String = "main"): Int =
        (call("POST", "/repos/$full/pulls", buildJsonObject { put("title", title); put("head", head); put("base", base); put("body", body) }).obj["number"] as JsonPrimitive).content.toInt()
}
