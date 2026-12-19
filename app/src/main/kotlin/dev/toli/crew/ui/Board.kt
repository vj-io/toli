package dev.toli.crew.ui

import android.text.format.DateUtils
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.animateBounds
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toli.core.Hash
import dev.toli.core.NodeId
import dev.toli.core.job.JobEvent
import dev.toli.core.job.LogEntry
import dev.toli.crew.R
import kotlinx.coroutines.delay

/** What the board needs besides the job. [fresh] is true when this job was just sent off, so its tiles arrive one after another. */
@androidx.compose.runtime.Immutable
data class Crew(val phones: List<PhoneUi>, val lead: NodeId?, val leads: Boolean, val brain: BrainUi, val stuck: Boolean, val working: List<NodeId>, val step: Int?, val fresh: Boolean)

/** [job] comes without the code being written; that arrives through [writing], so a new piece of code redraws only the code tile. */
@Composable
fun BoardScreen(
    job: JobUi, writing: () -> String, crew: Crew, shot: suspend (Hash) -> ImageBitmap?, actions: CrewActions,
    onPhone: (NodeId) -> Unit, onModel: () -> Unit, onLog: () -> Unit, onLeave: () -> Unit, onStop: () -> Unit,
    meter: @Composable (Modifier) -> Unit = {},
) = WithDetail(job, crew.step, shot, actions) { open, bounds ->
    Column(Modifier.fillMaxSize()) {
        TopRow(actions::closeJob, label = stringResource(R.string.back)) { Elapsed(job.startedAt); Overflow(onLog, onModel.takeIf { crew.leads }) }
        meter(Modifier.padding(horizontal = Space.l))
        Board(job, writing, crew, open, bounds, onPhone, onModel, Modifier.weight(1f), actions::retryJob)
        Box(Modifier.clearOfBar().padding(start = Space.l, end = Space.l - Edge.hard, top = Space.s, bottom = Space.s)) {
            if (crew.leads) HoldButton(stringResource(R.string.stop_hold), stringResource(R.string.stop_hint), actions::stopJob, onStop, Modifier.fillMaxWidth())
            else DeskButton(stringResource(R.string.leave_crew), onLeave, Modifier.fillMaxWidth())
        }
    }
}

/** The tiles of a job. Also drawn without its buttons when a finished job is dragged back to an earlier step. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Board(
    job: JobUi, writing: () -> String, crew: Crew, open: (String) -> Unit, bounds: @Composable (String) -> Modifier,
    onPhone: (NodeId) -> Unit, onModel: () -> Unit, modifier: Modifier = Modifier, onGoOn: () -> Unit = {},
) {
    val hadChecks = remember { job.checks.isNotEmpty() }
    val side = Modifier.padding(horizontal = Space.l)
    TwoPane(modifier, Space.m, start = {
        Request(job.request, side)
        HeaderTile(job, side.arrive(0, crew.fresh))
        CrewWire(crew.phones, crew.lead, job.phase, crew.working, job.checks.count { it.result != null }, onPhone, Modifier.arrive(1, crew.fresh))
        if (job.replay == null) LeadMoved(job.log, crew.phones, crew.lead, side)
        NowTile(job, crew, onModel, onGoOn, side.arrive(2, crew.fresh))
        if (job.phase == Phase.BUILD && job.writingFile.isNotEmpty() && !crew.stuck) CodeTile(job.writingFile, writing, side)
        if (job.phase == Phase.FIX && job.lanes.isNotEmpty()) Lanes(job.lanes, side)
        AppErrors(job, side)
    }, end = {
        // While fixing, what failed comes first. At any other time the checks keep their order.
        CheckTiles(job, if (job.phase == Phase.FIX) job.checks.sortedBy { faceOf(it) != Face.PROBLEM } else job.checks, crew.step, !hadChecks || crew.fresh, open, bounds, side)
        if (job.plan.isNotEmpty()) PlanTile(job.plan, side)
    })
}

/** The checks as tiles that turn over when their state changes. The running one and those with a problem take the whole width. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun CheckTiles(job: JobUi, rows: List<CheckRow>, step: Int?, arriving: Boolean, open: (String) -> Unit, bounds: @Composable (String) -> Modifier, modifier: Modifier) = LookaheadScope {
    TwoColumns(rows.map { faceOf(it) == Face.WORK || faceOf(it) == Face.PROBLEM }, modifier) {
        rows.forEach { row ->
            key(row.check.id) {
                val i = job.checks.indexOf(row)
                val move = if (still()) Modifier else Modifier.animateBounds(this@LookaheadScope, boundsTransform = { _, _ -> androidx.compose.animation.core.tween(Motion.open) })
                CheckTile(row, i, job.checks.size, step, { open(row.check.id) }, move.arrive(i, arriving).then(bounds(row.check.id)))
            }
        }
    }
}

/**
 * One scrolling column on a phone held upright, two next to each other when there is room. [last] when no bar stands below it.
 * Turning the phone changes only who scrolls and where the halves are placed. They keep their parent, so nothing typed or
 * opened in them is lost, and tiles that are just moving stay attached.
 */
@Composable
fun TwoPane(modifier: Modifier = Modifier, gap: Dp = Space.m, last: Boolean = false, start: @Composable ColumnScope.() -> Unit, end: @Composable ColumnScope.() -> Unit) = BoxWithConstraints(modifier.fillMaxSize()) {
    val first = rememberScrollState(); val second = rememberScrollState()
    val wide = maxWidth >= 600.dp
    val edge = (if (last) Modifier.clearOfBar() else Modifier).padding(top = Space.xs, bottom = Space.xl)
    val space = Arrangement.spacedBy(gap)
    Layout({
        Column(if (wide) Modifier.verticalScroll(first).then(edge) else Modifier, space, content = start)
        Column(if (wide) Modifier.verticalScroll(second).then(edge) else Modifier, space, content = end)
    }, if (wide) Modifier.fillMaxSize() else Modifier.fillMaxSize().verticalScroll(first).then(edge)) { halves, c ->
        if (wide) {
            val w = c.maxWidth / 2
            val (one, two) = halves.map { it.measure(Constraints.fixed(w, c.maxHeight)) }
            layout(c.maxWidth, c.maxHeight) { one.place(0, 0); two.place(c.maxWidth - w, 0) }
        } else {
            val (one, two) = halves.map { it.measure(Constraints(minWidth = c.maxWidth, maxWidth = c.maxWidth)) }
            val top = if (one.height == 0 || two.height == 0) one.height else one.height + gap.roundToPx()
            layout(c.maxWidth, maxOf(top + two.height, c.minHeight)) { one.place(0, 0); two.place(0, top) }
        }
    }
}

/** Places tiles by [pack]. All of them stay children of one layout, so a tile that moves to another row is still the same tile. */
@Composable
fun TwoColumns(wide: List<Boolean>, modifier: Modifier = Modifier, gap: Dp = Space.m, content: @Composable () -> Unit) = Layout(content, modifier.fillMaxWidth()) { tiles, c ->
    val g = gap.roundToPx()
    val half = (c.maxWidth - g) / 2
    var y = 0
    val placed = pack(wide).map { row ->
        val w = if (wide[row.first()]) c.maxWidth else half
        val h = row.maxOf { tiles[it].maxIntrinsicHeight(w) }
        row.map { tiles[it].measure(Constraints(minWidth = w, maxWidth = w, minHeight = h)) }.let { p -> (p to y).also { y += p.maxOf { it.height } + g } }
    }
    layout(c.maxWidth, (y - g).coerceAtLeast(0)) { placed.forEach { (row, top) -> row.forEachIndexed { i, p -> p.place(i * (half + g), top) } } }
}

/** The request in the user's own words. Long ones open on a tap. */
@Composable
fun Request(text: String, modifier: Modifier = Modifier, lines: Int = 3) {
    var all by rememberSaveable(text) { mutableStateOf(false) }
    var cut by remember(text) { mutableStateOf(false) }
    val toggle = stringResource(if (all) R.string.show_less else R.string.show_all)
    Column(modifier.fillMaxWidth().then(if (cut || all) Modifier.heightIn(min = Space.touch).tap(toggle) { all = !all } else Modifier)) {
        androidx.compose.material3.Text(stringResource(R.string.quoted, text), style = Type.body.fit(text), maxLines = if (all) Int.MAX_VALUE else lines, overflow = TextOverflow.Ellipsis, onTextLayout = { if (!all) cut = it.hasVisualOverflow })
        if (cut || all) Say(toggle, Type.strong)
    }
}

@Composable
fun Elapsed(since: Long) {
    if (since <= 0) return
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(since) { while (true) { delay(1_000); now = System.currentTimeMillis() } }
    val text = DateUtils.formatElapsedTime(((now - since) / 1000).coerceAtLeast(0))
    val label = stringResource(R.string.elapsed, text)
    Say(text, Type.label.copy(color = Ink.ink), Modifier.clearAndSetSemantics { contentDescription = label })
}

@Composable
fun Overflow(onLog: () -> Unit, onModel: (() -> Unit)? = null) = Box {
    var open by remember { mutableStateOf(false) }
    IcoButton(R.drawable.ic_more, stringResource(R.string.more), { open = true })
    DropdownMenu(open, { open = false }, containerColor = Ink.tile, shape = Shapes.card, border = androidx.compose.foundation.BorderStroke(Edge.line, Ink.ink)) {
        DropdownMenuItem({ Say(stringResource(R.string.build_log), Type.strong) }, { open = false; onLog() }, leadingIcon = { Ico(R.drawable.ic_log) })
        if (onModel != null) DropdownMenuItem({ Say(stringResource(R.string.model_title), Type.strong) }, { open = false; onModel() }, leadingIcon = { Ico(R.drawable.ic_edit) })
    }
}

@Composable
fun HeaderTile(job: JobUi, modifier: Modifier, phase: Phase = job.phase) = Tile(modifier.fillMaxWidth()) {
    val done = proved(job.checks)
    Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
        val face = when { phase == Phase.DONE -> Face.FIXED; phase == Phase.STOPPED -> Face.PROBLEM; else -> Face.WORK }
        Badge(stringResource(phaseWord(phase)), face, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Say(if (job.round > 0) stringResource(R.string.round, job.round) else job.version?.let { stringResource(R.string.version, short(it)) }.orEmpty(), Type.label, Modifier.weight(1f), align = TextAlign.End)
    }
    Head(job.title.ifEmpty { stringResource(R.string.untitled) }, maxLines = 3)
    if (job.checks.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(Space.m), verticalAlignment = Alignment.CenterVertically) {
        val words = provedWords(done, job.checks.size)
        Pips(job.checks.map(::faceOf), words, Modifier.weight(1f))
        Row(Modifier.clearAndSetSemantics {}) {
            val style = Type.label.copy(color = Ink.ink)
            Say(caps(stringResource(R.string.proved)) + " ", style)
            val spec = timed<androidx.compose.ui.unit.IntOffset>(Motion.flip)
            AnimatedContent(done, transitionSpec = { slideInVertically(spec) { it } togetherWith slideOutVertically(spec) { -it } }, label = "count") { Say("$it", style) }
            Say("/${job.checks.size}", style)
        }
    }
}

/** One plain sentence about what is happening, for as long as there is nothing else to look at; or what is in the way. */
@Composable
private fun NowTile(job: JobUi, crew: Crew, onModel: () -> Unit, onGoOn: () -> Unit, modifier: Modifier) {
    if (job.replay != null) return
    val tester = checksWriter(crew)
    val brain = crew.brain
    if (crew.stuck || job.why != null) return Tile(modifier.fillMaxWidth()) {
        Badge(stringResource(R.string.problem), Face.PROBLEM)
        Say(if (crew.stuck && brain is BrainUi.Failed) stringResource(R.string.model_failed, said(brain.why)) else job.why?.let { said(it) } ?: stringResource(R.string.model_gone), Type.strong)
        if (crew.stuck) DeskButton(stringResource(R.string.model_title), onModel, look = Look.MAIN)
        // A job that waits for this phone (it left the crew, or its storage was full) goes on here when asked.
        else if (job.why != null && crew.leads) DeskButton(stringResource(R.string.go_on_here), onGoOn, look = Look.MAIN)
    }
    val words = when {
        brain is BrainUi.Loading && job.phase != Phase.PROVE -> stringResource(R.string.model_loading, brain.name)
        job.phase == Phase.CHECKS -> tester?.let { stringResource(R.string.checks_by_other, it) } ?: stringResource(R.string.checks_by_self)
        job.phase == Phase.PLAN -> stringResource(R.string.plan_live)
        job.phase == Phase.BUILD && job.writingFile.isEmpty() -> stringResource(R.string.code_soon)
        else -> return
    }
    Tile(modifier.fillMaxWidth(), Face.WORK) { Say(words, Type.strong) }
}

/**
 * The other phone that writes the checks, or null when this phone does: the one working now ([workers]: the engine's word, or the
 * Prover when there is none), not the Prover role alone, because the Lead writes them itself when the Prover's model fails.
 */
fun checksWriter(crew: Crew): String? = crew.phones.firstOrNull { it.node in crew.working && !it.isSelf }?.name

/** The newest move of the Lead role and the words for it, when it moved because a phone was tired and [lead] still leads. The endings are CrewEngine's reasons; other moves and older logs say nothing. */
fun tiredMove(log: List<LogEntry>, lead: NodeId?): Pair<JobEvent.LeadChanged, Int>? {
    val move = (log.lastOrNull { it.event is JobEvent.LeadChanged }?.event as? JobEvent.LeadChanged)?.takeIf { it.to == lead } ?: return null
    return when {
        move.why.endsWith("is hot") -> move to R.string.lead_hot
        move.why.endsWith("is low on battery") -> move to R.string.lead_low
        else -> null
    }
}

/** One plain line when the Lead role last moved because a phone was hot or low on battery. */
@Composable
private fun LeadMoved(log: List<LogEntry>, phones: List<PhoneUi>, lead: NodeId?, modifier: Modifier) {
    val (move, words) = tiredMove(log, lead) ?: return
    val unknown = stringResource(R.string.a_phone)
    fun name(node: NodeId) = phones.firstOrNull { it.node == node }?.name ?: unknown
    Say(stringResource(words, name(move.from), name(move.to)), Type.small, modifier.fillMaxWidth())
}

@Composable
private fun CodeTile(file: String, writing: () -> String, modifier: Modifier) = Tile(modifier.fillMaxWidth(), Face.WORK) {
    Say(stringResource(R.string.code_live, file), Type.label)
    androidx.compose.material3.Text(lastLines(writing(), 6), Modifier.fillMaxWidth().clipToBounds().clearAndSetSemantics {}, style = Type.code, softWrap = false, minLines = 6, maxLines = 6)
}

/** The end of a text without copying the rest of it. */
fun lastLines(text: String, n: Int): String {
    var at = text.length
    repeat(n) { at = text.lastIndexOf('\n', at - 1); if (at <= 0) return text }
    return text.substring(at + 1)
}

@Composable
private fun PlanTile(plan: List<String>, modifier: Modifier) {
    var open by rememberSaveable { mutableStateOf(false) }
    Tile(modifier.fillMaxWidth(), onClick = { open = !open }, clickLabel = stringResource(if (open) R.string.show_less else R.string.show_all)) {
        Row(Modifier.heightIn(min = Space.touch - Space.m * 2), verticalAlignment = Alignment.CenterVertically) {
            Say(stringResource(R.string.part_plan), Type.strong, Modifier.weight(1f))
            Say(pluralStringResource(R.plurals.plan_steps, plan.size, plan.size), Type.label)
        }
        if (open) plan.forEachIndexed { i, step -> Say("${i + 1}. $step") }
    }
}

@Composable
private fun CheckTile(row: CheckRow, index: Int, of: Int, step: Int?, onOpen: () -> Unit, modifier: Modifier) = FlipTile(faceOf(row), modifier.heightIn(min = 92.dp), onOpen, stringResource(R.string.open_check)) { face ->
    when (face) {
        Face.WORK, Face.PROBLEM -> {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Say(stringResource(R.string.check_n_of, index + 1, of), Type.label, Modifier.weight(1f))
                CheckBadge(row, face, step)
            }
            Say(checkTitle(row.check.title), Type.strong)
            if (face == Face.WORK) step?.let { row.check.steps.getOrNull(it) }?.let { Say(stepWords(it), Type.small) }
            else ExpectedGot(row.result?.expected, row.result?.got)
        }
        else -> {
            Say(checkTitle(row.check.title), Type.strong)
            CheckBadge(row, face, step)
        }
    }
}

@Composable
fun CheckBadge(row: CheckRow, face: Face, step: Int?) = Badge(
    when (face) {
        Face.WORK -> if (step != null) stringResource(R.string.testing_step, step + 1, row.check.steps.size) else stringResource(R.string.check_running)
        Face.FIXED -> stringResource(R.string.proved)
        Face.PROBLEM -> stringResource(R.string.problem)
        else -> stringResource(R.string.check_waiting)
    }, face,
)

/** What was right and what the phone measured, next to each other and large. Longer answers stand one above the other. */
@Composable
fun ExpectedGot(expected: String?, got: String?) {
    if (expected == null || got == null) return
    val long = maxOf(expected.length, got.length) > 9
    val style = if (long) Type.title else Type.number
    @Composable fun one(label: Int, value: String, face: Face, m: Modifier) = Card(face, m.semantics(mergeDescendants = true) {}) { Say(caps(stringResource(label)), Type.label); Say(value, style, maxLines = 4) }
    if (long || LocalDensity.current.fontScale > 1.3f) Column(verticalArrangement = Arrangement.spacedBy(Space.s)) { one(R.string.expected, expected, Face.FIXED, Modifier.fillMaxWidth()); one(R.string.got, got, Face.PROBLEM, Modifier.fillMaxWidth()) }
    else Row(horizontalArrangement = Arrangement.spacedBy(Space.m)) { one(R.string.expected, expected, Face.FIXED, Modifier.weight(1f)); one(R.string.got, got, Face.PROBLEM, Modifier.weight(1f)) }
}

/** The tries of a fix round, next to each other while each keeps enough width for its words. */
@Composable
private fun Lanes(lanes: List<LaneUi>, modifier: Modifier) = BoxWithConstraints(modifier.fillMaxWidth()) {
    val room = maxWidth / lanes.size
    val over = lanes.any { it.kept } // one fix was kept, so the others have stopped
    if (lanes.size > 1 && room >= 156.dp * LocalDensity.current.fontScale)
        Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Max), Arrangement.spacedBy(Space.m)) { lanes.forEach { key(it.lane.lane) { LaneTile(it, over, Modifier.weight(1f).fillMaxSize()) } } }
    else Column(verticalArrangement = Arrangement.spacedBy(Space.m)) { lanes.forEach { key(it.lane.lane) { LaneTile(it, over, Modifier.fillMaxWidth()) } } }
}

@Composable
private fun LaneTile(l: LaneUi, over: Boolean, modifier: Modifier) {
    // The score already counts while the fix is still being tested, so only the word tells whether it is final.
    val busy = !over && (l.passed == null || l.state == stringResource(R.string.lane_testing))
    val face = if (l.kept) Face.FIXED else if (busy) Face.WORK else Face.WAIT
    Tile(modifier.semantics(mergeDescendants = true) {}, face) {
        if (l.kept) Badge(stringResource(R.string.lane_kept), Face.FIXED) else Say(l.state.ifEmpty { stringResource(R.string.doing_fix) }, Type.label)
        Say(l.phone, Type.strong, maxLines = 2)
        Say(said(l.lane.strategy), Type.small)
        if (l.passed != null && l.of != null) provedWords(l.passed, l.of).let { words -> Say("${l.passed}/${l.of}", Type.number, Modifier.clearAndSetSemantics { contentDescription = words }) }
    }
}

/** An app can pass every check and still not be proved, because it reported an error while it ran. */
@Composable
fun AppErrors(job: JobUi, modifier: Modifier = Modifier) {
    if (job.phase == Phase.DONE) return
    val error = job.proofs.lastOrNull()?.takeIf { p -> !p.pass && p.results.all { it.pass } }?.consoleErrors?.firstOrNull() ?: return
    Tile(modifier.fillMaxWidth()) {
        Badge(stringResource(R.string.problem), Face.PROBLEM)
        Say(stringResource(R.string.app_error), Type.strong)
        Say(error, Type.code.copy(color = Ink.ink), maxLines = 4)
    }
}
