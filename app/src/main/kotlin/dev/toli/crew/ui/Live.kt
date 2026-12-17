package dev.toli.crew.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.toli.core.NodeId
import dev.toli.core.crew.Role
import dev.toli.crew.R

/** This phone only shows the app: all of it, and one strip that says whose work it is. */
@Composable
fun StageScreen(job: JobUi, phones: List<PhoneUi>, working: List<NodeId>, stage: @Composable (Modifier) -> Unit, onLeave: () -> Unit) = Column(Modifier.fillMaxSize()) {
    val who = phones.firstOrNull { it.node in working && !it.isSelf } ?: phones.firstOrNull { it.node in working }
    Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
        stage(Modifier.fillMaxSize())
        if (job.version == null) Column(Modifier.fillMaxSize().background(Ink.ground).padding(Space.l), Arrangement.Center) {
            Head(stringResource(R.string.stage_empty), style = Type.display)
            Text(stringResource(R.string.stage_empty_about), Modifier.padding(top = Space.m), style = Type.bodyText)
        }
    }
    Row(Modifier.fillMaxWidth().background(Ink.panel).heightIn(min = Space.touch).padding(start = Space.m, end = Space.xs), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        job.version?.let { Text(short(it), style = Type.data, color = Ink.text) }
        when {
            proven(job) -> { MarkIcon(Mark.PASS); StripWords(stringResource(R.string.proven), Ink.pass) }
            job.phase == Phase.STOPPED -> { MarkIcon(Mark.FAIL); StripWords(stringResource(R.string.not_proven), Ink.fail) }
            else -> StripWords(
                who?.let { stringResource(R.string.who_does, if (it.isSelf) stringResource(R.string.this_phone) else it.name, doing(it, job.phase, true, phones.size)) } ?: stringResource(phaseWord(job.phase)),
                Ink.work,
            )
        }
        QuietButton(stringResource(R.string.leave), onLeave)
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.StripWords(text: String, color: androidx.compose.ui.graphics.Color) =
    Text(text, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, style = Type.small, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)

/** The app under test on top, the check in plain words below. [step] is the step being carried out, when the driver reports it. */
@Composable
fun ProverScreen(job: JobUi, leads: Boolean, step: Int?, stage: @Composable (Modifier) -> Unit, actions: CrewActions, onLog: () -> Unit, onLeave: () -> Unit) = Column(Modifier.fillMaxSize()) {
    TopBar(actions::closeJob, job.title) {
        if (leads) LineButton(stringResource(R.string.stop), actions::stopJob, icon = R.drawable.ic_stop) else LineButton(stringResource(R.string.leave), onLeave)
        Overflow(onLog)
    }
    BoxWithConstraints(Modifier.weight(1f)) {
        if (maxWidth < 600.dp) Column {
            Box(Modifier.weight(0.6f).fillMaxWidth()) { stage(Modifier.fillMaxSize()) }
            HorizontalDivider(thickness = 2.dp, color = Ink.work)
            UnderTest(job, step, Modifier.weight(0.4f).fillMaxWidth())
        } else Row {
            Box(Modifier.weight(0.6f).fillMaxHeight()) { stage(Modifier.fillMaxSize()) }
            VerticalDivider(thickness = 2.dp, color = Ink.work)
            UnderTest(job, step, Modifier.weight(0.4f).fillMaxHeight())
        }
    }
}

@Composable
private fun UnderTest(job: JobUi, step: Int?, modifier: Modifier) {
    val at = job.checks.indexOfFirst { it.running }.takeIf { it >= 0 } ?: job.checks.indexOfLast { it.result != null }
    val row = job.checks.getOrNull(at)
    val scroll = rememberScrollState()
    LaunchedEffect(row?.check?.id) { scroll.scrollTo(0) }
    Column(modifier.verticalScroll(scroll).padding(Space.m), Arrangement.spacedBy(Space.s)) {
        if (row == null) { Text(stringResource(R.string.proof_soon), style = Type.bodyText); return@Column }
        Text(stringResource(R.string.check_n_of, at + 1, job.checks.size), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = Type.small)
        Head(row.check.title)
        // A step is ticked only when the state proves it ran: every step of a passed check, those before the failed one, or those before [step].
        val r = row.result
        val done = if (r?.pass == true) row.check.steps.size else r?.failedStep ?: if (r == null) step ?: 0 else 0
        row.check.steps.forEachIndexed { i, s ->
            val mark = when { i < done -> Mark.DONE; r?.failedStep == i -> Mark.FAIL; r == null && step == i -> Mark.WORKING; else -> Mark.WAITING }
            Marked(mark) { Text(stepWords(s), style = Type.bodyText, color = if (mark == Mark.WAITING) Ink.muted else Ink.text) }
        }
        if (r?.pass == true) Marked(Mark.PASS) { Text(stringResource(R.string.check_passed), style = Type.strong, color = Ink.pass) }
        if (r?.pass == false) Marked(Mark.FAIL) { Text(stringResource(R.string.check_failed), style = Type.strong, color = Ink.fail); Failure(row, null) }
        val failed = job.checks.filter { it.result?.pass == false && it !== row }
        if (failed.isNotEmpty()) Text(stringResource(R.string.failed_before), Modifier.padding(top = Space.s), style = Type.small)
        failed.forEach { CheckLine(it, null) }
    }
}
