package dev.toli.crew.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.performSemanticsAction
import dev.toli.core.sha256
import dev.toli.crew.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** [steps] ends with the tap that must cause [call], once, also when that tap is a double tap. */
class Way(val call: String, val screen: String, val steps: OnScreen.(twice: Boolean) -> Unit) { override fun toString() = "$screen $call" }

private const val edited = """{"ui":[{"id":"add","kind":"button","purpose":"adds"}],"checks":[{"title":"Add is there","steps":[{"t":"expectVisible","target":"add"}]}]}"""

private val ways = listOf(
    Way("ask(a tip calculator)", "home") { type("a tip calculator"); press(s(R.string.build_it), it) },
    Way("openJob(j1)", "home") { press("Hostel splitter", it) },
    Way("closeJob()", "job_writing") { press(s(R.string.back), it) },
    Way("stopJob()", "job_writing") {
        // What a screen reader does: the button is an ordinary one and leads to a question.
        find(named(s(R.string.stop_hold)) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick); rule.waitForIdle()
        press(s(R.string.stop), it)
    },
    Way("retryJob()", "card_stopped") { press(s(R.string.try_again), it) },
    Way("changeJob(larger text)", "card_proven") { press(s(R.string.change_app)); type("larger text"); press(s(R.string.change_send), it) },
    Way("setTheme(Theme(accent=blue, mode=auto, large=false, square=false))", "card_proven") { press(s(R.string.theme_title)); press(s(R.string.accent_blue), it) },
    Way("editApp({index.html=<p>changed</p>, app.js=const owed = new Map();\n// shares\nreturn owed;}, {note})", "card_proven") {
        press(s(R.string.code_title)); press(s(R.string.code_edit)); type("<p>changed</p>"); press(s(R.string.code_save), it)
    },
    Way("restore(${sha256("version 1")}, 1)", "card_proven") { press(s(R.string.versions_title)); press(s(R.string.version_restore), it) },
    Way("exportZip()", "card_proven") { press(s(R.string.code_title)); press(s(R.string.export_zip), it) },
    Way("exportSteps(true)", "card_proven") { press(s(R.string.trace_title), it) },
    Way("exportSteps(false)", "card_proven") { press(s(R.string.trace_text_button), it) },
    Way("replay(5)", "card_proven") { find(hasContentDescription(s(R.string.replay))).performSemanticsAction(SemanticsActions.SetProgress) { it(5f) } },
    Way("dropCheck(c3, the payer counts too)", "job_fixing") { press("Each person owes an equal share"); press(s(R.string.check_wrong)); type("the payer counts too"); press(s(R.string.dispute_send), it) },
    Way("addCheck(the total shows two decimals)", "card_proven") { press(s(R.string.checks_title)); type("the total shows two decimals", s(R.string.checks_add_label)); press(s(R.string.checks_add_send), it) },
    Way("setChecksJson($edited)", "card_proven") { press(s(R.string.checks_title)); press(s(R.string.checks_json)); type(edited, s(R.string.checks_json_label)); press(s(R.string.code_save), it) },
    Way("setRules(All labels in Hindi)", "home_new") { press(s(R.string.rules_title)); type("All labels in Hindi", s(R.string.rules_label)); press(s(R.string.close), it) },
    Way("githubToken", "github_signed_out") { press(s(R.string.github_paste)); type("made-up-token", s(R.string.github_paste)); press(s(R.string.github_save), it) },
    Way("githubSignIn()", "github_signed_out") { press(s(R.string.github_sign_in), it) },
    Way("githubSignOut()", "github_signed_in") { press(s(R.string.github_sign_out), it) },
    Way("linkGitHub()", "github_job") { press(s(R.string.github_link), it) },
    Way("unlinkGitHub()", "github_linked") { press(s(R.string.github_unlink), it) },
    Way("publishGitHub()", "github_publish") { press(s(R.string.github_publish)); press(s(R.string.github_publish_yes), it) },
    Way("runApp(j1, null)", "card_proven") { press(s(R.string.open_app), it) },
    Way("proveAgain()", "card_proven") { press(s(R.string.test_again), it) },
    Way("cancelPairing()", "pair_host") { press(s(R.string.back), it) },
    Way("cancelPairing()", "pair_joined") { press(s(R.string.done), it) },
    Way("shareApp(j1, null)", "card_proven") { press(s(R.string.share), it) },
    Way("pinApp(j1, null)", "card_proven") { press(s(R.string.add_to_home), it) },
    Way("allowPhone(j1, false)", "card_phone") { press(s(R.string.bridge_stop), it) },
    Way("allowPhone(j1, true)", "card_phone_off") { press(s(R.string.bridge_start), it) },
    Way("improveNow()", "card_improve") { press(s(R.string.improve_now), it) },
    Way("dropImprovement(add a search box for names)", "card_improve") { press(s(R.string.improve_remove_item, "add a search box for names"), it) },
    Way("hostCrew()", "home_new") { press(s(R.string.add_phone), it) },
    Way("scanToJoin()", "pair_starting") { press(s(R.string.scan_code), it) },
    Way("joinWith(toli://join?x=1)", "pair_scan") { press(s(R.string.paste_link)); type("toli://join?x=1"); press(s(R.string.join), it) },
    Way("confirmPair(true)", "pair_confirm") { press(s(R.string.yes_same), it) },
    Way("confirmPair(false)", "pair_confirm") { press(s(R.string.no_different), it) },
    Way("leaveCrew()", "phones") { press(s(R.string.leave_crew)); press(s(R.string.leave_crew), it) },
    Way("setCloudModel(https://example.test/v1, some-model, made-up-key)", "model_new") {
        press(s(R.string.model_cloud_open))
        type("https://example.test/v1", s(R.string.cloud_address)); type("some-model", s(R.string.cloud_model)); type("made-up-key", s(R.string.cloud_key))
        press(s(R.string.cloud_use), it)
    },
    Way("setCheapModel(glm-flash)", "model_new") { type("glm-flash", s(R.string.cheap_model)); press(s(R.string.cheap_model_save), it) },
    Way("downloadLocalModel()", "model_new") { press(s(R.string.model_phone_get), it) },
    Way("pauseDownload()", "model_downloading") { press(s(R.string.pause), it) },
    Way("downloadLocalModel()", "model_paused") { press(s(R.string.resume), it) },
    Way("useLocalModel()", "model_ready") { press(s(R.string.model_phone_use), it) },
    Way("importLocalModel()", "model_new") { press(s(R.string.model_import), it) },
    Way("listen(en-IN)", "home_new") { press(s(R.string.voice_start), it) },
    Way("stopListening()", "home_voice") { press(s(R.string.voice_stop), it) },
    Way("readPhoto(en)", "home_new") { press(s(R.string.photo_start), it) },
    Way("answerPermission(true)", "permission") { press(s(R.string.allow_once), it) },
    Way("answerPermission(false)", "permission") { press(s(R.string.dont_allow), it) },
    Way("dismissNotice()", "home_notice") { press(s(R.string.close), it) },
)

@RunWith(Parameterized::class)
class ActionsTest(private val way: Way) : OnScreen() {
    @Test fun oneTapAsksOnce() { open(way.screen); way.steps(this, false); expect(call()) }
    @Test fun aDoubleTapAsksOnce() { open(way.screen); way.steps(this, true); expect(call()) }
    /** "{note}" stands for the note of a hand edit, in the language of the screen. */
    private fun call() = way.call.replace("{note}", s(R.string.changed_by_hand))

    companion object { @JvmStatic @Parameterized.Parameters(name = "{0}") fun all() = ways }
}

class AllActionsTest {
    @Test fun noActionIsLeftOut() = assertEquals(CrewActions::class.java.declaredMethods.map { it.name }.toSortedSet(), ways.map { it.call.substringBefore("(") }.toSortedSet())
}
