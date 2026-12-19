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
        assertTrue("already exists" in e.message!!, e.message) // the reason is in errors[], which linking needs to try the next name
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

    private val ROOT = "6b8931e85aa39a85550c6c4d9b19cb4c2e83ad5f"
    private val A = "bdeee85da4f4ff3254c8d66c09379bc1f17993dc"
    private val C = "5edd45a29bcba8a6a7f24aee9a1973f69b5e93bd"
    private val MERGE = "7a0d0c46dd2ba68fe6bcf52dfeb9207f99b2af1d"
    private fun cm(sha: String) = "GET /repos/$REPO/git/commits/$sha"

    @Test fun commitParsesParentsTreeAndMessage() = fake(cm("4716755bc55d4876cc4fcdb31999ad610d025c07") to "36d-get-commit-main").use { f ->
        val c = runBlocking { f.gh.commit(REPO, "4716755bc55d4876cc4fcdb31999ad610d025c07") }
        val o = obj(fxBody("36d-get-commit-main"))
        assertEquals("4716755bc55d4876cc4fcdb31999ad610d025c07", c.sha)
        assertEquals(listOf(A), c.parents)
        assertEquals(o["tree"]!!.jsonObject["sha"]!!.jsonPrimitive.content, c.tree)
        assertEquals(o["message"]!!.jsonPrimitive.content, c.message)
    }

    @Test fun rootCommitHasNoParents() = fake(cm(ROOT) to "36c-get-commit-root").use { f ->
        assertEquals(emptyList(), runBlocking { f.gh.commit(REPO, ROOT) }.parents)
    }

    @Test fun ancestorsWalkTheChainOneCommitAtATime() = fake(cm(C) to "36a-get-commit-c", cm(A) to "36b-get-commit-a", cm(ROOT) to "36c-get-commit-root").use { f ->
        assertEquals(listOf(A, ROOT), runBlocking { f.gh.ancestors(REPO, C) })
        assertEquals(listOf(cm(C), cm(A), cm(ROOT)), f.calls)
    }

    @Test fun ancestorsStopAtMaxWithOneRequest() = fake(cm(C) to "36a-get-commit-c").use { f ->
        assertEquals(listOf(A), runBlocking { f.gh.ancestors(REPO, C, max = 1) })
        assertEquals(listOf(cm(C)), f.calls)
    }

    @Test fun ancestorsOfZeroMakeNoCall() = fake().use { f ->
        assertEquals(emptyList(), runBlocking { f.gh.ancestors(REPO, C, max = 0) })
        assertEquals(emptyList(), f.calls)
    }

    // Following the last parent of the merge would give C, A, ROOT.
    @Test fun ancestorsOfAMergeFollowTheFirstParent() = fake(cm(MERGE) to "33-get-commit-merge", cm(ROOT) to "36c-get-commit-root").use { f ->
        assertEquals(listOf(ROOT), runBlocking { f.gh.ancestors(REPO, MERGE) })
        assertEquals(listOf(cm(MERGE), cm(ROOT)), f.calls)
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
        Unit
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

    @Test fun pagesNotEnabledIsNotFound() = fake("GET /repos/$REPO/pages" to "32-get-pages-off").use { f ->
        assertFailsWith<GitHubError.NotFound> { runBlocking { f.gh.pages(REPO) } }
        Unit
    }

    // No recorded GET /pages 200 exists; the 201 answer to enabling Pages has the same shape.
    @Test fun pagesReadsUrlAndNullStatus() = fake("GET /repos/$REPO/pages" to "24-create-pages").use { f ->
        assertEquals(Pages("https://vj-io.github.io/toli-github-test/", null), runBlocking { f.gh.pages(REPO) })
    }

    @Test fun issuesReturnTheLabelledIssueWithItsAssociation() = fake("GET /repos/$REPO/issues?labels=toli&state=open&per_page=100" to "30-list-issues-toli").use { f ->
        val l = runBlocking { f.gh.issues(REPO) }
        assertEquals(1, l.size)
        assertEquals(1, l[0].number)
        assertEquals("OWNER", l[0].association)
    }

    @Test fun issuesDropPullRequests() = fake("GET /repos/$REPO/issues?labels=toli&state=open&per_page=100" to "31-list-issues-all-open").use { f ->
        assertEquals(listOf(1), runBlocking { f.gh.issues(REPO) }.map { it.number })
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

    // ---- fix round 1 ----
    private fun filteredTree(vararg keep: String): Resp {
        val o = obj(fxBody("34-get-tree-mixed"))
        val tree = JsonArray(o["tree"]!!.jsonArray.filter { it.jsonObject["path"]!!.jsonPrimitive.content in keep })
        return Resp(200, JsonObject(o + ("tree" to tree)).toString())
    }
    private fun route(k: String, r: Resp) = Fake(k to listOf(r))
    private val TREE = "GET /repos/$REPO/git/trees/t?recursive=1"
    private fun unsupported(f: Fake) = assertFailsWith<GitHubError.Unsupported> { runBlocking { f.gh.files(REPO, "t") } }
    private fun json200(s: String) = Resp(200, s)

    // synthetic (G12): an HTML 200 such as a captive portal sends, an empty 200, and valid JSON of the wrong shape
    @Test fun answersThatAreNotUnderstoodAreFailedNotCrashes() {
        for (body in listOf("<html><body>Sign in to the Wi-Fi</body></html>", "", "[]", "{}", "{\"login\":\"\"}")) {
            route("GET /user", json200(body)).use { f ->
                val e = assertFailsWith<GitHubError.Failed>(body) { runBlocking { f.gh.user() } }
                assertEquals(200, e.status); assertEquals("GitHub's answer was not understood.", e.message)
            }
        }
        route("GET /repos/$REPO/git/ref/heads/main", json200("<html></html>")).use { f ->
            assertFailsWith<GitHubError.Failed> { runBlocking { f.gh.head(REPO) } }
        }
        route(TREE, json200("<html></html>")).use { f -> assertFailsWith<GitHubError.Failed> { runBlocking { f.gh.files(REPO, "t") } } }
        route(TREE, json200("{\"tree\":{\"a\":1}}")).use { f -> assertFailsWith<GitHubError.Failed> { runBlocking { f.gh.files(REPO, "t") } } }
        route("POST /repos/$REPO/pulls", json200("{\"number\":\"x\"}")).use { f -> assertFailsWith<GitHubError.Failed> { runBlocking { f.gh.pull(REPO, "h", "t", "b") } } }
        route("GET /repos/$REPO/issues?labels=toli&state=open&per_page=100", json200("[{\"title\":\"t\"}]")).use { f -> assertFailsWith<GitHubError.Failed> { runBlocking { f.gh.issues(REPO) } } }
        Fake(
            TREE to listOf(json200("{\"tree\":[{\"path\":\"a\",\"mode\":\"100644\",\"type\":\"blob\",\"sha\":\"b\"}]}")),
            "GET /repos/$REPO/git/blobs/b" to listOf(json200("{\"content\":\"!!!not base64\"}")),
        ).use { g -> assertFailsWith<GitHubError.Failed> { runBlocking { g.gh.files(REPO, "t") } } }
    }

    @Test fun mixedTreeIsRefusedAtTheFirstOddEntryInTreeOrderWithoutDownloading() = route(TREE, fx("34-get-tree-mixed")).use { f ->
        val e = unsupported(f)
        assertEquals("lib is a submodule.", e.reason) // tree order: app.js, img, img/logo.png, lib, link, run.sh
        assertEquals(1, f.calls.size)
        assertFalse(TOKEN in e.message!!)
    }

    @Test fun symlinkIsRefused() = route(TREE, filteredTree("app.js", "link")).use { f ->
        assertEquals("link is a symbolic link.", unsupported(f).reason)
    }

    // The tree is fixture 34 reduced to the image and its folder; the blob is fixture 35 (a PNG).
    @Test fun binaryFileIsRefusedAfterReadingIt() = Fake(TREE to listOf(filteredTree("img", "img/logo.png")), "GET /repos/$REPO/git/blobs/${fxSha("35-get-blob-binary")}" to listOf(fx("35-get-blob-binary"))).use { f ->
        assertEquals("img/logo.png is not a text file.", unsupported(f).reason)
    }

    // synthetic (G12): a truncated tree, and a file the tree says is over 1 MB (refused before any download)
    @Test fun truncatedTreeIsRefused() = route(TREE, json200("{\"tree\":[],\"truncated\":true}")).use { f -> unsupported(f); Unit }
    // fixture 40: big.txt is 1048577 bytes; app.js (listed first) must not be downloaded either
    @Test fun bigFileIsRefusedBeforeDownload() = fake("GET /repos/$REPO/git/trees/d84fe6b5c2c0d10b174aab6e395f3af40c41b4c3?recursive=1" to "40-get-tree-big").use { f ->
        val e = assertFailsWith<GitHubError.Unsupported> { runBlocking { f.gh.files(REPO, "d84fe6b5c2c0d10b174aab6e395f3af40c41b4c3") } }
        assertEquals("big.txt is over 1 MB.", e.reason)
        assertEquals(1, f.calls.size)
    }

    // fixtures 38, 37, 39: an empty file reads as "" and a 100755 file reads as text
    @Test fun emptyAndExecutableFilesAreRead() = fake(
        "GET /repos/$REPO/git/trees/d9eb5718d7e4768597e59bcc14a8ba83cdfbf87c?recursive=1" to "38-get-tree-exec-empty",
        "GET /repos/$REPO/git/blobs/e69de29bb2d1d6434b8b29ae775ad8c2e48c5391" to "37-get-blob-empty",
        "GET /repos/$REPO/git/blobs/3f77d6340b448ac94d0b8cad32e932a09f643332" to "39-get-blob-text",
    ).use { f ->
        assertEquals(mapOf("empty.txt" to "", "run.sh" to "#!/bin/sh\necho toli\n"), runBlocking { f.gh.files(REPO, "d9eb5718d7e4768597e59bcc14a8ba83cdfbf87c") })
    }

    // synthetic (malformed): a list holding something that is not an issue
    @Test fun issuesWithANonObjectElementAreNotUnderstood() = route("GET /repos/$REPO/issues?labels=toli&state=open&per_page=100", json200("[1]")).use { f ->
        assertFailsWith<GitHubError.Failed> { runBlocking { f.gh.issues(REPO) } }
        Unit
    }

    // synthetic (G12): more than 5 MB
    @Test fun oversizedAnswerIsFailedNotOutOfMemory() = route("GET /user", Resp(200, emptyMap(), listOf(ByteArray(5 * 1024 * 1024 + 1) { ' '.code.toByte() }), gapMs = 0)).use { f ->
        assertEquals(0, assertFailsWith<GitHubError.Failed> { runBlocking { f.gh.user() } }.status)
    }

    // synthetic (review F3): a body that trickles a byte every 100 ms never trips the read timeout, so only a total deadline ends it
    @Test fun trickledAnswerIsFailedAtTheTotalDeadline() = route("GET /user", Resp(200, emptyMap(), List(200) { " ".toByteArray() }, gapMs = 100)).use { f ->
        val slow = GitHub(TOKEN, f.server.url, deadlineMs = 500)
        val start = System.nanoTime()
        val e = assertFailsWith<GitHubError.Failed> { runBlocking { slow.user() } }
        assertEquals(0, e.status)
        assertTrue((System.nanoTime() - start) / 1_000_000 < 5_000, "gave up long after the deadline")
    }

    // synthetic (G12): secondary rate limits
    @Test fun tooManyRequestsWaitsRetryAfter() = route("GET /user", Resp(429, mapOf("Retry-After" to "30"), listOf("{\"message\":\"slow down\"}".toByteArray()), gapMs = 0)).use { f ->
        val t = System.currentTimeMillis() / 1000
        val at = assertFailsWith<GitHubError.RateLimited> { runBlocking { f.gh.user() } }.resetAt
        assertTrue(at in t + 30..t + 33, "$at")
    }
    @Test fun forbiddenWithRetryAfterIsRateLimited() = route("GET /user", Resp(403, mapOf("Retry-After" to "60"), listOf("{\"message\":\"secondary\"}".toByteArray()), gapMs = 0)).use { f ->
        val t = System.currentTimeMillis() / 1000
        assertTrue(assertFailsWith<GitHubError.RateLimited> { runBlocking { f.gh.user() } }.resetAt in t + 60..t + 63)
    }
    @Test fun rateLimitWithoutResetHeaderWaitsAMinute() = route("GET /user", Resp(403, mapOf("x-ratelimit-remaining" to "0"), listOf("{}".toByteArray()), gapMs = 0)).use { f ->
        val t = System.currentTimeMillis() / 1000
        assertTrue(assertFailsWith<GitHubError.RateLimited> { runBlocking { f.gh.user() } }.resetAt in t + 60..t + 63)
    }

    // synthetic (G12): a redirect is never followed and never a success
    @Test fun redirectIsFailedAndNotFollowed() = route("POST /user/repos", Resp(301, mapOf("Location" to "http://127.0.0.1:1/elsewhere"), listOf("{}".toByteArray()), gapMs = 0)).use { f ->
        val e = assertFailsWith<GitHubError.Failed> { runBlocking { f.gh.createRepo("x") } }
        assertEquals(301, e.status); assertEquals("GitHub moved this repository.", e.message)
        assertEquals(1, f.calls.size)
    }

    @Test fun statusDescriptionNeverEndsInHalfAnEmoji() = fake("POST /repos/$REPO/statuses/s" to "15-create-status").use { f ->
        runBlocking { f.gh.status(REPO, "s", "success", "a".repeat(139) + "😀") }
        assertEquals(139, obj(f.server.requests.single().body)["description"]!!.jsonPrimitive.content.length)
    }

    // fixture 02 is a recorded 422 whose message is not about a fast-forward
    @Test fun otherRefUpdate422IsInvalidNotMoved() = Fake(
        "POST /repos/$REPO/git/blobs" to listOf(fx("09-create-blob-index")),
        "POST /repos/$REPO/git/trees" to listOf(fx("10-create-tree")),
        "POST /repos/$REPO/git/commits" to listOf(fx("11-create-commit")),
        "POST /repos/$REPO/git/refs/heads/main" to listOf(fx("02-create-repo-exists")),
    ).use { f ->
        assertFailsWith<GitHubError.Invalid> { runBlocking { f.gh.write(REPO, "main", "6b89", mapOf("a" to "b"), "x") } }
        Unit
    }
}
