package dev.toli.crew.ui

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.toli.core.NodeId
import dev.toli.crew.R
import kotlinx.coroutines.delay

private enum class Part { CHECKS, PLAN, CODE, PROOF, FIX }

private fun running(phase: Phase): Part? = when (phase) {
    Phase.CHECKS -> Part.CHECKS
    Phase.PLAN -> Part.PLAN
    Phase.BUILD -> Part.CODE
    Phase.PROVE -> Part.PROOF
    Phase.FIX -> Part.FIX
    Phase.DONE, Phase.STOPPED -> null
}

/** [job] comes without the code being written; that arrives through [writing], so a new token redraws only the code. */
@Composable
fun JobScreen(
    job: JobUi, writing: () -> String, phones: List<PhoneUi>, lead: NodeId?, leads: Boolean, brain: BrainUi, working: List<NodeId>,
    actions: CrewActions, onPhones: () -> Unit, onModel: () -> Unit, onLog: () -> Unit, onLeave: () -> Unit, onDispute: (CheckRow) -> Unit,
) = Column(Modifier.fillMaxSize()) {
    TopBar(actions::closeJob) {
        Elapsed(job.startedAt)
        if (leads) LineButton(stringResource(R.string.stop), actions::stopJob, Modifier.padding(start = Space.m), R.drawable.ic_stop)
        else LineButton(stringResource(R.string.leave), onLeave, Modifier.padding(start = Space.m))
        Overflow(onLog)
    }
    var opened by rememberSaveable { mutableStateOf<Part?>(null) }
    val now = running(job.phase)
    TwoPane(
        Modifier.weight(1f),
        start = {
            item("request") { Request(job.request, Modifier.padding(horizontal = Space.m).padding(bottom = Space.m)) }
            stickyHeader("crew") {
                Box(Modifier.background(Ink.ground)) { CrewLine(phones, lead, job.phase, working, job.checks.count { it.result != null }, onPhones) }
            }
            if (leads && (brain is BrainUi.Failed || brain == BrainUi.None)) item("brain") {
                Column(Modifier.padding(Space.m), Arrangement.spacedBy(Space.s)) {
                    Text(if (brain is BrainUi.Failed) stringResource(R.string.model_failed, brain.why) else stringResource(R.string.model_gone), style = Type.strong)
                    LineButton(stringResource(R.string.model_title), onModel)
                }
            }
        },
        end = {
            Part.entries.forEach { part ->
                if (part == Part.FIX && job.round == 0 && now != Part.FIX) return@forEach
                item(part.name) {
                    StagePart(part, job, now, opened == part, { opened = if (opened == part) null else part }, writing, phones, (brain as? BrainUi.Loading)?.name, onDispute)
                }
            }
        },
    )
}

/** The request in the user's own words. Long ones open on a tap. */
@Composable
fun Request(text: String, modifier: Modifier = Modifier) {
    var all by rememberSaveable(text) { mutableStateOf(false) }
    var cut by remember(text) { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().then(if (cut || all) Modifier.clickable(onClickLabel = stringResource(if (all) R.string.show_less else R.string.show_all)) { all = !all } else Modifier)) {
        Text(text, style = if (text.length <= 80) Type.title.fit(text) else Type.bodyText, maxLines = if (all) Int.MAX_VALUE else 4,
            overflow = TextOverflow.Ellipsis, onTextLayout = { if (!all) cut = it.hasVisualOverflow })
        if (cut || all) Text(stringResource(if (all) R.string.show_less else R.string.show_all), Modifier.padding(top = Space.xs), style = Type.strong, color = Ink.work)
    }
}

@Composable
fun Elapsed(since: Long) {
    if (since <= 0) return
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(since) { while (true) { delay(1_000); now = System.currentTimeMillis() } }
    val text = DateUtils.formatElapsedTime(((now - since) / 1000).coerceAtLeast(0))
    val label = stringResource(R.string.elapsed, text)
    Text(text, Modifier.clearAndSetSemantics { contentDescription = label }, style = Type.data)
}

@Composable
fun Overflow(onLog: () -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    IcoButton(R.drawable.ic_more, stringResource(R.string.more), { open = true })
    DropdownMenu(open, { open = false }, containerColor = Ink.panelHigh, shape = Shapes.panel) {
        DropdownMenuItem({ Text(stringResource(R.string.build_log), style = Type.bodyText) }, { open = false; onLog() }, leadingIcon = { Ico(R.drawable.ic_log, tint = Ink.text) })
    }
}

@Composable
private fun StagePart(part: Part, job: JobUi, now: Part?, opened: Boolean, onToggle: () -> Unit, writing: () -> String, phones: List<PhoneUi>, loading: String?, onDispute: (CheckRow) -> Unit) {
    val live = part == now
    val done = when (part) { // a stage that has produced something
        Part.CHECKS -> job.checks.isNotEmpty()
        Part.PLAN -> job.plan.isNotEmpty()
        Part.CODE -> job.version != null
        Part.PROOF -> job.proofs.isNotEmpty()
        Part.FIX -> job.lanes.any { it.kept }
    } && !live
    val alone = phones.size <= 1
    fun doer(role: dev.toli.core.crew.Role) = phones.firstOrNull { role in it.roles && !it.isSelf }?.name
    val passed = job.checks.count { it.result?.pass == true }
    val title = stringResource(when (part) {
        Part.CHECKS -> R.string.part_checks; Part.PLAN -> R.string.part_plan; Part.CODE -> R.string.part_code; Part.PROOF -> R.string.part_proof; Part.FIX -> R.string.part_fix
    })
    val summary = when {
        live && loading != null && part != Part.PROOF -> stringResource(R.string.model_loading, loading)
        part == Part.CHECKS && live -> doer(dev.toli.core.crew.Role.PROVER)?.let { stringResource(R.string.checks_by_other, it) } ?: stringResource(R.string.checks_by_self)
        part == Part.CHECKS && done -> pluralStringResource(R.plurals.checks_written, job.checks.size, job.checks.size)
        part == Part.PLAN && live -> stringResource(R.string.plan_live)
        part == Part.PLAN && done -> pluralStringResource(R.plurals.plan_steps, job.plan.size, job.plan.size)
        part == Part.CODE && live -> stringResource(if (job.writingFile.isEmpty()) R.string.code_soon else R.string.code_live, job.writingFile)
        part == Part.CODE && done -> stringResource(R.string.version, short(job.version!!))
        part == Part.PROOF && live -> doer(dev.toli.core.crew.Role.PROVER)?.takeIf { !alone }?.let { stringResource(R.string.proof_by_other, it) } ?: stringResource(R.string.proof_by_self)
        part == Part.PROOF && done -> passedWords(passed, job.checks.size)
        part == Part.FIX && live -> stringResource(R.string.fix_round, job.round.coerceAtLeast(1))
        else -> ""
    }
    val mark = when {
        live -> Mark.WORKING
        !done -> Mark.WAITING
        part != Part.PROOF -> Mark.DONE
        passed == job.checks.size -> Mark.PASS
        else -> Mark.FAIL
    }
    val stateWord = stringResource(when (mark) { Mark.WORKING -> R.string.state_working; Mark.WAITING -> R.string.state_waiting; else -> R.string.state_done })
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(color = Ink.lineFaint)
        Row(
            Modifier.fillMaxWidth().then(if (done) Modifier.clickable(onClickLabel = stringResource(if (opened) R.string.show_less else R.string.show_all), onClick = onToggle) else Modifier)
                .heightIn(min = Space.touch).padding(horizontal = Space.m, vertical = 12.dp).semantics(mergeDescendants = true) { stateDescription = stateWord; if (live) liveRegion = LiveRegionMode.Polite },
            Arrangement.spacedBy(12.dp),
        ) {
            MarkIcon(mark, Modifier.padding(top = 2.dp))
            Column(Modifier.weight(1f)) {
                Text(title, Modifier.semantics { heading() }, style = Type.strong, color = if (mark == Mark.WAITING) Ink.muted else Ink.text)
                if (summary.isNotEmpty()) Text(summary, style = Type.small, color = if (live) Ink.work else Ink.muted)
            }
        }
        if (live || opened) Column(Modifier.padding(start = Space.m, end = Space.m, bottom = Space.m)) {
            when (part) {
                Part.CHECKS -> job.checks.forEach { key(it.check.id) { CheckTitle(it) } }
                Part.PLAN -> job.plan.forEachIndexed { i, step -> Text("${i + 1}. $step", Modifier.padding(start = 32.dp, bottom = Space.xs), style = Type.bodyText) }
                Part.CODE -> if (live) CodeTail(job.writingFile, writing)
                Part.PROOF -> Checks(job.checks, onDispute)
                Part.FIX -> Fix(job, onDispute)
            }
        }
    }
}

@Composable
private fun CheckTitle(row: CheckRow) = Column(Modifier.padding(start = 32.dp, bottom = Space.s)) {
    Text(row.check.title, style = Type.bodyText)
    if (row.check.source == "regression") Text(stringResource(R.string.check_kept), style = Type.small)
    else if (row.check.why.isNotEmpty()) Text(stringResource(R.string.check_why, row.check.why), style = Type.small)
}

/** The last lines of the file being written, in a box of fixed height so that nothing around it moves. */
@Composable
private fun CodeTail(file: String, writing: () -> String) {
    val label = stringResource(R.string.code_live, file)
    val lines = with(LocalDensity.current) { Type.data.lineHeight.toDp() } * 12
    Box(Modifier.fillMaxWidth().background(Ink.panel, Shapes.panel).padding(12.dp).height(lines).clipToBounds().clearAndSetSemantics { contentDescription = label }, Alignment.BottomStart) {
        Text(lastLines(writing(), 12), style = Type.data, softWrap = false)
    }
}

fun lastLines(text: String, n: Int): String {
    var at = text.length
    repeat(n) { at = text.lastIndexOf('\n', at - 1); if (at <= 0) return text }
    return text.substring(at + 1)
}

@Composable
fun Checks(rows: List<CheckRow>, onDispute: (CheckRow) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    rows.forEach { key(it.check.id) { CheckLine(it, onDispute) } }
}

@Composable
fun CheckLine(row: CheckRow, onDispute: ((CheckRow) -> Unit)?) {
    val r = row.result
    val (mark, word) = when {
        r?.pass == true -> Mark.PASS to R.string.check_passed
        r != null -> Mark.FAIL to R.string.check_failed
        row.running -> Mark.WORKING to R.string.check_running
        else -> Mark.WAITING to R.string.check_waiting
    }
    Marked(mark, Modifier.fillMaxWidth().semantics(mergeDescendants = onDispute == null || r?.pass != false) {}) {
        Text(row.check.title, style = if (row.running) Type.strong else Type.bodyText, color = if (mark == Mark.WAITING) Ink.muted else Ink.text)
        Text(stringResource(word) + (row.by?.takeIf { r != null }?.let { ". " + stringResource(R.string.tested_on, it) } ?: ""), style = Type.small,
            color = when (mark) { Mark.PASS -> Ink.pass; Mark.FAIL -> Ink.fail; Mark.WORKING -> Ink.work; else -> Ink.muted })
        if (r?.pass == false) Failure(row, onDispute)
    }
}

/** What was expected and what the phone measured, large enough to read from across a table. */
@Composable
fun ColumnScope.Failure(row: CheckRow, onDispute: ((CheckRow) -> Unit)?) {
    val r = row.result ?: return
    if (r.expected != null && r.got != null)
        Text(stringResource(R.string.expected_got, r.expected!!, r.got!!), Modifier.padding(top = Space.xs), style = Type.dataBig)
    r.failedStep?.let { row.check.steps.getOrNull(it) }?.let { Text(stringResource(R.string.failed_at, stepWords(it)), Modifier.padding(top = Space.xs), style = Type.small) }
    if (onDispute != null) QuietButton(stringResource(R.string.check_wrong), { onDispute(row) })
}

@Composable
private fun Fix(job: JobUi, onDispute: (CheckRow) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(Space.m)) {
    job.checks.filter { it.result?.pass == false }.forEach { key(it.check.id) { CheckLine(it, onDispute) } }
    AppErrors(job)
    BoxWithConstraints {
        val room = maxWidth / job.lanes.size.coerceAtLeast(1)
        // Side by side only when a lane keeps enough width for its words at the chosen text size.
        if (job.lanes.size > 1 && room >= 156.dp * LocalDensity.current.fontScale)
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) { job.lanes.forEach { key(it.lane.lane) { LaneBox(it, Modifier.weight(1f)) } } }
        else Column(verticalArrangement = Arrangement.spacedBy(Space.s)) { job.lanes.forEach { key(it.lane.lane) { LaneBox(it, Modifier.fillMaxWidth()) } } }
    }
}

/** An app can pass every check and still not be proven, because it reported an error while it ran. */
@Composable
fun AppErrors(job: JobUi) {
    val error = job.proofs.lastOrNull()?.takeIf { p -> !p.pass && p.results.all { it.pass } }?.consoleErrors?.firstOrNull() ?: return
    Marked(Mark.FAIL) {
        Text(stringResource(R.string.app_error), style = Type.bodyText)
        Text(error, style = Type.data, maxLines = 4, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun LaneBox(l: LaneUi, modifier: Modifier) {
    val done = l.passed != null
    Column(modifier.border(if (l.kept) 2.dp else 1.dp, if (l.kept) Ink.text else if (done) Ink.line else Ink.work, Shapes.panel).padding(12.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(Space.xs)) {
        Text(l.phone, style = Type.strong, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(l.lane.strategy, style = Type.small, color = Ink.text)
        if (l.passed != null && l.of != null) Text(stringResource(R.string.score, l.passed, l.of), style = Type.dataBig, color = if (l.passed == l.of) Ink.pass else Ink.text)
        if (l.kept) Marked(Mark.DONE, gap = Space.s) { Text(stringResource(R.string.lane_kept), style = Type.strong) }
        else if (l.state.isNotEmpty()) Text(l.state, style = Type.small, color = if (done) Ink.muted else Ink.work)
    }
}
