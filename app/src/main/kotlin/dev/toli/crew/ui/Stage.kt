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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.toli.crew.R

/** This phone only shows the app: all of it, and one strip that says whose work it is. */
@Composable
fun StageScreen(job: JobUi, crew: Crew, stage: @Composable (Modifier) -> Unit, onLeave: () -> Unit) = Column(Modifier.fillMaxSize()) {
    Box(Modifier.weight(1f).fillMaxWidth()) {
        stage(Modifier.fillMaxSize())
        if (job.version == null) Column(Modifier.fillMaxSize().desk().padding(Space.xl), Arrangement.spacedBy(Space.m, Alignment.CenterVertically)) {
            Head(stringResource(R.string.stage_empty), style = Type.hero)
            Say(stringResource(R.string.stage_empty_about))
        }
    }
    val who = crew.phones.filter { it.node in crew.working }.let { w -> w.firstOrNull { !it.isSelf } ?: w.firstOrNull() }
    CompositionLocalProvider(LocalGround provides Ground.INK) {
        Row(Modifier.fillMaxWidth().background(Ink.ink).clearOfBar().heightIn(min = Space.touch).padding(start = Space.l), Arrangement.spacedBy(Space.m), Alignment.CenterVertically) {
            job.version?.let { Say(short(it), Type.label) }
            val words = when {
                job.why != null && !job.phase.ended -> said(job.why)
                job.phase.ended -> stringResource(if (isProved(job)) R.string.proved else R.string.not_proved)
                who != null -> stringResource(R.string.who_does, if (who.isSelf) stringResource(R.string.this_phone) else who.name, doing(who, job.phase, true, crew.phones.size))
                else -> stringResource(phaseWord(job.phase))
            }
            Box(Modifier.weight(1f).padding(vertical = Space.xs).semantics { liveRegion = LiveRegionMode.Polite }) {
                if (job.phase.ended) Badge(words, if (isProved(job)) Face.FIXED else Face.PROBLEM) else Say(words, Type.small.copy(color = Ink.ink), maxLines = 2)
            }
            Box(Modifier.heightIn(min = Space.touch).tap(null, androidx.compose.ui.semantics.Role.Button, onClick = onLeave).padding(horizontal = Space.l), Alignment.Center) { Say(stringResource(R.string.leave), Type.button) }
        }
    }
}

/** The app under test on top, the check in plain words below. */
@Composable
fun ProverScreen(
    job: JobUi, crew: Crew, stage: @Composable (Modifier) -> Unit, actions: CrewActions, onLog: () -> Unit, onLeave: () -> Unit, onStop: () -> Unit,
    meter: @Composable (Modifier) -> Unit = {},
) = Column(Modifier.fillMaxSize()) {
    TopRow(actions::closeJob, label = stringResource(R.string.back), title = job.title.ifEmpty { stringResource(R.string.untitled) }) { Overflow(onLog) }
    meter(Modifier.padding(horizontal = Space.l))
    BoxWithConstraints(Modifier.weight(1f)) {
        if (maxWidth < 600.dp) Column {
            // The part below has to show a title of two lines with expected and got, also above a bar with three buttons.
            Box(Modifier.weight(0.55f).fillMaxWidth()) { stage(Modifier.fillMaxSize()) }
            Rule()
            UnderTest(job, crew, actions, onLeave, onStop, Modifier.weight(0.45f).fillMaxWidth())
        } else Row {
            Box(Modifier.weight(0.6f).fillMaxHeight()) { stage(Modifier.fillMaxSize()) }
            VerticalDivider(thickness = Edge.line, color = Ink.ink)
            UnderTest(job, crew, actions, onLeave, onStop, Modifier.weight(0.4f).fillMaxHeight())
        }
    }
}

@Composable
private fun UnderTest(job: JobUi, crew: Crew, actions: CrewActions, onLeave: () -> Unit, onStop: () -> Unit, modifier: Modifier) = Column(modifier.panel(left = false)) {
    val at = job.checks.indexOfFirst { it.running }.takeIf { it >= 0 } ?: job.checks.indexOfLast { it.result != null }
    val row = job.checks.getOrNull(at)
    val scroll = rememberScrollState()
    LaunchedEffect(row?.check?.id) { scroll.scrollTo(0) }
    Column(Modifier.weight(1f).verticalScroll(scroll).padding(Space.l), Arrangement.spacedBy(Space.m)) {
        job.why?.let { why ->
            Badge(stringResource(R.string.problem), Face.PROBLEM)
            Say(said(why), Type.strong)
            if (crew.leads && !crew.stuck) DeskButton(stringResource(R.string.go_on_here), actions::retryJob, look = Look.MAIN)
        }
        if (row == null) { Say(stringResource(R.string.proof_soon), Type.strong); return@Column }
        Row(horizontalArrangement = Arrangement.spacedBy(Space.m), verticalAlignment = Alignment.CenterVertically) {
            Pips(job.checks.map(::faceOf), provedWords(proved(job.checks), job.checks.size), Modifier.weight(1f))
            CheckBadge(row, faceOf(row), crew.step)
        }
        Head(checkTitle(row.check.title), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (faceOf(row) == Face.PROBLEM) ExpectedGot(row.result?.expected, row.result?.got)
        Steps(row, crew.step)
    }
    Box(Modifier.clearOfBar().padding(start = Space.l, end = Space.l - Edge.hard, bottom = Space.s)) {
        if (crew.leads) HoldButton(stringResource(R.string.stop_hold), stringResource(R.string.stop_hint), actions::stopJob, onStop, Modifier.fillMaxWidth())
        else DeskButton(stringResource(R.string.leave_crew), onLeave, Modifier.fillMaxWidth())
    }
}
