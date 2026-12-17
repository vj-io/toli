package dev.toli.crew.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import dev.toli.core.Hash
import dev.toli.core.NodeId
import dev.toli.core.job.JobEvent
import dev.toli.crew.R

/** What is open on top of the main screen. */
enum class Over { NONE, MODEL, PHONES, CHANGE, DISPUTE, LEAVE, LOG, PAIR }

/** What is already open and typed at the first frame. Only the debug gallery sets it. */
class Opening(val over: Over = Over.NONE, val text: String = "", val waiting: Boolean = false, val disputed: String? = null)
val LocalOpening = staticCompositionLocalOf { Opening() }

/**
 * Every screen of Toli. [stage] shows the app being built and is placed at most once at a time.
 * [scanner] is the camera preview for joining. [shot] loads a screenshot by its blob hash, or null when it is missing.
 * [localModelMb] is the size of this phone's model download, when known. [runningStep] is the step of the running check, when the driver reports it.
 */
@Composable
fun ToliApp(
    state: CrewUiState, actions: CrewActions, stage: @Composable (Modifier) -> Unit,
    scanner: @Composable (Modifier) -> Unit = {}, shot: suspend (Hash) -> ImageBitmap? = { null },
    localModelMb: Int? = null, runningStep: Int? = null,
) = ToliTheme {
    val latest = rememberUpdatedState(state)
    // The code arrives many times a second. Everything except the code itself reads this copy, which stays equal between tokens.
    val s by remember { derivedStateOf(structuralEqualityPolicy()) { latest.value.run { copy(job = job?.copy(writing = "")) } } }
    val writing = remember { { latest.value.job?.writing.orEmpty() } }
    val stageNow = rememberUpdatedState(stage)
    val oneStage = remember { movableContentOf<Modifier> { stageNow.value(it) } } // the live page survives a change of screen

    CompositionLocalProvider(LocalContentColor provides Ink.text, LocalTextStyle provides Type.bodyText) {
        Box(Modifier.fillMaxSize().background(Ink.ground).windowInsetsPadding(WindowInsets.safeDrawing)) {
            Screens(s, writing, actions, oneStage, scanner, shot, localModelMb, runningStep)
            s.notice?.let { Notice(it, actions::dismissNotice, Modifier.align(Alignment.BottomCenter)) }
        }
        s.permissionAsk?.let { PermissionDialog(it, actions) }
    }
}

@Composable
private fun Screens(
    s: CrewUiState, writing: () -> String, actions: CrewActions, stage: @Composable (Modifier) -> Unit, scanner: @Composable (Modifier) -> Unit,
    shot: suspend (Hash) -> ImageBitmap?, localModelMb: Int?, runningStep: Int?,
) {
    val opening = LocalOpening.current
    var over by rememberSaveable { mutableStateOf(opening.over) }
    val close = { over = Over.NONE }
    val draft = rememberSaveable { mutableStateOf(opening.text) }
    var waiting by rememberSaveable { mutableStateOf(opening.waiting) }   // a request was sent while no model was set
    var change by rememberSaveable { mutableStateOf("") }
    var disputed by rememberSaveable { mutableStateOf(opening.disputed) }
    val job = s.job
    val working = remember(s.phones, s.lead, job) { workers(s) }
    val openLog = { over = Over.LOG }
    val leave = { over = Over.LEAVE }
    val dispute = { row: CheckRow -> disputed = row.check.id; change = ""; over = Over.DISPUTE }

    // The request is kept until its job is really open, so a refused request is never lost.
    LaunchedEffect(job?.id) { if (job != null) { draft.value = ""; waiting = false; if (over == Over.MODEL) close() } }
    val build = {
        if (s.brain is BrainUi.Ready || s.brain is BrainUi.Loading) { over = Over.NONE; actions.ask(draft.value.trim()) }
        else { waiting = true; over = Over.MODEL }
    }

    // A phone that asks to join, or an answer this phone waits for, comes to the front by itself.
    val pairingNow = s.pairing is PairingUi.Confirm || s.pairing is PairingUi.Joining
    LaunchedEffect(pairingNow) { if (pairingNow) over = Over.PAIR }
    var wasJoining by remember { mutableStateOf(false) }
    LaunchedEffect(s.pairing) {
        if (wasJoining && s.pairing == PairingUi.Idle && over == Over.PAIR) close()
        wasJoining = pairingNow
    }
    val addPhone = { over = Over.PAIR; actions.hostCrew() }
    val closePair = { if (s.pairing is PairingUi.Confirm) actions.confirmPair(false); close() }

    BackHandler(job != null) { actions.closeJob() }
    when (over) {
        Over.LOG -> if (job != null) {
            BackHandler(onBack = close)
            val unknown = stringResource(R.string.a_phone)
            val names = remember(s.phones, job.log) { names(s) }
            LogScreen(job.log, { names[it] ?: "$unknown ${it.take(4)}" }, close)
        }
        Over.PAIR -> {
            BackHandler(onBack = closePair)
            PairScreen(s.pairing, scanner, actions, closePair)
        }
        else -> when (if (job == null) Screen.HOME else screenFor(s)) {
            Screen.HOME -> HomeScreen(s.phones, s.lead, s.brain, s.history, s.voice, draft, actions, build, { waiting = false; over = Over.MODEL }, { over = Over.PHONES }, addPhone)
            Screen.JOB -> JobScreen(job!!, writing, s.phones, s.lead, s.leads, s.brain, working, actions, { over = Over.PHONES }, { over = Over.MODEL }, openLog, leave, dispute)
            Screen.STAGE -> StageScreen(job!!, s.phones, working, stage, leave)
            Screen.PROVER -> ProverScreen(job!!, s.leads, runningStep, stage, actions, openLog, leave)
            Screen.CARD -> CardScreen(job!!, shot, actions, { change = ""; over = Over.CHANGE }, openLog, dispute)
        }
    }

    when (over) {
        Over.MODEL -> ModelSheet(s.brain, s.phones.firstOrNull { !it.isSelf && it.status?.brain != null }?.name, localModelMb, waiting, actions, { over = Over.NONE; actions.ask(draft.value.trim()) }, close)
        Over.PHONES -> PhonesSheet(s.phones, addPhone, leave, close)
        Over.CHANGE -> AskSheet(stringResource(R.string.change_title), stringResource(R.string.change_about), stringResource(R.string.change_label), stringResource(R.string.change_send), change, { change = it }, close) { close(); actions.changeJob(change.trim()) }
        Over.DISPUTE -> job?.checks?.firstOrNull { it.check.id == disputed }?.let { row ->
            AskSheet(stringResource(R.string.check_wrong), row.check.title, stringResource(R.string.dispute_label), stringResource(R.string.dispute_send), change, { change = it }, close) { close(); actions.dropCheck(row.check.id, change.trim()) }
        }
        Over.LEAVE -> AskDialog(stringResource(R.string.leave_title), stringResource(R.string.leave_about), stringResource(R.string.leave_crew), stringResource(R.string.stay), { close(); actions.leaveCrew() }, close)
        Over.NONE, Over.LOG, Over.PAIR -> {}
    }
}

/** Names for the phones in a log, including those that have left: a proof carries the name of its phone. */
private fun names(s: CrewUiState): Map<NodeId, String> =
    s.job?.log.orEmpty().mapNotNull { (it.event as? JobEvent.Proved)?.proof }.associate { it.by to it.device } + s.phones.associate { it.node to it.name }

@Composable
private fun Notice(text: String, onClose: () -> Unit, modifier: Modifier) =
    Row(modifier.fillMaxWidth().padding(Space.s).background(Ink.panelHigh, Shapes.panel).heightIn(min = Space.touch).padding(start = Space.m), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f).padding(vertical = Space.s).semantics { liveRegion = LiveRegionMode.Polite }, style = Type.bodyText)
        IcoButton(R.drawable.ic_close, stringResource(R.string.close), onClose)
    }

@Composable
private fun PermissionDialog(ask: PermissionAsk, actions: CrewActions) = AskDialog(
    stringResource(R.string.permission_title, ask.appTitle, capability(ask.what)), stringResource(R.string.permission_about),
    stringResource(R.string.allow_once), stringResource(R.string.dont_allow), { actions.answerPermission(true) }, { actions.answerPermission(false) },
)
