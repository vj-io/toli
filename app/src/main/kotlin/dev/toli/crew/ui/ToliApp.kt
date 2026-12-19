package dev.toli.crew.ui

import dev.toli.core.job.ShareIn
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.tappableElement
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import dev.toli.core.Hash
import dev.toli.core.NodeId
import dev.toli.core.job.JobEvent
import dev.toli.crew.R
import dev.toli.crew.link.Hint
import kotlinx.coroutines.delay

/** What is open on top of the main screen. */
enum class Over { NONE, MODEL, PHONES, CHANGE, LEAVE, STOP, LOG, PAIR, THEME, VERSIONS, CODE, CHECKS, RULES, GITHUB }

/** What is already open and typed at the first frame. Only the debug gallery sets it. */
class Opening(val over: Over = Over.NONE, val text: String = "", val waiting: Boolean = false, val celebrate: Boolean = false, val check: String? = null, val before: List<NodeId>? = null, val linking: String? = null)
val LocalOpening = staticCompositionLocalOf { Opening() }

/**
 * Every screen of Toli. [stage] shows the app being built and is placed at most once at a time.
 * [scanner] is the camera preview for joining. [shot] loads a screenshot by its blob hash, or null when it is missing.
 * [localModelMb] is the size of this phone's model download, when known. [runningStep] is the step of the running check, when the driver reports it.
 * [hints] are the phone maker's battery settings that Home offers before a long job.
 * [meter] is this phone's meter, drawn on the screens a job is watched from.
 * [shared] is cleaned text from another app's Share: it joins the draft once, the home screen shows, then [onShared] is called.
 */
@Composable
fun ToliApp(
    state: CrewUiState, actions: CrewActions, stage: @Composable (Modifier) -> Unit,
    shot: suspend (Hash) -> ImageBitmap? = { null }, scanner: @Composable (Modifier) -> Unit = {},
    localModelMb: Int? = null, runningStep: Int? = null, hints: List<Hint> = emptyList(), meter: @Composable (Modifier) -> Unit = {},
    shared: String? = null, onShared: () -> Unit = {},
) = ToliTheme {
    val latest = rememberUpdatedState(state)
    // The code arrives many times a second. Everything except the code itself reads this copy, which stays equal between pieces.
    val s by remember { derivedStateOf(structuralEqualityPolicy()) { latest.value.run { copy(job = job?.copy(writing = "")) } } }
    val writing = remember { { latest.value.job?.writing.orEmpty() } }
    val stageNow = rememberUpdatedState(stage)
    val oneStage = remember { movableContentOf<Modifier> { stageNow.value(it) } } // the live page survives a change of screen
    val ring = remember { Ring() }
    Box(Modifier.fillMaxSize().desk().drawWithContent { drawContent(); drawRing(ring) }.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).imePadding()) {
        Screens(s, writing, actions, ring, oneStage, scanner, shot, localModelMb, runningStep, hints, meter, shared, onShared)
        s.notice?.let { Notice(it, actions::dismissNotice, Modifier.align(Alignment.BottomCenter).clearOfBar()) }
        // Three navigation buttons stand on plain paper. The gesture line has no such inset, so there the screen runs to the edge.
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().windowInsetsBottomHeight(WindowInsets.tappableElement).background(Ink.paper))
    }
    s.permissionAsk?.let { ask ->
        Question(stringResource(R.string.permission_title, ask.appTitle, capability(ask.what)), stringResource(R.string.permission_about), stringResource(R.string.allow_once), stringResource(R.string.dont_allow), false,
            { actions.answerPermission(true) }, { actions.answerPermission(false) })
    }
}

@Composable
private fun Screens(
    s: CrewUiState, writing: () -> String, actions: CrewActions, ring: Ring, stage: @Composable (Modifier) -> Unit, scanner: @Composable (Modifier) -> Unit,
    shot: suspend (Hash) -> ImageBitmap?, localModelMb: Int?, runningStep: Int?, hints: List<Hint>, meter: @Composable (Modifier) -> Unit, shared: String?, onShared: () -> Unit,
) {
    val opening = LocalOpening.current
    var over by rememberSaveable { mutableStateOf(opening.over) }
    val close = { over = Over.NONE }
    val draft = rememberSaveable { mutableStateOf(opening.text) }
    var waiting by rememberSaveable { mutableStateOf(opening.waiting) } // a request was sent while no model was set
    // A photo read into a request joins the draft once, also when it was read while another screen was open.
    var photoSeen by rememberSaveable { mutableStateOf(s.photo.n) }
    LaunchedEffect(s.photo.n) { if (s.photo.n != photoSeen) { photoSeen = s.photo.n; draft.value = "${draft.value} ${s.photo.text}".trim().take(MAX_REQUEST) } }
    LaunchedEffect(shared) { if (shared != null) { draft.value = ShareIn.append(draft.value, shared, MAX_REQUEST); over = Over.NONE; onShared() } }
    var change by rememberSaveable { mutableStateOf("") }
    var tapped by remember { mutableStateOf<NodeId?>(null) }
    val job = s.job

    // Sending a job off: the ring spreads, and when its board opens the tiles arrive in order.
    var sent by remember { mutableStateOf(false) }
    val still = still()
    LaunchedEffect(ring.at) { if (ring.at != null) { if (!still && sent) { ring.size.snapTo(0f); ring.size.animateTo(1.1f, tween(Motion.ring, easing = LinearOutSlowInEasing)) }; ring.at = null } }
    val ask = { sent = true; over = Over.NONE; actions.ask(draft.value.trim()) }
    val build = { if (s.brain is BrainUi.Ready || s.brain is BrainUi.Loading) ask() else { waiting = true; over = Over.MODEL } }
    // The request is kept until its job is really open, so a refused request is never lost.
    LaunchedEffect(job?.id) {
        if (job == null) return@LaunchedEffect
        draft.value = ""; waiting = false; if (over == Over.MODEL) close()
        delay(1_500); sent = false
    }

    // The burst belongs to the moment of the proof, not to opening an old job.
    var lastPhase by remember(job?.id) { mutableStateOf(job?.phase) }
    var celebrate by remember(job?.id) { mutableStateOf(opening.celebrate) }
    LaunchedEffect(job?.phase, job?.replay) { if (job != null && job.replay == null) { celebrate = celebrate || (job.phase == Phase.DONE && lastPhase?.ended == false); lastPhase = job.phase } }

    // Adding a phone. Who was here when the screen opened is kept, so that a phone that links meanwhile can be announced.
    var before by rememberSaveable { mutableStateOf(opening.before ?: s.phones.map { it.node }) }
    var linking by remember { mutableStateOf(opening.linking) } // the digits were compared, the phone is not in the crew yet
    var joiner by remember { mutableStateOf(false) }
    val openPair = { before = s.phones.map { it.node }; linking = null; joiner = false; over = Over.PAIR }
    val linked = s.phones.filter { !it.isSelf && it.node !in before }.map { it.name }
    LaunchedEffect(s.pairing) {
        val p = s.pairing
        // A phone that asks to join, or an answer this phone waits for, comes to the front by itself.
        if ((p is PairingUi.Confirm || p is PairingUi.Joining) && over != Over.PAIR) openPair()
        when (p) {
            is PairingUi.Joining -> { joiner = true; linking = p.host }
            is PairingUi.Confirm -> { joiner = false; linking = null }
            is PairingUi.Failed, PairingUi.Scanning -> linking = null
            else -> {}
        }
    }
    LaunchedEffect(linking, s.pairing) { if (linking != null && s.pairing !is PairingUi.Joining) { delay(20_000); linking = null } } // it did not come: offer a code again
    // Nobody has to tap on a phone that only helps: the crew's job takes over by itself.
    val helping = joiner && linked.isNotEmpty() && job != null
    LaunchedEffect(helping) { if (helping && over == Over.PAIR) { delay(2_000); if (over == Over.PAIR) close() } }
    val addPhone = { openPair(); actions.hostCrew() }
    // Closing leads back to where the owner came from, or to the job that is being worked on.
    val closePair = { actions.cancelPairing(); close(); if (job == null) s.history.firstOrNull { !it.phase.ended }?.let { actions.openJob(it.id) } }

    val working = remember(s.phones, s.lead, s.brain, job) { workers(s) }
    // Dragged back to an earlier step, the phones show what they did then, not what they do now.
    val crew = Crew(if (job?.replay == null) s.phones else s.phones.map { it.copy(doing = "") }, s.lead, s.leads, s.brain, s.stuck, working, runningStep, sent)
    val unknown = stringResource(R.string.a_phone)
    val names = remember(s.phones, job?.log) { names(s) }
    val name = { node: NodeId -> names[node] ?: "$unknown ${node.take(4)}" }
    val openLog = { over = Over.LOG }
    val openModel = { waiting = false; over = Over.MODEL }
    val openPhone = { node: NodeId -> tapped = node; over = Over.PHONES }
    val leave = { over = Over.LEAVE }
    val stop = { over = Over.STOP }

    BackHandler(job != null) { actions.closeJob() }
    when {
        over == Over.LOG && job != null -> { BackHandler(onBack = close); LogScreen(job.log, name, close) }
        over == Over.CODE && job != null -> { BackHandler(onBack = close); CodeScreen(job, actions, close) }
        over == Over.CHECKS && job != null -> { BackHandler(onBack = close); ChecksScreen(job, actions, close) }
        over == Over.PAIR -> { BackHandler(onBack = closePair); PairScreen(s.pairing, linked, linking, joiner, scanner, actions, { linking = it }, addPhone, closePair) }
        job == null -> HomeScreen(crew, s.history, s.voice, draft, ring, actions, build, openModel, { over = Over.RULES }, { over = Over.GITHUB }, openPhone, addPhone, s.photo, webView = s.webView, hints = hints)
        else -> when (screenFor(s)) {
            Screen.STAGE -> StageScreen(job, crew, stage, leave)
            Screen.PROVER -> ProverScreen(job, crew, stage, actions, openLog, leave, stop, meter)
            Screen.FINISHED -> FinishedScreen(job, crew, stage, name, celebrate, shot, actions, { change = ""; over = Over.CHANGE }, { over = Over.THEME }, { over = Over.VERSIONS }, { over = Over.CODE }, { over = Over.CHECKS }, { over = Over.GITHUB }, openPhone, openModel, openLog)
            Screen.HOME, Screen.BOARD -> BoardScreen(job, writing, crew, shot, actions, openPhone, openModel, openLog, leave, stop, meter)
        }
    }

    when (over) {
        Over.MODEL -> ModelSheet(s.brain, s.phones.firstOrNull { !it.isSelf && it.status?.brain != null }?.name, localModelMb, waiting, actions, ask, close)
        Over.PHONES -> PhonesSheet(s.phones, tapped, addPhone, leave, close, s.learned)
        Over.CHANGE -> Sheet(close) {
            Head(stringResource(R.string.change_app))
            Say(stringResource(R.string.change_about))
            LabelledField(change, { change = it }, stringResource(R.string.change_label), lines = 3)
            DeskButton(stringResource(R.string.change_send), { close(); actions.changeJob(change.trim()) }, Modifier.fillMaxWidth(), Look.MAIN, enabled = change.isNotBlank())
        }
        Over.THEME -> job?.let { ThemeSheet(it.theme, actions, close) }
        Over.VERSIONS -> job?.let { VersionsSheet(it, actions, close) }
        Over.LEAVE -> Question(stringResource(R.string.leave_title), stringResource(R.string.leave_about), stringResource(R.string.leave_crew), stringResource(R.string.stay), true, { close(); actions.leaveCrew() }, close)
        Over.STOP -> Question(stringResource(R.string.stop_title), stringResource(R.string.stop_about), stringResource(R.string.stop), stringResource(R.string.keep_going), true, { close(); actions.stopJob() }, close)
        Over.RULES -> RulesSheet(s.rules, actions, close)
        Over.GITHUB -> GitHubSheet(s.github, job, actions, close)
        Over.NONE, Over.LOG, Over.PAIR, Over.CODE, Over.CHECKS -> {}
    }
}

/** Names for the phones in a log, including those that have left: a proof carries the name of its phone. */
private fun names(s: CrewUiState): Map<NodeId, String> =
    s.job?.log.orEmpty().mapNotNull { (it.event as? JobEvent.Proved)?.proof }.associate { it.by to phoneName(it.device) } + s.phones.associate { it.node to it.name }

@Composable
private fun Notice(text: String, onClose: () -> Unit, modifier: Modifier) = CompositionLocalProvider(LocalGround provides Ground.INK) {
    Row(modifier.fillMaxWidth().padding(Space.s).background(Ink.ink, Shapes.button).heightIn(min = Space.touch).padding(start = Space.l), verticalAlignment = Alignment.CenterVertically) {
        Say(text, Type.body, Modifier.weight(1f).padding(vertical = Space.m).semantics { liveRegion = LiveRegionMode.Polite })
        IcoButton(R.drawable.ic_close, stringResource(R.string.close), onClose)
    }
}
