package dev.toli.core.github

import dev.toli.core.model.Req
import dev.toli.core.model.Resp
import dev.toli.core.model.TestServer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Recorded GitHub responses (see core/src/test/resources/github), served unchanged. Content-Length is dropped because the recorder replaced some text. */
private fun raw(name: String): String = GitHubTest::class.java.getResource("/github/$name.http")!!.readText()
private fun fx(name: String): Resp {
    val (head, body) = raw(name).split(Regex("\r?\n\r?\n"), limit = 2)
    val lines = head.split(Regex("\r?\n"))
    val status = lines[0].split(' ')[1].toInt()
    val headers = lines.drop(1).associate { it.substringBefore(':') to it.substringAfter(':').trim() }
        .filterKeys { it.lowercase() !in setOf("content-length", "transfer-encoding", "content-encoding", "connection") }
    return Resp(status, headers, listOf(body.toByteArray()), gapMs = 0)
}
private fun fxBody(name: String) = raw(name).split(Regex("\r?\n\r?\n"), limit = 2)[1]
private fun fxSha(name: String) = Json.parseToJsonElement(fxBody(name)).jsonObject["sha"]!!.jsonPrimitive.content

/** Answers "METHOD path" with the listed fixtures in turn; anything else is a 500 so a stray call fails the test. */
private class Fake(vararg routes: Pair<String, List<Resp>>) : AutoCloseable {
    private val table = routes.toMap()
    private val used = ConcurrentHashMap<String, AtomicInteger>()
    val server = TestServer { r: Req ->
        val k = "${r.method} ${r.path}"
        val list = table[k]
        if (list == null) Resp(500, "{\"message\":\"unexpected $k\"}")
        else list[used.getOrPut(k) { AtomicInteger() }.getAndIncrement().coerceAtMost(list.size - 1)]
    }
    val gh = GitHub(TOKEN, server.url)
    val calls get() = server.requests.map { "${it.method} ${it.path}" }
    override fun close() = server.close()
}
private fun fake(vararg routes: Pair<String, String>) = Fake(*routes.map { it.first to listOf(fx(it.second)) }.toTypedArray())
private const val TOKEN = "ghp_SECRET_token_123"
private const val REPO = "vj-io/toli-github-test"
private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject

class GitHubTest {
    @Test fun userAndHeaders() = fake("GET /user" to "03-get-user").use { f ->
        assertEquals("vj-io", runBlocking { f.gh.user() })
        val h = f.server.requests.single().headers
        assertEquals("Bearer $TOKEN", h["authorization"])
        assertEquals("application/vnd.github+json", h["accept"])
        assertEquals("2022-11-28", h["x-github-api-version"])
        assertEquals("Toli", h["user-agent"])
    }

    @Test fun createRepoSendsAutoInitAndReturnsFullName() = fake("POST /user/repos" to "01-create-repo").use { f ->
        assertEquals(REPO, runBlocking { f.gh.createRepo("toli-github-test") })
        val b = obj(f.server.requests.single().body)
        assertEquals("toli-github-test", b["name"]!!.jsonPrimitive.content)
        assertEquals("true", b["private"]!!.jsonPrimitive.content)
        assertEquals("true", b["auto_init"]!!.jsonPrimitive.content)
    }

    @Test fun existingRepoNameIsInvalidWithGitHubsMessage() = fake("POST /user/repos" to "02-create-repo-exists").use { f ->
        val e = assertFailsWith<GitHubError.Invalid> { runBlocking { f.gh.createRepo("toli-github-test") } }
        assertTrue("Repository creation failed" in e.message!!)
    }

    @Test fun headReturnsShaAndEtag() = fake("GET /repos/$REPO/git/ref/heads/main" to "04-get-ref-main").use { f ->
        val h = runBlocking { f.gh.head(REPO) }!!
        assertEquals("6b8931e85aa39a85550c6c4d9b19cb4c2e83ad5f", h.sha)
        assertTrue(h.etag!!.contains("df6b2c28"))
        assertNull(f.server.requests.single().headers["if-none-match"])
    }

    @Test fun head304IsNullAndSendsIfNoneMatch() = fake("GET /repos/$REPO/git/ref/heads/main" to "05-get-ref-main-304").use { f ->
        assertNull(runBlocking { f.gh.head(REPO, etag = "W/\"abc\"") })
        assertEquals("W/\"abc\"", f.server.requests.single().headers["if-none-match"])
    }

    @Test fun commitParsesParentsTreeAndMessage() = fake("GET /repos/$REPO/git/commits/6b89" to "06-get-commit").use { f ->
        val c = runBlocking { f.gh.commit(REPO, "6b89") }
        assertEquals(CommitInfo("6b8931e85aa39a85550c6c4d9b19cb4c2e83ad5f", emptyList(), "63e55528dee8e08f2efbd6bf8ab8fd9b93f61a64", "Initial commit"), c)
    }

    @Test fun ancestorsFollowFirstParentsNearestFirst() = fake("GET /repos/$REPO/commits?sha=4716755bc55d4876cc4fcdb31999ad610d025c07&per_page=21" to "14-list-commits").use { f ->
        val a = runBlocking { f.gh.ancestors(REPO, "4716755bc55d4876cc4fcdb31999ad610d025c07") }
        assertEquals(listOf("bdeee85da4f4ff3254c8d66c09379bc1f17993dc", "6b8931e85aa39a85550c6c4d9b19cb4c2e83ad5f"), a)
    }

    @Test fun ancestorsStopAtMax() = fake("GET /repos/$REPO/commits?sha=4716755bc55d4876cc4fcdb31999ad610d025c07&per_page=2" to "14-list-commits").use { f ->
        assertEquals(listOf("bdeee85da4f4ff3254c8d66c09379bc1f17993dc"), runBlocking { f.gh.ancestors(REPO, "4716755bc55d4876cc4fcdb31999ad610d025c07", max = 1) })
    }

    @Test fun filesReadsTreeThenDecodesBase64Blobs() = fake(
        "GET /repos/$REPO/git/trees/63e5?recursive=1" to "07-get-tree-recursive",
        "GET /repos/$REPO/git/blobs/212d27d9cef232e3e548ec73e69cc558ce8a9a05" to "08-get-blob",
    ).use { f ->
        assertEquals(mapOf("README.md" to "# toli-github-test"), runBlocking { f.gh.files(REPO, "63e5") })
    }

    @Test fun writeSendsBlobsThenTreeWithoutBaseTreeThenCommitThenRefUpdateAsPost() = Fake(
        "POST /repos/$REPO/git/blobs" to listOf(fx("09-create-blob-index"), fx("09b-create-blob-style"), fx("09c-create-blob-app")),
        "POST /repos/$REPO/git/trees" to listOf(fx("10-create-tree")),
        "POST /repos/$REPO/git/commits" to listOf(fx("11-create-commit")),
        "POST /repos/$REPO/git/refs/heads/main" to listOf(fx("12-update-ref-main")),
    ).use { f ->
        val sha = runBlocking { f.gh.write(REPO, "main", "6b89", linkedMapOf("index.html" to "<p>hi</p>", "style.css" to "p{}", "app.js" to "x=1"), "Version 1") }
        assertEquals(fxSha("11-create-commit"), sha)
        val p = "/repos/$REPO/git"
        assertEquals(listOf("POST $p/blobs", "POST $p/blobs", "POST $p/blobs", "POST $p/trees", "POST $p/commits", "POST $p/refs/heads/main"), f.calls)
        val rq = f.server.requests
        assertEquals("<p>hi</p>", obj(rq[0].body)["content"]!!.jsonPrimitive.content)
        assertEquals("utf-8", obj(rq[0].body)["encoding"]!!.jsonPrimitive.content)
        val tree = obj(rq[3].body)
        assertFalse("base_tree" in tree)
        val entries = tree["tree"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf("index.html", "style.css", "app.js"), entries.map { it["path"]!!.jsonPrimitive.content })
        assertEquals(listOf(fxSha("09-create-blob-index"), fxSha("09b-create-blob-style"), fxSha("09c-create-blob-app")), entries.map { it["sha"]!!.jsonPrimitive.content })
        assertEquals("100644", entries[0]["mode"]!!.jsonPrimitive.content)
        val c = obj(rq[4].body)
        assertEquals("Version 1", c["message"]!!.jsonPrimitive.content)
        assertEquals(fxSha("10-create-tree"), c["tree"]!!.jsonPrimitive.content)
        assertEquals(listOf("6b89"), c["parents"]!!.jsonArray.map { it.jsonPrimitive.content })
        val r = obj(rq[5].body)
        assertEquals(fxSha("11-create-commit"), r["sha"]!!.jsonPrimitive.content)
        assertEquals("false", r["force"]!!.jsonPrimitive.content)
    }

    @Test fun writeToNewBranchPostsRefs() = Fake(
        "POST /repos/$REPO/git/blobs" to listOf(fx("09-create-blob-index")),
        "POST /repos/$REPO/git/trees" to listOf(fx("10-create-tree")),
        "POST /repos/$REPO/git/commits" to listOf(fx("11-create-commit")),
        "POST /repos/$REPO/git/refs" to listOf(fx("16-create-ref-branch")),
    ).use { f ->
        runBlocking { f.gh.write(REPO, "toli/issue-1", "6b89", mapOf("a" to "b"), "Fix", newBranch = true) }
        assertEquals("POST /repos/$REPO/git/refs", f.calls.last())
        val r = obj(f.server.requests.last().body)
        assertEquals("refs/heads/toli/issue-1", r["ref"]!!.jsonPrimitive.content)
        assertEquals(fxSha("11-create-commit"), r["sha"]!!.jsonPrimitive.content)
    }

    @Test fun refUpdateThatIsNotFastForwardIsMoved() = Fake(
        "POST /repos/$REPO/git/blobs" to listOf(fx("09-create-blob-index")),
        "POST /repos/$REPO/git/trees" to listOf(fx("10-create-tree")),
        "POST /repos/$REPO/git/commits" to listOf(fx("11-create-commit")),
        "POST /repos/$REPO/git/refs/heads/main" to listOf(fx("13h-update-ref-main-not-ff")),
    ).use { f ->
        assertFailsWith<GitHubError.Moved> { runBlocking { f.gh.write(REPO, "main", "6b89", mapOf("a" to "b"), "x") } }
    }

    @Test fun statusPostsStateDescriptionAndContext() = fake("POST /repos/$REPO/statuses/4716755" to "15-create-status").use { f ->
        runBlocking { f.gh.status(REPO, "4716755", "success", "Proved on a real phone") }
        val b = obj(f.server.requests.single().body)
        assertEquals("success", b["state"]!!.jsonPrimitive.content)
        assertEquals("Proved on a real phone", b["description"]!!.jsonPrimitive.content)
        assertEquals("toli/proved", b["context"]!!.jsonPrimitive.content)
    }

    @Test fun enablePagesPostsSourceAndReturnsSiteUrl() = fake("POST /repos/$REPO/pages" to "24-create-pages").use { f ->
        assertEquals("https://vj-io.github.io/toli-github-test/", runBlocking { f.gh.enablePages(REPO) })
        val s = obj(f.server.requests.single().body)["source"]!!.jsonObject
        assertEquals("main", s["branch"]!!.jsonPrimitive.content)
        assertEquals("/", s["path"]!!.jsonPrimitive.content)
    }

    @Test fun pagesNotEnabledIsNotFound() = fake("GET /repos/$REPO/pages" to "23-get-pages").use { f ->
        assertFailsWith<GitHubError.NotFound> { runBlocking { f.gh.pages(REPO) } }
    }

    // No recorded GET /pages 200 exists; the 201 answer to enabling Pages has the same shape.
    @Test fun pagesReadsUrlAndNullStatus() = fake("GET /repos/$REPO/pages" to "24-create-pages").use { f ->
        assertEquals(Pages("https://vj-io.github.io/toli-github-test/", null), runBlocking { f.gh.pages(REPO) })
    }

    @Test fun issuesAskForLabelAndEmptyListIsEmpty() = fake("GET /repos/$REPO/issues?labels=toli&state=open&per_page=100" to "19-list-issues").use { f ->
        assertEquals(emptyList(), runBlocking { f.gh.issues(REPO) })
        assertEquals(1, f.calls.size)
    }

    // The recorded lists are empty. Issue 18 (a real issue) is served alone, then again with the "pull_request" key GitHub adds to pull requests in this list.
    @Test fun issuesDropPullRequests() {
        val issue = fxBody("18-create-issue").trim()
        val pr = issue.replaceFirst("{", "{\"pull_request\":{\"url\":\"x\"},").replace("\"number\":1,", "\"number\":2,")
        Fake("GET /repos/$REPO/issues?labels=toli&state=open&per_page=100" to listOf(Resp(200, "[$issue,$pr]"))).use { f ->
            assertEquals(listOf(Issue(1, "Add a Clear button", "A button that empties every field.", "OWNER")), runBlocking { f.gh.issues(REPO) })
        }
    }

    @Test fun commentPostsBody() = fake("POST /repos/$REPO/issues/1/comments" to "20-create-comment").use { f ->
        runBlocking { f.gh.comment(REPO, 1, "Toli is working on this.") }
        assertEquals("Toli is working on this.", obj(f.server.requests.single().body)["body"]!!.jsonPrimitive.content)
    }

    @Test fun pullPostsHeadBaseTitleBodyAndReturnsNumber() = fake("POST /repos/$REPO/pulls" to "21-create-pull").use { f ->
        assertEquals(2, runBlocking { f.gh.pull(REPO, "toli/issue-1", "Add a Clear button", "Closes #1") })
        val b = obj(f.server.requests.single().body)
        assertEquals("toli/issue-1", b["head"]!!.jsonPrimitive.content)
        assertEquals("main", b["base"]!!.jsonPrimitive.content)
        assertEquals("Add a Clear button", b["title"]!!.jsonPrimitive.content)
        assertEquals("Closes #1", b["body"]!!.jsonPrimitive.content)
    }

    @Test fun unauthorizedNeverShowsTheToken() = fake("GET /user" to "25-unauthorized").use { f ->
        val e = assertFailsWith<GitHubError.Unauthorized> { runBlocking { f.gh.user() } }
        assertFalse(TOKEN in e.message!!)
        assertFalse(TOKEN in e.toString())
        assertFalse(TOKEN in f.gh.toString())
        assertEquals("GitHub(${f.server.url})", f.gh.toString())
    }

    @Test fun rateLimitCarriesResetTime() = fake("GET /user" to "28-rate-limit").use { f ->
        assertEquals(1797581542L, assertFailsWith<GitHubError.RateLimited> { runBlocking { f.gh.user() } }.resetAt)
    }

    @Test fun unreachableServerIsFailedWithoutToken() {
        val gh = GitHub(TOKEN, "http://127.0.0.1:1")
        val e = assertFailsWith<GitHubError.Failed> { runBlocking { gh.user() } }
        assertFalse(TOKEN in e.message!!)
    }
}
