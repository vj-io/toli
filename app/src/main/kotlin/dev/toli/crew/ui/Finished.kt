package dev.toli.crew.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.toli.core.Hash
import dev.toli.core.NodeId
import dev.toli.core.job.ImproveQueue
import dev.toli.core.job.Mistake
import dev.toli.core.job.Note
import dev.toli.core.job.Proof
import dev.toli.core.prove.CLICK
import dev.toli.core.prove.COMPARE
import dev.toli.core.prove.FILTER
import dev.toli.core.prove.MATH
import dev.toli.core.prove.NUMBER
import dev.toli.core.prove.SAVE
import dev.toli.core.prove.Strength
import dev.toli.crew.R
import kotlin.math.roundToInt

/**
 * The end of a job: the evidence card, and below it a slider that runs back through the log. While it is dragged the board
 * shows the job as it was at that step. While the app is tested again, the live app takes the place of the card.
 * [celebrate] is true when the proof just came in.
 */
@Composable
fun FinishedScreen(
    job: JobUi, crew: Crew, stage: @Composable (Modifier) -> Unit, name: (NodeId) -> String, celebrate: Boolean, shot: suspend (Hash) -> ImageBitmap?, actions: CrewActions,
    onChange: () -> Unit, onTheme: () -> Unit, onVersions: () -> Unit, onCode: () -> Unit, onChecks: () -> Unit, onGitHub: () -> Unit, onPhone: (NodeId) -> Unit, onModel: () -> Unit, onLog: () -> Unit,
) = Box {
    val elsewhere = remember(job.log.size, crew.phones) { builtElsewhere(job.log, crew.phones.firstOrNull { it.isSelf }?.node).map(name) }
    WithDetail(job, crew.step, shot, actions) { open, bounds ->
        Column(Modifier.fillMaxSize()) {
            TopRow(actions::closeJob, label = stringResource(R.string.back)) { Overflow(onLog) }
            Box(Modifier.weight(1f)) {
                when {
                    job.replay != null -> Board(job, { "" }, crew, open, bounds, onPhone, onModel)
                    job.testingAgain -> TestingAgain(job, crew, stage, open, bounds)
                    else -> EvidenceCard(job, celebrate, shot, actions, open, bounds, onChange, onTheme, onVersions, onCode, onChecks, onGitHub, elsewhere)
                }
            }
            if (!job.testingAgain) Scrubber(job, name, actions)
        }
    }
    if (celebrate) Confetti()
}

/** The checks of a finished app run once more: the app itself where it is being tested, and its tiles as they turn over. */
@Composable
private fun TestingAgain(job: JobUi, crew: Crew, stage: @Composable (Modifier) -> Unit, open: (String) -> Unit, bounds: @Composable (String) -> Modifier) {
    val side = Modifier.padding(horizontal = Space.l)
    TwoPane(last = true, start = {
        HeaderTile(job, side, Phase.PROVE)
        if (testsHere(job, crew.phones)) Box(side.fillMaxWidth().height(380.dp).border(Edge.line, Ink.ink, Shapes.tile).padding(Edge.line).clip(Shapes.tile)) { stage(Modifier.fillMaxSize()) }
        else Tile(side.fillMaxWidth(), Face.WORK) { Say(stringResource(R.string.who_does, job.checks.firstNotNullOfOrNull { it.by } ?: stringResource(R.string.a_phone), stringResource(R.string.doing_prove)), Type.strong) }
    }, end = { CheckTiles(job, job.checks, crew.step, false, open, bounds, side) })
}

@Composable
private fun EvidenceCard(
    job: JobUi, celebrate: Boolean, shot: suspend (Hash) -> ImageBitmap?, actions: CrewActions, open: (String) -> Unit, bounds: @Composable (String) -> Modifier, onChange: () -> Unit, onTheme: () -> Unit, onVersions: () -> Unit, onCode: () -> Unit, onChecks: () -> Unit, onGitHub: () -> Unit, elsewhere: List<String>,
) {
    val good = isProved(job)
    val bugs = remember(job) { bugsFixed(job) }
    val side = Modifier.padding(horizontal = Space.l)
    TwoPane(gap = Space.l, start = {
        Tile(side.fillMaxWidth(), if (good) Face.FIXED else Face.WAIT, PaddingValues(Space.l)) { CardFace(job, good, celebrate, shot) }
        PhoneLoad(job, elsewhere, side)
        job.improve?.let { ImproveTile(it, actions, side) }
        job.why?.let {
            if (good) Tile(side.fillMaxWidth(), Face.WORK) { Say(said(it), Type.strong) } // the proven app waits for something, nothing failed
            else Tile(side.fillMaxWidth()) { Badge(stringResource(R.string.problem), Face.PROBLEM); Say(said(it), Type.strong) }
        }
        val repairs = remember(job) { checksRepaired(job) }
        if (repairs.isNotEmpty()) Tile(side.fillMaxWidth()) {
            Badge(pluralStringResource(R.plurals.checks_repaired, repairs.size, repairs.size), Face.FIXED)
            repairs.forEach { Say("${checkTitle(it.old.title)}: ${said(it.reason)}") }
        }
        remember(job) { a11yOf(job) }?.let { A11yTile(it, actions::changeJob, side) }
        strengthShown(job)?.let { Breakages(it, side) }
        CardButtons(job, good, actions, onChange, onTheme, onVersions, onCode, onChecks, onGitHub, side)
    }, end = {
        if (!good) AppErrors(job, side)
        bugs.forEach { key(it.check) { BugTile(it, shot, side) } }
        if (job.checks.isNotEmpty()) {
            Head(stringResource(R.string.card_checks), side.padding(top = Space.s))
            TwoColumns(job.checks.map { faceOf(it) == Face.PROBLEM }, side) {
                job.checks.forEach { row ->
                    key(row.check.id) {
                        Tile(bounds(row.check.id), if (faceOf(row) == Face.FIXED) Face.FIXED else Face.WAIT, onClick = { open(row.check.id) }, clickLabel = stringResource(R.string.open_check)) {
                            Say(checkTitle(row.check.title), Type.strong)
                            CheckBadge(row, faceOf(row), null)
                            if (faceOf(row) == Face.PROBLEM) ExpectedGot(row.result?.expected, row.result?.got)
                        }
                    }
                }
            }
        }
    })
}

/** How many deliberately broken copies of the proved app its checks caught, and which were not caught. */
@Composable
private fun Breakages(s: Strength, modifier: Modifier) = Tile(modifier.fillMaxWidth()) {
    Badge(pluralStringResource(R.plurals.strength_caught, s.tried, s.caught, s.tried), if (s.missed.isEmpty()) Face.FIXED else Face.WAIT)
    Say(stringResource(R.string.strength_about))
    s.missed.forEach { Say(stringResource(R.string.strength_missed, stringResource(breakage(it))), Type.strong) }
    if (s.skipped > 0) Say(pluralStringResource(R.plurals.strength_skipped, s.skipped, s.skipped))
}

private fun breakage(kind: String) = when (kind) {
    SAVE -> R.string.strength_save
    FILTER -> R.string.strength_filter
    MATH -> R.string.strength_math
    COMPARE -> R.string.strength_compare
    NUMBER -> R.string.strength_number
    CLICK -> R.string.strength_click
    else -> R.string.strength_other
}

/** What people photograph: the app, the verdict, the phones that gave it and what they measured. */
@Composable
private fun CardFace(job: JobUi, good: Boolean, celebrate: Boolean, shot: suspend (Hash) -> ImageBitmap?) {
    Head(job.title.ifEmpty { stringResource(R.string.untitled) }, style = Type.hero)
    if (job.request != job.title) Request(job.request)
    FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(Space.l), Arrangement.spacedBy(Space.s), Alignment.CenterVertically) {
        Stamp(stringResource(if (good) R.string.proved else R.string.not_proved), if (good) Face.FIXED else Face.PROBLEM, land = celebrate)
        if (job.checks.any { it.result != null }) Say(provedWords(proved(job.checks), job.checks.size), Type.strong) else Say(stringResource(R.string.no_check_ran), Type.strong)
    }
    val proofs = remember(job) { finalProofs(job) }
    if (proofs.isNotEmpty()) Witnesses(proofs, shot)
    HorizontalDivider(thickness = Edge.line, color = Ink.ink)
    val facts = listOfNotNull(
        job.version?.let { stringResource(R.string.version, short(it)) },
        job.endedAt?.takeIf { job.startedAt > 0 }?.let { stringResource(R.string.took, lasted(it - job.startedAt)) },
        job.endedAt?.let { day(it) },
        job.cost?.let { c -> c.inr?.let { stringResource(R.string.app_cost, rupees(it)) } ?: stringResource(R.string.app_tokens, (c.inTokens + c.outTokens).toString()) },
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.l), verticalArrangement = Arrangement.spacedBy(Space.xs)) { facts.forEach { Say(it, Type.label) } }
}

/** The app's improvement queue: the last outcome, what waits, and "Improve now". */
@Composable
private fun ImproveTile(q: ImproveQueue, actions: CrewActions, modifier: Modifier) {
    if (q.items.isEmpty() && q.run == null && q.note == null) return
    Tile(modifier.fillMaxWidth(), if (q.run != null) Face.WORK else Face.WAIT) {
        q.note?.takeIf { q.run == null }?.let { Say(noteWords(it), Type.strong) }
        if (q.run != null) Say(stringResource(R.string.improve_working), Type.strong)
        if (q.items.isNotEmpty()) {
            Head(pluralStringResource(R.plurals.improve_queue, q.items.size, q.items.size))
            Say(stringResource(R.string.improve_about), Type.small)
            q.items.forEach { m ->
                val words = when {
                    m.kind == Mistake.Kind.REPORT -> m.text
                    m.seen > 1 -> pluralStringResource(R.plurals.improve_seen, m.seen, m.text, m.seen)
                    else -> stringResource(R.string.improve_error, m.text)
                }
                val remove = stringResource(R.string.improve_remove_item, m.text)
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Space.s), Alignment.CenterVertically) {
                    Say(words, modifier = Modifier.weight(1f))
                    DeskButton(stringResource(R.string.improve_remove), { actions.dropImprovement(m.text) }, Modifier.semantics { contentDescription = remove })
                }
            }
            DeskButton(stringResource(R.string.improve_now), actions::improveNow, Modifier.fillMaxWidth(), Look.MAIN, R.drawable.ic_again, enabled = q.run == null)
        }
    }
}

/** "Improved overnight: fixed 2 errors, added ‘…’. All 6 checks passed.", or why the app stayed as it was. */
@Composable
private fun noteWords(n: Note): String {
    if (!n.improved) return stringResource(R.string.improve_kept, said(n.why))
    val parts = listOfNotNull(n.errors.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.improve_fixed, it, it) }) +
        n.added.map { stringResource(R.string.improve_added, if (it.length > 60) it.take(59) + "…" else it) }
    return stringResource(R.string.improve_done, parts.joinToString(", "), pluralStringResource(R.plurals.improve_checks, n.checks, n.checks))
}

/** Rounded to the paisa below 100 rupees, to the rupee above. */
fun rupees(inr: Double): String = number(if (inr < 100) cents(inr) else Math.round(inr).toDouble())
fun cents(v: Double): Double = Math.round(v * 100) / 100.0

/** One phone stands beside its facts; several stand in a row, joined by the wire. */
@Composable
private fun Witnesses(proofs: List<Proof>, shot: suspend (Hash) -> ImageBitmap?) = BoxWithConstraints(Modifier.fillMaxWidth().padding(top = Space.s)) {
    val one = proofs.size == 1
    val cell = if (one) maxWidth else maxOf((maxWidth - Space.l * (proofs.size - 1)) / proofs.size, 132.dp)
    val frame = if (one) Modifier.width(132.dp).heightIn(140.dp, 230.dp) else Modifier.fillMaxWidth().height(190.dp)
    Row(Modifier.horizontalScroll(rememberScrollState()).drawBehind { if (!one) drawLine(Ink.ink, Offset(0f, 95.dp.toPx()), Offset(size.width - cell.toPx(), 95.dp.toPx()), Edge.line.toPx()) }, Arrangement.spacedBy(Space.l)) {
        proofs.forEach { p ->
            val name = phoneName(p.device)
            @Composable fun picture() = Shot(p.shot ?: p.results.lastOrNull { it.shot != null }?.shot, stringResource(R.string.screenshot_of, name), shot, frame)
            @Composable fun facts() = Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                Say(name, if (one) Type.title else Type.strong)
                measured(p.metrics).forEach { (what, value) -> Column(Modifier.semantics(mergeDescendants = true) {}) { Say(what, Type.label); Say(value, Type.strong) } }
            }
            if (one) Row(Modifier.width(cell), Arrangement.spacedBy(Space.l)) { picture(); facts() }
            else Column(Modifier.width(cell), Arrangement.spacedBy(Space.s)) { picture(); facts() }
        }
    }
}

@Composable
private fun CardButtons(job: JobUi, good: Boolean, actions: CrewActions, onChange: () -> Unit, onTheme: () -> Unit, onVersions: () -> Unit, onCode: () -> Unit, onChecks: () -> Unit, onGitHub: () -> Unit, modifier: Modifier) = Column(modifier, Arrangement.spacedBy(Space.s)) {
    val wide = Modifier.fillMaxWidth()
    @Composable fun Open(m: Modifier) = DeskButton(stringResource(R.string.open_app), { actions.runApp(job.id, null) }, m, Look.MAIN, R.drawable.ic_play)
    @Composable fun TestAgain(m: Modifier) = DeskButton(stringResource(R.string.test_again), actions::proveAgain, m, icon = R.drawable.ic_check)
    if (good) {
        if (LocalDensity.current.fontScale > 1.15f) { Open(wide); TestAgain(wide) }
        else Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) { Open(Modifier.weight(1f)); TestAgain(Modifier.weight(1f)) }
        DeskButton(stringResource(R.string.add_to_home), { actions.pinApp(job.id, null) }, wide, icon = R.drawable.ic_pin)
        DeskButton(stringResource(R.string.share), { actions.shareApp(job.id, null) }, wide, icon = R.drawable.ic_share)
    } else {
        DeskButton(stringResource(R.string.try_again), actions::retryJob, wide, Look.MAIN, R.drawable.ic_again)
        // A change or a test run failed, but an earlier version was proven: that one can still be used.
        job.proven?.takeIf { it != job.version }?.let { proven ->
            DeskButton(stringResource(R.string.open_proven), { actions.runApp(job.id, proven) }, wide, icon = R.drawable.ic_play)
            DeskButton(stringResource(R.string.add_proven), { actions.pinApp(job.id, proven) }, wide, icon = R.drawable.ic_pin)
            DeskButton(stringResource(R.string.share_proven), { actions.shareApp(job.id, proven) }, wide, icon = R.drawable.ic_share)
        }
        if (job.version != null) {
            DeskButton(stringResource(R.string.open_unproved), { actions.runApp(job.id, null) }, wide, icon = R.drawable.ic_play)
            if (job.checks.isNotEmpty()) TestAgain(wide)
        }
    }
    DeskButton(stringResource(R.string.change_app), onChange, wide, icon = R.drawable.ic_edit)
    if (job.version != null) {
        DeskButton(stringResource(R.string.theme_title), onTheme, wide, icon = R.drawable.ic_fill)
        DeskButton(stringResource(R.string.versions_title), onVersions, wide, icon = R.drawable.ic_log)
        DeskButton(stringResource(R.string.code_title), onCode, wide, icon = R.drawable.ic_edit)
        DeskButton(stringResource(R.string.checks_title), onChecks, wide, icon = R.drawable.ic_check)
        DeskButton(stringResource(R.string.github_title), onGitHub, wide, icon = R.drawable.ic_share)
    }
    DeskButton(stringResource(R.string.trace_title), { actions.exportSteps(true) }, wide, icon = R.drawable.ic_share)
    DeskButton(stringResource(R.string.trace_text_button), { actions.exportSteps(false) }, wide, icon = R.drawable.ic_share)
    job.phone?.let { on -> DeskButton(stringResource(if (on) R.string.bridge_stop else R.string.bridge_start), { actions.allowPhone(job.id, !on) }, wide, icon = if (on) R.drawable.ic_stop else R.drawable.ic_check) }
}

/** A bug that was caught and fixed. With both pictures, a handle wipes from the broken app to the working one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BugTile(bug: Bug, shot: suspend (Hash) -> ImageBitmap?, modifier: Modifier) = Tile(modifier.fillMaxWidth(), pad = PaddingValues(Space.l)) {
    val before by produceState<ImageBitmap?>(null, bug.before) { value = bug.before?.let { shot(it) } }
    val after by produceState<ImageBitmap?>(null, bug.after) { value = bug.after?.let { shot(it) } }
    Badge(stringResource(R.string.bug_fixed), Face.FIXED)
    Head(checkTitle(bug.title))
    ExpectedGot(bug.expected, bug.got)
    val old = before; val new = after
    if (old == null || new == null) return@Tile
    var part by rememberSaveable { mutableFloatStateOf(0.5f) }
    val label = stringResource(R.string.wipe)
    val state = stringResource(R.string.wipe_state, (part * 100).roundToInt())
    Box(Modifier.fillMaxWidth().height(360.dp).clip(Shapes.button).background(Ink.paper).border(Edge.line, Ink.ink, Shapes.button)) {
        val picture = Modifier.fillMaxSize().padding(Edge.line).clip(Shapes.card)
        fun edge(width: Float, knob: Float) = knob / 2 + part * (width - knob)
        Image(new, null, picture, contentScale = ContentScale.FillWidth, alignment = Alignment.TopCenter)
        Image(old, null, picture.drawWithContent { val x = edge(size.width, Space.touch.toPx()); clipRect(right = x) { this@drawWithContent.drawContent() } }, contentScale = ContentScale.FillWidth, alignment = Alignment.TopCenter)
        Badge(stringResource(R.string.before), Face.PROBLEM, Modifier.align(Alignment.TopStart).padding(Space.m))
        Badge(stringResource(R.string.after), Face.FIXED, Modifier.align(Alignment.TopEnd).padding(Space.m))
        Slider(
            part, { part = it }, Modifier.fillMaxSize().semantics { contentDescription = label; stateDescription = state },
            thumb = {
                // The system's back gesture starts at the same edge, so the handle keeps its own touches.
                Box(Modifier.size(Space.touch, 356.dp).systemGestureExclusion().drawBehind {
                    drawLine(Ink.ink, Offset(center.x, 0f), Offset(center.x, size.height), Edge.heavy.toPx())
                    drawCircle(Ink.tile, 18.dp.toPx()); drawCircle(Ink.ink, 18.dp.toPx(), style = Stroke(Edge.line.toPx()))
                    val a = 7.dp.toPx(); val b = 4.dp.toPx()
                    for (s in listOf(-1f, 1f)) { drawLine(Ink.ink, center + Offset(s * a, 0f), center + Offset(s * (a - b), -b), Edge.line.toPx()); drawLine(Ink.ink, center + Offset(s * a, 0f), center + Offset(s * (a - b), b), Edge.line.toPx()) }
                })
            },
            track = { Box(Modifier.fillMaxWidth().height(356.dp)) },
        )
    }
}

/** Runs back and forth through the log of a finished job. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Scrubber(job: JobUi, name: (NodeId) -> String, actions: CrewActions) {
    // While replaying, the state may carry only the lines up to that step, so the full log is kept from before.
    var full by remember(job.id) { mutableStateOf(job.log) }
    SideEffect { if (job.replay == null || job.log.size > full.size) full = job.log }
    val total = full.size
    if (total < 2) return
    val haptic = LocalHapticFeedback.current
    var finger by remember { mutableStateOf<Int?>(null) }
    val step = finger ?: job.replay ?: total
    BackHandler(job.replay != null) { actions.replay(null) }
    val words = full.getOrNull(step - 1)?.let { logWords(it, name) }.orEmpty()
    val label = stringResource(R.string.replay)
    Column(Modifier.fillMaxWidth().panel(left = true).clearOfBar().padding(horizontal = Space.l, vertical = Space.s)) {
        if (step < total || finger != null) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Space.m), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Say(stringResource(R.string.replay_step, step, total), Type.label)
                Say(words, Type.small.copy(color = Ink.ink), maxLines = 2, minLines = 2)
            }
            DeskButton(stringResource(R.string.replay_now), { finger = null; actions.replay(null) })
        } else Say(label, Type.label)
        Slider(
            step.toFloat(), { v ->
                val to = v.roundToInt()
                if (to != step) { finger = to; haptic.performHapticFeedback(HapticFeedbackType.SegmentTick); actions.replay(to) }
            },
            Modifier.fillMaxWidth().height(Space.touch).semantics { contentDescription = label; stateDescription = words }, onValueChangeFinished = { finger?.let { if (replayStep(it, total) == null) actions.replay(null) }; finger = null },
            valueRange = 1f..total.toFloat(), steps = (total - 2).coerceAtLeast(0),
            thumb = { Box(Modifier.size(30.dp).background(Ink.tile, Shapes.pill).border(Edge.heavy, Ink.ink, Shapes.pill)) },
            track = {
                Box(Modifier.fillMaxWidth().height(14.dp).background(Ink.tile, Shapes.pill).drawBehind {
                    drawRoundRect(Ink.fixed, size = Size(size.width * (step - 1) / (total - 1), size.height), cornerRadius = CornerRadius(size.height / 2))
                }.border(Edge.line, Ink.ink, Shapes.pill))
            },
        )
    }
}

/** Squares like the pips. They drop in from above the card, fall past it once and are gone in two beats. Nothing is drawn when animations are off. */
@Composable
private fun Confetti() {
    if (still()) return
    val t = remember { Animatable(0f) }
    LaunchedEffect(Unit) { t.animateTo(1f, tween(Motion.ring * 2, easing = LinearEasing)) }
    val bits = remember { List(44) { i -> val r = kotlin.random.Random(i); floatArrayOf(r.nextFloat() * 2 - 1, r.nextFloat(), r.nextFloat() * 360, 6 + r.nextFloat() * 8) } }
    if (t.value < 1f) Canvas(Modifier.fillMaxSize().testTag("confetti")) {
        val s = t.value
        val left = ((1 - s) / 0.3f).coerceAtMost(1f) // they shrink away at the end instead of lying over the words
        bits.forEachIndexed { i, (side, up, turn, big) ->
            val c = Offset(size.width * (0.5f + side * (0.5f + 0.1f * s)), size.height * (-0.04f - up * 0.3f + s * (0.5f + 0.7f * s)))
            val w = big.dp.toPx() * left
            rotate(turn + s * 240, c) {
                drawRect(when (i % 3) { 0 -> Ink.fixed; 1 -> Ink.tile; else -> Ink.ink }, c - Offset(w / 2, w / 2), Size(w, w))
                drawRect(Ink.ink, c - Offset(w / 2, w / 2), Size(w, w), style = Stroke(Edge.line.toPx()))
            }
        }
    }
}
