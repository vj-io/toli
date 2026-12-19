package dev.toli.core.github

import dev.toli.core.agent.readChecks
import dev.toli.core.job.AppBundle
import dev.toli.core.job.Check
import dev.toli.core.job.CheckResult
import dev.toli.core.job.JobEvent
import dev.toli.core.job.JobView
import dev.toli.core.job.LogEntry
import dev.toli.core.job.Metrics
import dev.toli.core.job.Proof
import dev.toli.core.job.Step
import dev.toli.core.job.UiId
import dev.toli.core.job.genesis
import dev.toli.core.job.history
import dev.toli.core.sha256
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MirrorTest {
    private val phone = "p1"
    private val link = """<link rel="stylesheet" href="toli.css">"""
    private fun app(text: String) = AppBundle(mapOf("index.html" to "<html><head><title>t</title></head><body>$text</body></html>", "app.js" to "// $text"))
    private val checks = (1..4).map { Check("c$it", "check $it", steps = listOf(Step.ExpectVisible("a$it"))) }
    private val apps = (1..5).map { app("v$it") }
    private fun sha(c: Char) = c.toString().repeat(40)

    private fun log(vararg events: JobEvent) = events.withIndex().fold(JobView("j1")) { v, (i, ev) ->
        v + LogEntry("j1", i, 0, 100L + i, "a", v.log.lastOrNull()?.hash ?: genesis("j1"), ev)
    }

    private fun proved(b: AppBundle, ok: Boolean = true) =
        JobEvent.Proved(Proof(b.hash, "a", "X", (1..4).map { CheckResult("c$it", ok) }, Metrics(1)))

    /** Rows 1..5 (row 4 restores row 1's version would clash with row numbers, so rows are: 1 build, 2..5 edits). [tail] goes after them. */
    private fun five(vararg tail: JobEvent) = log(
        JobEvent.Pinned("make a counter", sha256("make a counter")),
        JobEvent.ChecksReady("a", (1..4).map { UiId("a$it", "button", "go") }, checks, "m", 1),
        JobEvent.Planned("Counter", listOf("one"), "m", 1),
        JobEvent.Built(apps[0].hash, apps[0], "a", "first build", "m1", 1),
        proved(apps[0]),
        *(1..4).map { JobEvent.Edited(apps[it].hash, apps[it], "a", "edit ${it + 1}") }.toTypedArray(),
        JobEvent.Linked("o/r", "a", sha('0')),
        *tail,
    )

    /** Row 1 is built from [bs].first(), the others are edits; each version is linked after the rows. */
    private fun rows(bs: List<AppBundle>, vararg tail: JobEvent) = log(
        JobEvent.Pinned("make a counter", sha256("make a counter")),
        JobEvent.ChecksReady("a", (1..4).map { UiId("a$it", "button", "go") }, checks, "m", 1),
        JobEvent.Planned("Counter", listOf("one"), "m", 1),
        JobEvent.Built(bs[0].hash, bs[0], "a", "first build", "m1", 1),
        *bs.drop(1).mapIndexed { i, b -> JobEvent.Edited(b.hash, b, "a", "edit ${i + 2}") }.toTypedArray(),
        JobEvent.Linked("o/r", "a", sha('0')),
        *tail,
    )

    private fun rowOf(view: JobView, n: Int) = view.history().first { it.n == n }
    private fun info(sha: String, message: String = "laptop change") = CommitInfo(sha, emptyList(), "tree", message)
    private fun edited(view: JobView, row: Int, change: (String) -> String): Map<String, String> {
        val f = repoFiles(view, rowOf(view, row), phone)
        return f + ("index.html" to change(f["index.html"].orEmpty()))
    }

    // repoFiles

    @Test fun `repo files hold the app, the stylesheet, the checks and a readme`() {
        val view = five(JobEvent.Done(apps[4].hash))
        val f = repoFiles(view, rowOf(view, 1), phone)
        assertEquals(setOf("index.html", "app.js", "toli.css", "checks.json", "README.md", ".toli/proof.json", ".toli/added-link"), f.keys)
        assertTrue(link in f["index.html"].orEmpty())
        assertEquals(4, readChecks(f["checks.json"].orEmpty()).checks.size)
        val readme = f["README.md"].orEmpty()
        assertTrue("Counter" in readme && "make a counter" in readme && "4/4" in readme, readme)
        assertTrue(apps[0].hash in f[".toli/proof.json"].orEmpty())
    }

    @Test fun `an untested row has no proof and says so in the readme`() {
        val view = five()
        val f = repoFiles(view, rowOf(view, 3), phone)
        assertFalse(".toli/proof.json" in f.keys)
        assertTrue("not tested yet" in f["README.md"].orEmpty())
        assertTrue("toli.css" in f.keys)
    }

    @Test fun `every row comes back from the repo as the version it was`() {
        val view = five()
        for (row in view.history()) assertEquals(row.version, bundleFromRepo(repoFiles(view, row, phone)).hash, "row ${row.n}")
    }

    @Test fun `the round trip holds for a page with no head, a page that has the link and a bundle with no page`() {
        val shapes = listOf(
            AppBundle(mapOf("index.html" to "<p>no head</p>")),
            AppBundle(mapOf("index.html" to "<head>$link</head><p>mine</p>")),
            AppBundle(mapOf("main.js" to "x")),
            AppBundle(mapOf("index.html" to "<HEAD class=a><title>t</title></HEAD>", "a.css" to "b{}")),
        )
        for (b in shapes) {
            val view = log(JobEvent.Pinned("r", sha256("r")), JobEvent.Built(b.hash, b, "a", "n", "m", 1))
            val f = repoFiles(view, rowOf(view, 1), phone)
            assertEquals(b.hash, bundleFromRepo(f).hash, b.files.keys.toString())
            assertEquals("index.html" in b.files && link !in b.files["index.html"].orEmpty(), ".toli/added-link" in f.keys, b.files.keys.toString())
        }
        val own = AppBundle(mapOf("index.html" to "<head>$link</head><p>mine</p>"))
        val view = log(JobEvent.Pinned("r", sha256("r")), JobEvent.Built(own.hash, own, "a", "n", "m", 1))
        assertEquals(own.files["index.html"].orEmpty(), repoFiles(view, rowOf(view, 1), phone)["index.html"].orEmpty())
    }

    @Test fun `a laptop edit that keeps the link comes back without it`() {
        val view = five()
        val f = edited(view, 2) { it.replace("v2", "v2 changed") }
        val back = bundleFromRepo(f)
        assertEquals(apps[1].files["index.html"].orEmpty().replace("v2", "v2 changed"), back.files["index.html"].orEmpty())
        assertEquals(setOf("index.html", "app.js"), back.files.keys)
    }

    // commitMessage

    @Test fun `the commit message is the note and three trailers`() {
        val view = five()
        assertEquals("first build\n\nToli-Version: ${apps[0].hash}\nToli-Phone: p1\nToli-Model: m1", commitMessage(rowOf(view, 1), phone))
        assertEquals("edit 2\n\nToli-Version: ${apps[1].hash}\nToli-Phone: p1", commitMessage(rowOf(view, 2), phone))
    }

    // toPush

    @Test fun `toPush is everything above the newest pushed row`() {
        assertEquals(listOf(1, 2, 3, 4, 5), toPush(five()).map { it.n })
        assertEquals(listOf(3, 4, 5), toPush(five(JobEvent.Pushed(1, apps[0].hash, sha('1')), JobEvent.Pushed(2, apps[1].hash, sha('2')))).map { it.n })
    }

    @Test fun `a row never pushed below a pushed one is not sent later`() {
        val view = five(JobEvent.Pushed(1, apps[0].hash, sha('1')), JobEvent.Pushed(2, apps[1].hash, sha('2')), JobEvent.Pushed(4, apps[3].hash, sha('4')))
        assertEquals(listOf(5), toPush(view).map { it.n })
    }

    @Test fun `a restore of an old version is still pushed`() {
        val view = five(JobEvent.Pushed(1, apps[0].hash, sha('1')), JobEvent.Pushed(5, apps[4].hash, sha('5')), JobEvent.Edited(apps[0].hash, apps[0], "a", "restored v1"))
        assertEquals(listOf(6), toPush(view).map { it.n })
        assertEquals(apps[0].hash, toPush(view).single().version)
    }

    @Test fun `rows that came from GitHub or were made for an issue are not pushed`() {
        val e = app("laptop")
        val view = five(JobEvent.Edited(e.hash, e, "a", "From GitHub", sha('9')))
        assertEquals(listOf(1, 2, 3, 4, 5), toPush(view).map { it.n })
        assertEquals(listOf(1, 3, 4, 5), toPush(view, skip = setOf(2)).map { it.n })
    }

    // bundleFromRepo

    @Test fun `Toli's own files are dropped and a lookalike is kept`() {
        val b = bundleFromRepo(mapOf(
            "index.html" to "x", "toli.css" to "c", "checks.json" to "{}", "README.md" to "r",
            ".toli/proof.json" to "{}", ".toli/other" to "o", "toli.css.bak" to "keep",
        ))
        assertEquals(setOf("index.html", "toli.css.bak"), b.files.keys)
    }

    // pullAction

    @Test fun `the first poll after Link finds only the base`() {
        assertEquals(Pull.Nothing, pullAction(five(JobEvent.Done(apps[4].hash)), info(sha('0')), emptyList(), emptyMap()))
    }

    @Test fun `a commit Toli knows is nothing`() {
        val view = five(JobEvent.Pushed(2, apps[1].hash, sha('2')), JobEvent.Done(apps[4].hash))
        assertEquals(Pull.Nothing, pullAction(view, info(sha('2')), listOf(sha('0')), emptyMap()))
    }

    @Test fun `a commit an edit came from is recorded once the job is over`() {
        val e = app("laptop")
        val steps = arrayOf(JobEvent.Edited(e.hash, e, "a", "From GitHub", sha('9')))
        assertEquals(Pull.Nothing, pullAction(five(*steps), info(sha('9')), listOf(sha('0')), emptyMap()))
        assertEquals(Pull.Record(6, sha('9')), pullAction(five(*steps, JobEvent.Done(e.hash)), info(sha('9')), listOf(sha('0')), emptyMap()))
    }

    @Test fun `commits that sit on nothing Toli knows are refused`() {
        val view = five(JobEvent.Done(apps[4].hash))
        val reason = "GitHub has commits Toli does not know. Toli only takes commits made on top of its own."
        assertEquals(Pull.Refuse(reason), pullAction(view, info(sha('a')), listOf(sha('b'), sha('c')), emptyMap()))
        assertEquals(Pull.Refuse(reason), pullAction(view, info(sha('a')), emptyList(), emptyMap()))
    }

    @Test fun `while the job runs a new commit waits`() {
        val view = five(JobEvent.Pushed(2, apps[1].hash, sha('2')))
        assertEquals(Pull.Nothing, pullAction(view, info(sha('a')), listOf(sha('2')), edited(view, 2) { it + "<!-- laptop -->" }))
    }

    @Test fun `Toli's own commit whose Pushed was lost is recorded against its row`() {
        val view = five(JobEvent.Pushed(2, apps[1].hash, sha('2')), JobEvent.Done(apps[4].hash))
        val files = repoFiles(view, rowOf(view, 3), phone)
        assertEquals(Pull.Record(3, sha('a')), pullAction(view, info(sha('a')), listOf(sha('2'), sha('0')), files))
    }

    @Test fun `a merged pull request that holds the current version is recorded against the newest row of it`() {
        val view = five(
            JobEvent.Pushed(1, apps[0].hash, sha('1')), JobEvent.Pushed(5, apps[4].hash, sha('5')),
            JobEvent.Edited(apps[0].hash, apps[0], "a", "restored v1"), JobEvent.Pushed(6, apps[0].hash, sha('6')),
            JobEvent.Done(apps[0].hash),
        )
        val files = repoFiles(view, rowOf(view, 1), phone)
        assertEquals(Pull.Record(6, sha('a')), pullAction(view, info(sha('a')), listOf(sha('6')), files))
    }

    @Test fun `a laptop commit becomes an edit with its first line and short sha`() {
        val view = five(JobEvent.Pushed(5, apps[4].hash, sha('5')), JobEvent.Done(apps[4].hash))
        val files = edited(view, 5) { it.replace("v5", "v5 bigger") }
        val r = pullAction(view, info("abcdef1234".padEnd(40, '0'), "Bigger title\n\nlong body"), listOf(sha('5')), files)
        assertTrue(r is Pull.Edit, r.toString())
        val edit = r as Pull.Edit
        assertEquals("Bigger title (from GitHub abcdef1)", edit.note)
        assertEquals("abcdef1234".padEnd(40, '0'), edit.from)
        assertEquals(apps[4].files["index.html"].orEmpty().replace("v5", "v5 bigger"), edit.bundle.files["index.html"].orEmpty())
        assertEquals(setOf("index.html", "app.js"), edit.bundle.files.keys)
    }

    @Test fun `two laptop commits on top of a known one give one edit of the newest tree`() {
        val view = five(JobEvent.Pushed(5, apps[4].hash, sha('5')), JobEvent.Done(apps[4].hash))
        val files = edited(view, 5) { it.replace("v5", "second") }
        val r = pullAction(view, info(sha('b'), "second"), listOf(sha('a'), sha('5')), files)
        assertTrue(r is Pull.Edit, r.toString())
        assertEquals(sha('b'), (r as Pull.Edit).from)
        assertTrue("second" in r.bundle.files["index.html"].orEmpty())
    }

    @Test fun `a commit on top of a refused one is taken in`() {
        val view = five(JobEvent.Pushed(5, apps[4].hash, sha('5')), JobEvent.Done(apps[4].hash))
        val files = edited(view, 5) { it.replace("v5", "fixed") }
        assertTrue(pullAction(view, info(sha('c')), listOf(sha('r'), sha('5')), files) is Pull.Edit)
    }

    @Test fun `a laptop commit that deletes the page or adds a huge file is refused`() {
        val view = five(JobEvent.Pushed(5, apps[4].hash, sha('5')), JobEvent.Done(apps[4].hash))
        val full = repoFiles(view, rowOf(view, 5), phone)
        assertEquals(Pull.Refuse("index.html is missing"), pullAction(view, info(sha('a')), listOf(sha('5')), full - "index.html"))
        val big = pullAction(view, info(sha('a')), listOf(sha('5')), full + ("big.txt" to "x".repeat(300_000)))
        assertTrue(big is Pull.Refuse && "200 KB" in big.reason, big.toString())
    }

    // fix round 1

    private val odd = AppBundle(mapOf("index.html" to "<head></head><p>odd</p>", "toli.css" to "p { color: red }", "checks.json" to "[1]"))

    @Test fun `a bundle that holds its own toli css and checks file round trips`() {
        val view = rows(listOf(apps[0], odd))
        for (row in view.history()) assertEquals(row.version, bundleFromRepo(repoFiles(view, row, phone)).hash, "row ${row.n}")
    }

    @Test fun `a lost Pushed for a row with its own toli css is recorded and not taken in as an edit`() {
        val view = rows(listOf(apps[0], odd, apps[2]), JobEvent.Pushed(1, apps[0].hash, sha('1')), JobEvent.Done(apps[2].hash))
        val files = repoFiles(view, rowOf(view, 2), phone)
        assertEquals(Pull.Record(2, sha('a')), pullAction(view, info(sha('a')), listOf(sha('1')), files))
    }

    @Test fun `a laptop revert to an older version is taken in, not recorded against its old row`() {
        val view = five(*(1..5).map { JobEvent.Pushed(it, apps[it - 1].hash, sha('0' + it)) }.toTypedArray(), JobEvent.Done(apps[4].hash))
        val r = pullAction(view, info(sha('a')), listOf(sha('5')), repoFiles(view, rowOf(view, 2), phone))
        assertTrue(r is Pull.Edit, r.toString())
        assertEquals(apps[1].hash, (r as Pull.Edit).bundle.hash)
    }

    @Test fun `with a restore of the same version above, the commit is recorded against the row it was written for`() {
        val view = rows(listOf(apps[0], apps[1], apps[2], apps[3], apps[2]), JobEvent.Pushed(2, apps[1].hash, sha('2')), JobEvent.Done(apps[2].hash))
        val files = repoFiles(view, rowOf(view, 3), phone)
        assertEquals(Pull.Record(3, sha('a')), pullAction(view, info(sha('a')), listOf(sha('2'), sha('0')), files))
    }

    @Test fun `after a crash with no Pushed the head is recorded against the row at its place in the backlog`() {
        val view = rows(listOf(apps[0], apps[1], apps[2], apps[1]), JobEvent.Done(apps[1].hash))
        val files = repoFiles(view, rowOf(view, 4), phone)
        assertEquals(Pull.Record(4, sha('4')), pullAction(view, info(sha('4')), listOf(sha('3'), sha('2'), sha('1'), sha('0')), files))
    }

    @Test fun `rows made for an issue are left out of the position pick as they are left out of the push (G23)`() {
        // Rows 3 and 4 answer an issue and stay off main; row 5 restores row 3's version on a phone, and its Pushed was lost.
        val view = rows(listOf(apps[0], apps[1], apps[2], apps[3], apps[2]), JobEvent.Pushed(1, apps[0].hash, sha('1')), JobEvent.Pushed(2, apps[1].hash, sha('2')), JobEvent.Done(apps[2].hash))
        val files = repoFiles(view, rowOf(view, 5), phone)
        assertEquals(Pull.Record(5, sha('p')), pullAction(view, info(sha('p')), listOf(sha('2'), sha('1'), sha('0')), files, skip = setOf(3, 4)))
    }

    @Test fun `a row taken from an older repository is pushed to a new one`() {
        val e = app("laptop")
        val view = five(JobEvent.Edited(e.hash, e, "a", "From GitHub", sha('9')), JobEvent.Unlinked("a"), JobEvent.Linked("o/new", "a", sha('8')))
        assertEquals(listOf(1, 2, 3, 4, 5, 6), toPush(view).map { it.n })
    }
}
