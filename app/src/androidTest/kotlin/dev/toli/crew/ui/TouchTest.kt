package dev.toli.crew.ui

import android.animation.ValueAnimator
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import dev.toli.core.job.CheckResult
import dev.toli.core.job.NO_SCREEN
import dev.toli.crew.GalleryActivity
import dev.toli.crew.R
import dev.toli.crew.Samples
import dev.toli.crew.actions
import dev.toli.crew.model.Brain
import dev.toli.crew.model.BrainStore
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import kotlin.math.roundToInt

class TouchTest : OnScreen() {
    private val share = "Each person owes an equal share"

    // ---- A check opens in its place and closes again ----

    @Test fun aCheckOpensAndCloses() {
        open("job_fixing")
        val detail = { shown(s(R.string.check_wrong)) }
        assertEquals(0, detail())
        press(share); assertEquals("open", 1, detail())
        press(share); assertEquals("closed by a tap on its title", 0, detail())
        Thread.sleep(450) // a second, separate tap
        press(share); press(s(R.string.close)); assertEquals("closed by its button", 0, detail())
        Thread.sleep(450)
        press(share); back(); assertEquals("closed by going back", 0, detail())
        expect()
        back(); expect("closeJob()")
    }

    @Test fun everyCheckOfAJobOpens() {
        open("job_fixing")
        Samples.all.getValue("job_fixing").state.job!!.checks.forEach { press(it.check.title); assertEquals(it.check.title, 1, shown(s(R.string.check_wrong))); back() }
    }

    // ---- What a review found ----

    @Test fun aPausedJobGoesOnHere() {
        open("job_paused")
        press(s(R.string.go_on_here))
        expect("retryJob()")
        open("prover_paused") // a phone alone that was testing
        press(s(R.string.go_on_here))
        expect("retryJob()")
        open("job_no_model")
        assertEquals("without a model the way on is to choose one", 0, shown(s(R.string.go_on_here)))
    }

    @Test fun aDoneJobOffersNoDisputeThatWouldBeRefused() {
        open("card_proven")
        press(share); assertEquals("a done job with other checks takes one", 1, shown(s(R.string.check_wrong)))
        watch(done.job { copy(checks = checks.filter { it.check.title == share }) }, still = true)
        press(share); assertEquals("its last check stays", 0, shown(s(R.string.check_wrong)))
        assertEquals("the check is open", 1, shown(s(R.string.check_n_of, 1, 1)))
    }

    @Test fun theLastProvedVersionIsOfferedWhileAChangeFailed() {
        val job = sample("card_change_failed").job!!
        open("card_change_failed")
        press(s(R.string.open_proven)); press(s(R.string.add_proven)); press(s(R.string.share_proven)); press(s(R.string.open_unproved))
        expect("runApp(j1, ${job.proven})", "pinApp(j1, ${job.proven})", "shareApp(j1, ${job.proven})", "runApp(j1, null)")
        open("card_proven")
        assertEquals("the proved version is the current one", 0, shown(s(R.string.open_proven)))
    }

    @Test fun aProvedAppThatWaitsDoesNotLookFailed() {
        open("card_proven")
        val before = shown(s(R.string.problem))
        open("card_waiting")
        assertEquals(1, shown(NO_SCREEN))
        assertEquals("no problem badge comes with it", before, shown(s(R.string.problem)))
        open("card_stopped")
        assertTrue("a failure has one", shown(s(R.string.problem)) > before)
    }

    @Test fun theSpendLimitIsSavedAndCountsAtOnce() {
        val store = BrainStore(InstrumentationRegistry.getInstrumentation().targetContext)
        val was = listOf(store.brain, store.baseUrl, store.modelName, store.spendCapUsd)
        try {
            store.brain = Brain.LOCAL
            open("model_failed")
            type("25", s(R.string.spend_limit)); press(s(R.string.spend_limit_save))
            assertEquals(25.0, store.spendCapUsd, 0.0)
            expect()
            store.brain = Brain.CLOUD; store.baseUrl = "https://models.example/v1"; store.modelName = "m1"
            Thread.sleep(450) // a second, separate tap: buttons take one tap in 400 ms
            type("7.5", s(R.string.spend_limit)); press(s(R.string.spend_limit_save))
            assertEquals(7.5, store.spendCapUsd, 0.0)
            expect("setCloudModel(https://models.example/v1, m1, )")
            type("ten", s(R.string.spend_limit))
            find(named(s(R.string.spend_limit_save)) and hasClickAction()).assertIsNotEnabled()
            assertEquals(1, shown(s(R.string.spend_limit_bad)))
        } finally {
            store.brain = was[0] as Brain; store.baseUrl = was[1] as String; store.modelName = was[2] as String; store.spendCapUsd = was[3] as Double
        }
    }

    // ---- Before and after ----

    @Test fun theWipeFollowsAFingerAndAScreenReader() {
        open("card_proven")
        val wipe = find(hasContentDescription(s(R.string.wipe)))
        assertEquals(1, shown(hasStateDescription(s(R.string.wipe_state, 50))))
        wipe.performTouchInput { down(center); moveBy(Offset(60f, 0f)); moveTo(Offset(width * 0.9f, centerY)); up() }
        rule.waitForIdle()
        val now = wipe.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        assertTrue("after the drag: $now", now in 0.8f..1f)
        wipe.performSemanticsAction(SemanticsActions.SetProgress) { it(0.1f) }
        rule.waitForIdle()
        assertEquals(1, shown(hasStateDescription(s(R.string.wipe_state, 10))))
        expect()
    }

    // ---- Back through a finished job ----

    @Test fun draggingShowsTheJobAsItWas() {
        open("card_proven")
        find(hasContentDescription(s(R.string.replay))).performTouchInput { down(centerRight - Offset(20f, 0f)); (9 downTo 4).forEach { moveTo(Offset(width * it / 10f, centerY)) } }
        rule.waitForIdle()
        val steps = calls.map { it.removeSurrounding("replay(", ")").toInt() }
        assertTrue("goes back step by step: $steps", steps.size > 3 && steps == steps.sortedDescending() && steps == steps.distinct())
        assertEquals("the card makes room for the board", 0, shown(s(R.string.open_app)))
        assertTrue(shown(s(R.string.replay_step, steps.last(), 12)) == 1)
        find(hasContentDescription(s(R.string.replay))).performTouchInput { up() }
        rule.waitForIdle()
        assertEquals("stays where the finger left it", steps.size, calls.size)
        back()
        assertEquals("replay(null)", calls.last())
        assertEquals(1, shown(s(R.string.open_app)))
    }

    @Test fun lettingGoNearTheEndReturnsToNow() {
        open("card_proven")
        val bar = find(hasContentDescription(s(R.string.replay)))
        bar.performSemanticsAction(SemanticsActions.SetProgress) { it(4f) }
        rule.waitForIdle()
        assertEquals(1, shown(s(R.string.replay_step, 4, 12)))
        find(hasContentDescription(s(R.string.replay))).performSemanticsAction(SemanticsActions.SetProgress) { it(12f) }
        rule.waitForIdle()
        expect("replay(4)", "replay(12)", "replay(null)")
        assertEquals(1, shown(s(R.string.open_app)))
    }

    // ---- Hold to stop ----

    private fun hold(still: Boolean) {
        open("job_writing", still = still)
        rule.mainClock.autoAdvance = false
        val stop = find(named(s(R.string.stop_hold)) and hasClickAction())
        stop.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(580, ignoreFrameDuration = true)
        expect()
        rule.mainClock.advanceTimeBy(40, ignoreFrameDuration = true)
        expect("stopJob()")
        rule.mainClock.advanceTimeBy(2_000)
        stop.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(1_000)
        expect("stopJob()")
    }
    @Test fun stoppingTakesSixTenthsOfASecond() = hold(still = false)
    @Test fun stoppingTakesAsLongWithoutAnimations() = hold(still = true)

    @Test fun lettingGoEarlyStopsNothing() {
        open("job_writing")
        rule.mainClock.autoAdvance = false
        find(named(s(R.string.stop_hold)) and hasClickAction()).performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(400)
        find(hasClickAction() and hasText(s(R.string.stop_hold))).performTouchInput { up() }
        rule.mainClock.advanceTimeBy(2_000)
        expect()
        assertEquals("says what to do", 1, shown(s(R.string.stop_hint)))
    }

    // ---- What was typed stays ----

    private fun staysTyped(screen: String, opener: Int?, field: Int?, vararg gone: Int) {
        open(screen)
        opener?.let { press(s(it)) }
        val text = "typed before turning"
        type(text, field?.let { s(it) })
        gone.forEach { type("secret", s(it)) }
        val kept = { after: String -> remains(after, hasSetTextAction() and hasText(text)) }
        turn(true); kept("lying")
        turn(false); kept("upright again")
        recreate(); kept("after the activity was made anew")
        gone.forEach { assertEquals("a key is not written into saved state", "", find(hasSetTextAction() and named(s(it))).fetchSemanticsNode().config[SemanticsProperties.EditableText].text) }
        expect()
    }
    @Test fun theRequestStaysTyped() = staysTyped("home_new", null, null)
    @Test fun theLinkStaysTyped() = staysTyped("pair_scan", R.string.paste_link, null)
    @Test fun theChangeStaysTyped() = staysTyped("ask_change", null, null)
    @Test fun theReasonStaysTyped() = staysTyped("check_problem", R.string.check_wrong, null)
    @Test fun theModelStaysTypedButNotItsKey() = staysTyped("model_new", R.string.model_cloud_open, R.string.cloud_model, R.string.cloud_key)

    @Test fun aShortPageStartsAtTheTop() {
        open("pair_joining_code")
        val top = { find(hasContentDescription("4 8 2 7")).fetchSemanticsNode().run { positionInRoot.y / layoutInfo.density.density } }
        assertTrue("upright: ${top()} dp", top() < 160)
        turn(true); assertTrue("lying: ${top()} dp", top() < 160)
    }

    // ---- The crew ----

    @Test fun aPhoneTileOpensItsSheetWithThatPhoneFirst() {
        open("home_four")
        val far = "Pixel 8a"
        assertEquals("the fourth phone is out of sight at first", 0, shown(far))
        repeat(4) {
            if (shown(far) == 0) find(hasScrollToIndexAction()).performTouchInput { swipeLeft(startX = width * 0.8f, endX = width * 0.3f, durationMillis = 600) }
            rule.waitForIdle()
        }
        press(far)
        val names = rule.onAllNodes(SemanticsMatcher("names a phone") { n -> n.config.getOrElse(SemanticsProperties.Text) { emptyList() }.any { it.text == far || it.text == "OnePlus 10T" } }).fetchSemanticsNodes()
            .filter { it.root?.semanticsOwner?.rootSemanticsNode?.id == shownSheetRoot() }.sortedBy { it.positionInRoot.y }.map { n -> n.config[SemanticsProperties.Text].first().text }
        assertEquals(listOf(far, "OnePlus 10T"), names)
    }
    private fun shownSheetRoot() = find(named(s(R.string.phones_title))).fetchSemanticsNode().root?.semanticsOwner?.rootSemanticsNode?.id

    // ---- State that changes while it is watched ----

    private var state by mutableStateOf(CrewUiState())
    private fun watch(first: CrewUiState, still: Boolean) {
        open("list", still = still)
        state = first
        val actions = actions()
        draw { CompositionLocalProvider(LocalStill provides still) { ToliApp(state, actions, {}) } }
    }
    private val proving = Samples.all.getValue("job_proving").state
    private val done = Samples.all.getValue("card_proven").state
    private fun CrewUiState.job(change: JobUi.() -> JobUi) = copy(job = job!!.change())

    @Test fun aResultTurnsTheTileAndFillsThePip() {
        watch(proving, still = false)
        fun proved() = shown(count(R.plurals.proved_of, 6, 2, 6)) to shown(count(R.plurals.proved_of, 6, 3, 6))
        assertEquals("before", 1 to 0, proved())
        state = proving.job { copy(checks = checks.mapIndexed { i, r -> if (i == 3) r.copy(running = false, result = CheckResult(r.check.id, true)) else r }) }
        rule.waitForIdle()
        assertEquals("after", 0 to 1, proved())
        assertEquals(1, shown(hasText("Expenses are still there after a restart") and hasText(s(R.string.proved))))
    }

    /** The panes change places while tiles are turning over and sliding to new rows. */
    private fun turning(width: (Boolean) -> Unit) {
        val order = listOf(true to 3, false to 3, true to 4, false to 5, true to 5, false to 1, true to 2, false to 6)
        order.forEachIndexed { n, (wide, upTo) ->
            state = proving.job { copy(phase = if (n % 3 == 2) Phase.FIX else Phase.PROVE, checks = checks.mapIndexed { i, r -> r.copy(running = i == upTo, result = if (i < upTo) CheckResult(r.check.id, (i + n) % 4 != 0) else null) }) }
            width(wide)
        }
    }

    @Test fun theBoardCanTurnWhileItsTilesMove() {
        var wide by mutableStateOf(false)
        open("list", still = false)
        state = proving
        draw { CompositionLocalProvider(LocalStill provides false) { Box(Modifier.requiredWidth(if (wide) 760.dp else 380.dp)) { ToliApp(state, actions(), {}) } } }
        rule.mainClock.autoAdvance = false
        listOf(0L, 16L, 48L, 130L, 400L).forEach { pause ->
            turning { wide = it; rule.mainClock.advanceTimeByFrame(); rule.mainClock.advanceTimeBy(pause) }
        }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        assertEquals("every check is there once", List(6) { 1 }, proving.job!!.checks.map { shown(it.check.title) })
    }

    @Test fun thePhoneCanTurnWhileTilesMove() {
        watch(proving, still = false)
        turning { turn(it) }
        assertEquals("every check is there once", List(6) { 1 }, proving.job!!.checks.map { shown(it.check.title) })
    }

    @Test fun theBurstBelongsToTheMomentOfTheProof() {
        assumeTrue("animations are off on this phone", ValueAnimator.areAnimatorsEnabled())
        watch(done.job { copy(phase = Phase.PROVE) }, still = false)
        rule.mainClock.autoAdvance = false
        fun burst() = shown(hasTestTag("confetti"))
        assertEquals("while testing", 0, burst())
        state = done
        rule.mainClock.advanceTimeBy(200)
        assertEquals("when proved", 1, burst())
        rule.mainClock.advanceTimeBy(950)
        assertEquals("over before 1.2 seconds have passed", 0, burst())
        state = done.job { copy(replay = 3) }; rule.mainClock.advanceTimeBy(300)
        state = done; rule.mainClock.advanceTimeBy(200)
        assertEquals("not again after a replay", 0, burst())
        state = done.copy(job = null); rule.mainClock.advanceTimeBy(500)
        state = done; rule.mainClock.advanceTimeBy(200)
        assertEquals("not for an old job", 0, burst())
        state = done.copy(job = null); rule.mainClock.advanceTimeBy(500)
        state = done.job { copy(phase = Phase.PROVE) }; rule.mainClock.advanceTimeBy(200)
        state = done.job { copy(phase = Phase.STOPPED) }; rule.mainClock.advanceTimeBy(200)
        assertEquals("not for a job that was stopped", 0, burst())
    }

    /** How long the screen keeps moving after a change, on the clock of the animations. */
    private fun moving(change: () -> Unit): Long { val from = rule.mainClock.currentTime; change(); rule.waitForIdle(); return rule.mainClock.currentTime - from }

    private fun changes(still: Boolean): List<Long> {
        watch(done.job { copy(phase = Phase.PROVE, checks = checks.map { it.copy(result = null) }) }.copy(phones = proving.phones), still)
        fun tile() = find( // apart from the tap, because scrolling to it takes time too
            named("The total is right") and hasClickAction(),
        )
        return listOf(
            moving { state = state.job { copy(checks = done.job!!.checks) } },
            moving { state = done }.also { assertEquals("card", 1, shown(s(R.string.open_app))) },
            tile().let { t -> moving { t.performTouchInput { click() } } }.also { assertEquals("detail", 1, shown(s(R.string.check_wrong))) },
            moving { back() }.also { assertEquals("card again", 1, shown(s(R.string.open_app))) },
        )
    }
    @Test fun withoutAnimationsNothingWaits() = changes(still = true).let { assertTrue("$it ms", it.all { ms -> ms <= 100 }) }
    @Test fun withAnimationsThingsMove() {
        assumeTrue("animations are off on this phone", ValueAnimator.areAnimatorsEnabled())
        changes(still = false).let { assertTrue("$it ms", it.all { ms -> ms >= Motion.flip }) }
    }

    @Test fun testingAgainShowsTheLiveAppAndThenTheCard() {
        open("list")
        state = done
        var placed = 0
        draw { CompositionLocalProvider(LocalStill provides true) { ToliApp(state, actions(), { remember { placed++ }; Box(it.testTag("live app")) }) } }
        assertEquals("no live app on the card", 0, shown(hasTestTag("live app")))
        fun run(n: Int) = done.job { copy(checks = checks.mapIndexed { i, r -> r.copy(running = i == n, result = r.result.takeIf { i < n }) }) }
        state = run(2); rule.waitForIdle()
        assertEquals("live app", 1, shown(hasTestTag("live app")))
        assertEquals("two are done", 1, shown(count(R.plurals.proved_of, 6, 2, 6)))
        assertEquals("no slider meanwhile", 0, shown(hasContentDescription(s(R.string.replay))))
        state = run(4); rule.waitForIdle()
        assertEquals("four are done", 1, shown(count(R.plurals.proved_of, 6, 4, 6)))
        assertEquals("the page is the same one all the time", 1, placed)
        state = done; rule.waitForIdle()
        assertEquals("back to the card", 1, shown(s(R.string.open_app)))
    }

    @Test fun aRefusedRequestIsNotLost() {
        watch(Samples.all.getValue("home").state, still = true)
        type("a tip calculator"); press(s(R.string.build_it))
        state = state.copy(notice = "The cloud model has no credit left.")
        rule.waitForIdle()
        expect("ask(a tip calculator)")
        assertEquals("still there", 1, shown(hasSetTextAction() and hasText("a tip calculator")))
        state = proving; rule.waitForIdle(); state = Samples.all.getValue("home").state; rule.waitForIdle()
        assertEquals("gone once its job has opened", 0, shown(hasSetTextAction() and hasText("a tip calculator")))
    }

    private fun sample(name: String) = Samples.all.getValue(name).state
    private fun now(next: CrewUiState) { state = next; rule.waitForIdle() }
    private val alone = sample("home_new")
    private val two = sample("home").phones
    private val three = sample("pair_joined").phones

    @Test fun aPhoneThatLinksIsAnnounced() {
        val joined = { name: String -> shown(s(R.string.joined, name)) }
        watch(alone, still = true)
        press(s(R.string.add_phone)); expect("hostCrew()")
        now(alone.copy(pairing = PairingUi.Starting)); assertEquals("asked for, so it may say so", 1, shown(s(R.string.pair_starting)))
        now(alone.copy(pairing = PairingUi.Showing("toli://join?x=1", "", emptyList()))); assertEquals(1, shown(s(R.string.qr_label)))
        now(alone.copy(pairing = PairingUi.Confirm("OnePlus 10T", "4827"))); press(s(R.string.yes_same)); expect("hostCrew()", "confirmPair(true)")
        for (p in listOf(PairingUi.Starting, PairingUi.Showing("toli://join?x=2", "", emptyList()), PairingUi.Idle)) {
            now(alone.copy(pairing = p))
            assertEquals("on its way in $p", listOf(1, 0, 0, 0), listOf(R.string.pair_starting, R.string.qr_label, R.string.pair_ask).map { shown(s(it)) }.let { listOf(shown(s(R.string.is_joining, "OnePlus 10T"))) + it })
            now(alone.copy(pairing = p, phones = two))
            assertEquals("linked in $p", listOf(1, 1, 1, 0, 0), listOf(joined("OnePlus 10T")) + listOf(R.string.done, R.string.add_another, R.string.pair_starting, R.string.pair_ask).map { shown(s(it)) })
        }
        press(s(R.string.add_another)); expect("hostCrew()", "confirmPair(true)", "hostCrew()")
        assertEquals("only news is announced", 0, joined("OnePlus 10T"))
        now(alone.copy(phones = three)); assertEquals(1 to 0, joined(three.last().name) to joined("OnePlus 10T"))
        GalleryActivity.calls.clear(); press(s(R.string.done)); expect("cancelPairing()")
        assertTrue("back where it began", shown(s(R.string.home_question)) > 0)
    }

    @Test fun thePhoneThatJoinsIsToldToo() {
        watch(alone, still = true)
        now(alone.copy(pairing = PairingUi.Joining("OnePlus 10T", "Compare", "4827")))
        now(alone); assertEquals("on its way", 1, shown(s(R.string.joining, "OnePlus 10T")))
        now(alone.copy(phones = two)); assertEquals(1, shown(s(R.string.linked_with, "OnePlus 10T")))
        state = proving; rule.mainClock.advanceTimeBy(1_500); assertEquals("long enough to read", 1, shown(s(R.string.linked_with, "OnePlus 10T")))
        rule.mainClock.advanceTimeBy(1_500); rule.waitForIdle()
        assertEquals("the job of the crew takes over", 0 to 1, shown(s(R.string.linked_with, "OnePlus 10T")) to shown(s(R.string.stop_hold)))
    }

    @Test fun nothingAskedForNothingPromised() {
        watch(alone, still = true)
        now(alone.copy(pairing = PairingUi.Confirm("OnePlus 10T", "4827"))); press(s(R.string.yes_same)); now(alone)
        rule.mainClock.advanceTimeBy(21_000); rule.waitForIdle()
        assertEquals("the phone never came", listOf(0, 0, 1), listOf(s(R.string.pair_starting), s(R.string.is_joining, "OnePlus 10T"), s(R.string.pair_ask)).map { shown(it) })
        GalleryActivity.calls.clear(); press(s(R.string.show_new_code)); expect("hostCrew()")
    }

    @Test fun closingLeadsToTheJobThatRuns() {
        watch(alone, still = true)
        press(s(R.string.add_phone))
        now(alone.copy(phones = two, history = sample("home").history)); GalleryActivity.calls.clear()
        press(s(R.string.done)); expect("cancelPairing()", "openJob(j2)")
        now(proving) // the controller opened it
        assertEquals("the board", 1, shown(s(R.string.stop_hold)))
        GalleryActivity.calls.clear(); now(alone.copy(pairing = PairingUi.Confirm("Redmi Note 13", "1111"), job = proving.job, phones = two)); now(proving.copy(phones = three))
        press(s(R.string.done)); expect("cancelPairing()"); assertEquals("the board again", 1, shown(s(R.string.stop_hold)))
    }

    private fun wholeCode(land: Boolean) {
        open("pair_host", font = 1.5f, land = land)
        rule.waitUntil(8_000) { rule.onNode(isRoot()).fetchSemanticsNode().size.let { it.width > it.height } == land }
        val code = rule.onNode(hasContentDescription(s(R.string.qr_label))).fetchSemanticsNode()
        assertEquals("the part of the code that can be seen without scrolling", code.size.height, code.boundsInRoot.height.roundToInt())
        assertTrue("large enough for a camera", code.size.height / code.layoutInfo.density.density >= 200)
    }
    @Test fun theWholeCodeIsSeenUpright() = wholeCode(false)
    @Test fun theWholeCodeIsSeenLying() = wholeCode(true)

    @Test fun onlyAJobThatCameWithTheAppIsMarked() {
        val job = sample("home_examples").history.first()
        fun rows(example: Boolean) = shown(hasClickAction() and hasText(job.title) and if (example) hasText(s(R.string.example)) else !hasText(s(R.string.example)))
        watch(sample("home_examples").copy(history = listOf(job, job.copy(id = "own", example = false))), still = true)
        assertEquals("marked and not marked, as one part each for TalkBack", 1 to 1, rows(true) to rows(false))
        assertEquals("an owner with an own job knows what Toli does", 0, shown(s(R.string.home_about)))
        now(state.copy(history = listOf(job))); assertEquals("an owner with examples only is told", 1, shown(s(R.string.home_about)))
        press(job.title); expect("openJob(${job.id})") // without a model and alone
    }

    @Test fun aPhoneThatWantsToJoinComesToTheFront() {
        watch(Samples.all.getValue("home").state.copy(history = emptyList()), still = true)
        state = state.copy(pairing = PairingUi.Confirm("Redmi Note 13", "4827")); rule.waitForIdle()
        assertEquals(1, shown(s(R.string.confirm_question)))
        back()
        expect("cancelPairing()") // leaving is a no
    }
}
