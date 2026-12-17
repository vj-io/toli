package dev.toli.crew.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.toli.core.Hash
import dev.toli.core.job.Proof
import dev.toli.crew.R

/** The end of a job: what was asked, what was proven and by which phones. Says so just as plainly when nothing was proven. */
@Composable
fun CardScreen(job: JobUi, shot: suspend (Hash) -> ImageBitmap?, actions: CrewActions, onChange: () -> Unit, onLog: () -> Unit, onDispute: (CheckRow) -> Unit) = Column(Modifier.fillMaxSize()) {
    TopBar(actions::closeJob) { Overflow(onLog) }
    val good = proven(job)
    val proofs = finalProofs(job)
    val passed = job.checks.count { it.result?.pass == true }
    TwoPane(
        Modifier.weight(1f),
        start = {
            item("card") {
                Column(Modifier.padding(horizontal = Space.m).border(2.dp, Ink.text, Shapes.panel).background(Ink.panel, Shapes.panel)) {
                    Column(Modifier.padding(Space.m), Arrangement.spacedBy(Space.s)) {
                        Head(job.title.ifEmpty { stringResource(R.string.untitled) }, style = Type.display)
                        if (job.request != job.title) Text(stringResource(R.string.quoted, job.request), style = Type.bodyText, color = Ink.muted, maxLines = 5, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Verdict(job, good, passed, proofs)
                    }
                    if (proofs.isNotEmpty()) Witnesses(proofs, shot)
                    TitleBlock(job)
                }
            }
        },
        end = {
            item("buttons") { Buttons(job, good, actions, onChange) }
            if (!good) item("failed") {
                Column(Modifier.padding(horizontal = Space.m), Arrangement.spacedBy(Space.m)) {
                    job.checks.filter { it.result?.pass == false }.forEach { CheckLine(it, onDispute) }
                    AppErrors(job)
                }
            }
            val bugs = bugsFixed(job)
            if (bugs.isNotEmpty()) item("bugs") {
                Column(Modifier.padding(horizontal = Space.m).padding(top = Space.m), Arrangement.spacedBy(12.dp)) {
                    Head(pluralStringResource(R.plurals.bugs, bugs.size, bugs.size))
                    bugs.forEach { b ->
                        Marked(Mark.DONE) {
                            Text(b.title, style = Type.bodyText)
                            if (b.expected != null && b.got != null) Text(stringResource(R.string.expected_got, b.expected, b.got), style = Type.data)
                        }
                    }
                }
            }
            if (good) item("checks") {
                Column(Modifier.padding(horizontal = Space.m).padding(top = Space.l), Arrangement.spacedBy(12.dp)) {
                    Head(stringResource(R.string.card_checks))
                    job.checks.forEach { CheckLine(it, null) }
                }
            }
        },
    )
}

@Composable
private fun Verdict(job: JobUi, good: Boolean, passed: Int, proofs: List<Proof>) = Marked(if (good) Mark.PASS else Mark.FAIL, Modifier.padding(top = Space.s)) {
    Head(if (good) passedWords(passed, job.checks.size) else stringResource(R.string.not_proven), color = if (good) Ink.pass else Ink.fail)
    if (good) Text(stringResource(R.string.proven_on, proofs.filter { it.pass }.joinToString { it.device }), style = Type.bodyText)
    else {
        if (job.checks.any { it.result != null }) Text(passedWords(passed, job.checks.size), style = Type.bodyText) else Text(stringResource(R.string.no_check_ran), style = Type.bodyText)
        job.why?.let { Text(it, style = Type.bodyText) }
    }
}

/** The crew line again, drawn large: each phone holds what its own screen showed. */
@Composable
private fun Witnesses(proofs: List<Proof>, shot: suspend (Hash) -> ImageBitmap?) = BoxWithConstraints(Modifier.fillMaxWidth().paper()) {
    val one = proofs.size == 1
    val cell = if (one) maxWidth else maxOf(maxWidth / proofs.size, 136.dp)
    Row(Modifier.drawBehind { val y = 112.dp.toPx(); drawLine(Ink.muted, Offset(0f, y), Offset(size.width, y), 1.75.dp.toPx()) }.horizontalScroll(rememberScrollState())) {
        proofs.forEach { p ->
            if (one) Row(Modifier.width(cell).padding(Space.m), Arrangement.spacedBy(Space.m)) { ProofPhone(p, shot); Facts(p, Modifier.background(Ink.panel).padding(Space.xs)) }
            else Column(Modifier.width(cell).padding(Space.m), Arrangement.spacedBy(Space.s)) { ProofPhone(p, shot); Facts(p, Modifier) }
        }
    }
}

@Composable
private fun ProofPhone(p: Proof, shot: suspend (Hash) -> ImageBitmap?) {
    val hash = p.shot ?: p.results.lastOrNull { it.shot != null }?.shot
    val image by produceState<ImageBitmap?>(null, hash) { value = hash?.let { shot(it) } }
    val shape = RoundedCornerShape(10.dp)
    val ratio = if (p.metrics.widthPx > 0 && p.metrics.heightPx > 0) p.metrics.widthPx.toFloat() / p.metrics.heightPx else 0.45f
    Box(Modifier.height(192.dp).aspectRatio(ratio.coerceIn(0.4f, 0.75f), matchHeightConstraintsFirst = true).clip(shape).background(Ink.ground).border(2.dp, Ink.text, shape), Alignment.Center) {
        val label = stringResource(R.string.screenshot_of, p.device)
        image?.let { Image(it, label, Modifier.fillMaxSize().padding(2.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter) }
            ?: MarkIcon(if (p.pass) Mark.PASS else Mark.FAIL)
    }
}

@Composable
private fun Facts(p: Proof, modifier: Modifier) = Column(modifier) {
    Text(p.device, style = Type.strong)
    measured(p.metrics).forEach { Text(it, style = Type.small, color = Ink.text) }
}

/** The corner of a working drawing: which version, how long it took, when. */
@Composable
private fun TitleBlock(job: JobUi) {
    val cells = listOfNotNull(job.version?.let { stringResource(R.string.version, short(it)) }, job.endedAt?.takeIf { job.startedAt > 0 }?.let { stringResource(R.string.took, lasted(it - job.startedAt)) }, job.endedAt?.let { day(it) })
    if (cells.isEmpty()) return
    HorizontalDivider(color = Ink.muted)
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        cells.forEachIndexed { i, text ->
            if (i > 0) VerticalDivider(Modifier.fillMaxHeight(), color = Ink.muted)
            Text(text, Modifier.weight(1f).padding(Space.s), style = Type.small, color = Ink.text)
        }
    }
}

@Composable
private fun Buttons(job: JobUi, good: Boolean, actions: CrewActions, onChange: () -> Unit) = Column(Modifier.padding(Space.m), Arrangement.spacedBy(Space.s)) {
    val wide = Modifier.fillMaxWidth()
    if (good) {
        WorkButton(stringResource(R.string.open_app), { actions.runApp(job.id) }, wide, R.drawable.ic_play)
        LineButton(stringResource(R.string.add_to_home), { actions.pinApp(job.id) }, wide, R.drawable.ic_pin)
    } else {
        WorkButton(stringResource(R.string.try_again), actions::retryJob, wide, R.drawable.ic_again)
        if (job.version != null) LineButton(stringResource(R.string.open_unproven), { actions.runApp(job.id) }, wide, R.drawable.ic_play)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        LineButton(stringResource(R.string.change_app), onChange, Modifier.weight(1f), R.drawable.ic_edit)
        if (good) LineButton(stringResource(R.string.share), { actions.shareApp(job.id) }, Modifier.weight(1f), R.drawable.ic_share)
    }
}
