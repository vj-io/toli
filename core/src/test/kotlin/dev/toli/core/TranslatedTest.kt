package dev.toli.core

import dev.toli.core.agent.Prompts
import dev.toli.core.github.GitHubError
import dev.toli.core.job.AppBundle
import dev.toli.core.job.MAX_BUNDLE_BYTES
import dev.toli.core.job.problem
import dev.toli.core.link.HelloRefused
import dev.toli.core.link.whyNotJoined
import java.io.File
import java.io.IOException
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TranslatedTest {
    private val app = File("../app/src/main")
    private val hindi = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(app, "res/values-hi/said.xml")).getElementsByTagName("item")
        .let { items -> List(items.length) { items.item(it).textContent.replace("\\'", "'").replace("\\\"", "\"") } }
    private val hole = Regex("%\\d\\\$s")

    /** Files whose sentences no person reads on a screen of Toli. */
    private val notForPeople = setOf(
        "agent/Prompts.kt", "agent/CheckParser.kt", "prove/CheckRules.kt", "agent/ReplyReader.kt", // read by the model; the few that are shown have their own test below
        "agent/PhotoRequest.kt", // the prompt for reading a photo: only the model reads it
        "runtime/WebAppDriver.kt", "prove/Prover.kt", // what a check measured: stays English for now, the model reads it too
        "link/Lanes.kt", "link/Session.kt", "link/Link.kt", "link/Pairing.kt", "link/LinkBench.kt", "store/FileLogStore.kt", "link/LinkStore.kt", // only in the system log
        "github/GitHub.kt", // the sign-in sheet shows GitHubError messages, so the ones it can reach are kept by hand in said.xml
    )
    /** Here reasons also start with a small letter. Elsewhere such a text is a selector, a header or a line for the log. */
    private val smallToo = setOf("WifiDirectPath.kt", "CrewEngine.kt")
    /** The same for single sentences. "◌" stands for what changes. */
    private val notShown = setOf(
        // Doing.text: the screens have their own words for each
        "Writing the checks", "Writing the app", "Showing the app", "Testing the app", "Trying a fix", "Not reachable",
        // why another phone leads: in the log, on no screen
        "◌ left", "◌ stopped answering", "◌ is not here", "◌ has a model", "◌ is hot", "◌ is low on battery", "◌ has a cloud model", "A phone",
        // a mistake in our own code, or text for a model or another computer
        "The request is empty", "only the Lead appends", "Message text of ◌ bytes is over the limit", "Blob of ◌ bytes is over the limit", "Hello without a session", "No answer from ◌ within ◌ ms",
        "Bearer ◌", "text/event-stream, application/json", "model address must be https", "cannot move the model into place", "cannot save spend total",
        "Copy the text you are given, character for character, with no other words.", "You are a helpful assistant.", "Now write a function that sums an array of numbers.",
        "Rule ◌: the app is one HTML file with inline script and style, it must work offline, every button and input has an id and an accessible label, state survives a reload through localStorage, and numbers are shown with two decimals.",
        "Write a JavaScript function that returns the sum of an array of numbers, and explain it in two sentences.", "Not in this app", "Check (\\\\d+)",
        // a request written for the model by the Checks screen
        "Check that ◌",
        // the request an app's improvement queue becomes (job/Improve.kt), and the start of a browser message it skips (Improve.kt in app)
        "Improve this app. Toli wrote this request from what happened while the app was in use. Keep everything else as it is.", "(seen ◌ times)", "Permissions policy violation",
        // a request written for the model by the accessibility tile's Fix button
        "Make the app easier to use and change nothing else:",
        // ModelSheet takes the end off, because the model is on the other phone
        "◌ on this phone", "on this phone",
        // a commit status, read on GitHub
        "◌ of ◌ checks proved on ◌", "Testing on the phones", "The phones did not finish testing it",
        // an issue comment or a pull request, read on GitHub
        "Toli is working on this: the crew changes the app and tests it on the phones.", "Toli opened #◌ with this change, tested on the phones.",
        "The crew stopped before the change passed its checks, so there is no pull request. Why: ◌",
        "A newer request on the phones replaced this change before it passed its checks, so there is no pull request.",
        "Toli did not make this change and will not work on this issue any more: the app was finished again on the phones without a new run of this request. There is no pull request. To ask again, open a new issue labelled toli.",
        "Fixes #◌", "Tested on the phones: ◌, ◌.", "Commit status: https://github.com/◌/commit/◌",
    )

    private fun sentences(): List<Pair<String, String>> = listOf(File("src/main/kotlin"), File(app, "kotlin")).flatMap { root ->
        root.walk().filter { f -> f.extension == "kt" && notForPeople.none { f.path.endsWith("/$it") } }.flatMap { f ->
            val code = f.readText().replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "").lines().filterNot { "Log." in it.substringBefore('"') }.joinToString("\n")
            STRING.findAll(code).map { it.groupValues[1] }
                .filter { s -> PART.replace(s, "").let { it.contains(Regex("[A-Za-z]{2}")) && (it[0] in 'A'..'Z' || it[0] == ' ' || f.name in smallToo) } }
                .map { PART.replace(it, "◌").replace("\\$", "$").trim() }.filter { ' ' in it }.map { f.name to it }
        }
    }

    /** GitHub.kt is left out above. The sign-in, link and publish notices show its GitHubError messages, so those have their Hindi. */
    @Test fun theGitHubErrorsANoticeShowsHaveTheirHindi() {
        val shown = listOf(GitHubError.Unauthorized(), GitHubError.RateLimited(0), GitHubError.NotFound(), GitHubError.Conflict()).map { it.message.orEmpty() } +
            "GitHub moved this repository." + // what the client throws for a 3xx
            // the files of a laptop commit the client will not import (GitHubError.Unsupported), shown as the job's GitHub note
            listOf("lib is a submodule.", "link is a symbolic link.", "tool is not an ordinary file.", "big.txt is over 1 MB.", "logo.png is not a text file.", "The file list is too large to read.")
        assertEquals(emptyList(), shown.filter { s -> translated(s, hindi).none { it in 'ऀ'..'ॿ' } })
    }

    @Test fun everySentenceThatReachesAScreenHasItsHindi() {
        val all = sentences().filter { it.second !in notShown }
        assertTrue(all.size > 80, "only ${all.size} sentences were found, so the search is broken")
        val missing = all.filter { (_, s) -> translated(s.replace("◌", "Pixel 8a"), hindi).none { it in 'ऀ'..'ॿ' } }
        assertEquals(emptyList(), missing, "Add these to res/values-hi/said.xml, take them from R.string, or name them here with the reason")
    }

    @Test fun theReasonsOfTheCheckReaderHaveTheirHindi() {
        val cases = listOf(
            "not json at all", """{"ui":["a"],"checks":["x",{"steps":[{"t":"tap","target":"a"}]},{"steps":[{"t":"fly"},{"t":"expectVisible","target":"a"}]},{"steps":[{"t":"tap"},{"t":"expectVisible","target":"a"}]},""" +
                """{"steps":[{"t":"type","target":"a"},{"t":"expectVisible","target":"a"}]},{"steps":[{"t":"expectVisible","target":"zz"},{"t":"tap","target":"a"},{"t":"expectVisible","target":"a"}]},{"steps":[3,{"t":"expectVisible","target":"a"}]}]}""",
            "42",
        )
        val reasons = cases.flatMap { (dev.toli.core.agent.readCheckEdit(it) as dev.toli.core.agent.CheckEdit.Refused).reasons }
        assertTrue(reasons.size >= 7, reasons.toString())
        val english = listOf(" has no ", " is not ", "unknown step", "was dropped", "no usable value", "The reply")
        for (r in reasons) translated(r, hindi).let { t -> assertTrue(t != r && english.none { it in t }, "$r -> $t") }
    }

    @Test fun whatTheSearchPassesOverHasItsHindiToo() {
        for (said in Prompts.STRATEGIES) assertTrue(translated(said, hindi).any { it in 'ऀ'..'ॿ' }, said)
        val page = "index.html" to ""
        for (app in listOf(emptyMap(), List(99) { "f$it.js" to "" }.toMap() + page, mapOf(page, "No.js" to ""), mapOf("index.html" to "x".repeat(MAX_BUNDLE_BYTES + 1))))
            AppBundle(app).problem()!!.let { assertTrue(translated("The app cannot be run: $it.", hindi).none { c -> c in 'a'..'z' && "index.html" !in it }, it) }
    }

    /** The test above passes a sentence once any part of it is Hindi; this join failure must be Hindi all through. */
    @Test fun aRefusalThatMayMeanAnotherVersionIsHindiAllThrough() {
        val refused = HelloRefused("The other phone refused the connection. If it has another version of Toli, install the same version on both phones.")
        // Alone, and beside the reason of another path, joined as Connector joins them.
        for (why in listOf(listOf(refused), listOf(refused, IOException("The other phone did not answer in time")))) {
            val said = "Could not join Pixel 8a. ${whyNotJoined(why)}"
            val t = translated(said, hindi)
            assertTrue(t.replace("Pixel 8a", "").replace("Toli", "").none { it in 'a'..'z' || it in 'A'..'Z' }, t)
            for (s in listOf(said, t)) assertTrue(listOf("..", "।.").none { it in s }, "a doubled stop: $s")
        }
    }

    @Test fun everyLineIsStillSaidAndKeepsItsParts() {
        assertEquals(0, hindi.size % 2)
        val code = listOf(File("src/main/kotlin"), File(app, "kotlin")).flatMap { it.walk().filter { f -> f.extension == "kt" } }.joinToString("\n") { it.readText() }.replace("\\$", "$").replace("\\\"", "\"")
        hindi.chunked(2).forEach { (english, here) ->
            assertEquals(hole.findAll(english).map { it.value }.toSet(), hole.findAll(here).map { it.value }.toSet(), english)
            english.split(hole).forEach { assertTrue(it in code, "Nothing says this any more: $english") }
        }
    }

    @Test fun reasonsInsideReasonsAreFound() {
        val lines = listOf("It broke: %1\$s.", "टूटा: %1\$s।", "No file", "फ़ाइल नहीं", "%1\$s is %2\$s", "%2\$s है %1\$s")
        assertEquals("टूटा: फ़ाइल नहीं।", translated("It broke: No file.", lines))
        assertEquals("टूटा: disk 3।", translated("It broke: disk 3.", lines))
        assertEquals("B है A", translated("A is B", lines))
        assertEquals("फ़ाइल नहीं. timeout. फ़ाइल नहीं", translated("No file. timeout. No file", lines))
        assertEquals("टूटा: %2\$s \\1।", translated("It broke: %2\$s \\1.", lines), "text that comes in is never read as a pattern")
        for (same in listOf("", "Anything else.", "x".repeat(700))) assertEquals(same, translated(same, lines))
    }

    private companion object {
        const val IN = "(?:[^{}\"]|\"(?:[^\"\\\\]|\\\\.)*\"|\\{[^{}]*\\})*"
        val PART = Regex("(?<!\\\\)\\$(?:\\{$IN\\}|\\w+)")
        val STRING = Regex("\"((?:[^\"\\\\$\\n]|\\\\.|\\$\\{$IN\\}|\\$\\w*)*)\"")
    }
}
