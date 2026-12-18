package dev.toli.crew.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.toli.core.Hash
import dev.toli.crew.R

/** Draws [content], and the opened check in its place. The tile that was tapped grows into the detail and shrinks back. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun WithDetail(job: JobUi, step: Int?, shot: suspend (Hash) -> ImageBitmap?, actions: CrewActions, content: @Composable (open: (String) -> Unit, bounds: @Composable (String) -> Modifier) -> Unit) {
    val opening = LocalOpening.current
    var id by rememberSaveable { mutableStateOf(opening.check) }
    val close = { id = null }
    val shown = id?.takeIf { want -> job.checks.any { it.check.id == want } }
    BackHandler(shown != null, close)
    val fade = timed<Float>(Motion.open)
    val grow = timed<Rect>(Motion.open)
    val kept = rememberSaveableStateHolder() // the board comes back scrolled to where it was
    SharedTransitionLayout {
        AnimatedContent(shown, transitionSpec = { fadeIn(fade) togetherWith fadeOut(fade) }, label = "check") { open ->
            val bounds: @Composable (String) -> Modifier = { Modifier.sharedBounds(rememberSharedContentState(it), this@AnimatedContent, fadeIn(fade), fadeOut(fade), boundsTransform = { _, _ -> grow }) }
            if (open == null) kept.SaveableStateProvider("board") { content({ id = it }, bounds) }
            else job.checks.indexOfFirst { it.check.id == open }.takeIf { it >= 0 }?.let { CheckDetail(job.checks[it], it, job.checks.size, step, shot, actions.takeIf { job.replay == null && (job.phase != Phase.DONE || job.checks.size > 1) }, close, bounds(open)) }
        }
    }
}

@Composable
private fun CheckDetail(row: CheckRow, index: Int, of: Int, step: Int?, shot: suspend (Hash) -> ImageBitmap?, actions: CrewActions?, onClose: () -> Unit, bounds: Modifier) {
    val face = faceOf(row)
    Column(Modifier.fillMaxSize().clearOfBar().padding(Space.l)) {
        Tile(Modifier.weight(1f, fill = false).then(bounds).fillMaxWidth(), if (face == Face.FIXED) Face.FIXED else Face.WAIT, PaddingValues(0.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = Space.m), Arrangement.spacedBy(Space.s), Alignment.CenterVertically) {
                Say(stringResource(R.string.check_n_of, index + 1, of), Type.label, Modifier.weight(1f))
                CheckBadge(row, face, step)
                IcoButton(R.drawable.ic_close, stringResource(R.string.close), onClose)
            }
            Column(Modifier.padding(horizontal = Edge.line).clip(Shapes.tile).verticalScroll(rememberScrollState()).padding(start = Space.m, end = Space.m, bottom = Space.l), Arrangement.spacedBy(Space.m)) {
                Box(Modifier.fillMaxWidth().heightIn(min = Space.touch).tap(stringResource(R.string.close), onClick = onClose), Alignment.CenterStart) { Head(checkTitle(row.check.title)) }
                if (row.check.why.isNotEmpty()) Say(stringResource(R.string.check_why, row.check.why), Type.small)
                if (row.check.source == "regression") Say(stringResource(R.string.check_kept), Type.small)
                Steps(row, step)
                if (face == Face.PROBLEM) ExpectedGot(row.result?.expected, row.result?.got)
                row.by?.takeIf { row.result != null }?.let { Say(stringResource(R.string.tested_on, it), Type.small) }
                row.result?.shot?.let { Shot(it, stringResource(R.string.screenshot_then), shot, Modifier.width(220.dp).heightIn(160.dp, 420.dp)) }
                // Null [actions]: the job is done with its last check, which the engine keeps, or this is the past.
                if (actions != null) Dispute { actions.dropCheck(row.check.id, it); onClose() }
            }
        }
    }
}

/** A step is ticked only when the state proves that it ran: all of a passed check, those before the failed one, or those before [step]. */
fun stepFaces(row: CheckRow, step: Int?): List<Face> = row.check.steps.indices.map { i ->
    val r = row.result
    when {
        row.running -> if (step == null || i > step) Face.WAIT else if (i == step) Face.WORK else Face.DONE
        r == null -> Face.WAIT
        r.pass -> Face.DONE
        r.failedStep == null || i > r.failedStep!! -> Face.WAIT
        i == r.failedStep -> Face.PROBLEM
        else -> Face.DONE
    }
}

@Composable
fun Steps(row: CheckRow, step: Int?) = Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
    val faces = stepFaces(row, step)
    row.check.steps.forEachIndexed { i, s ->
        val bring = remember { BringIntoViewRequester() }
        LaunchedEffect(faces[i]) { if (faces[i] == Face.WORK) bring.bringIntoView() }
        Line(faces[i], Modifier.bringIntoViewRequester(bring)) { Say(stepWords(s), if (faces[i] == Face.WORK || faces[i] == Face.PROBLEM) Type.strong else Type.body) }
    }
}

/** "This check is wrong", with room to say why. The reason goes into the log. */
@Composable
private fun Dispute(onDrop: (String) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    if (!open) return DeskButton(stringResource(R.string.check_wrong), { open = true })
    var why by rememberSaveable { mutableStateOf("") }
    LabelledField(why, { why = it }, stringResource(R.string.dispute_label), lines = 2)
    DeskButton(stringResource(R.string.dispute_send), { onDrop(why.trim()) }, look = Look.DANGER, enabled = why.isNotBlank())
}

/** A screenshot in a phone's outline, in its full width. What is too long is cut at the end. Draws nothing when the picture is missing (an example app comes without its screenshots); the outline stays while it loads. */
@Composable
fun Shot(hash: Hash?, label: String, shot: suspend (Hash) -> ImageBitmap?, modifier: Modifier = Modifier) {
    val (loaded, image) = produceState(false to null as ImageBitmap?, hash) { value = true to hash?.let { shot(it) } }.value
    if (loaded && image == null) return
    Box(modifier.clip(Shapes.button).background(Ink.paper).border(Edge.line, Ink.ink, Shapes.button), Alignment.TopCenter) {
        image?.let { Image(it, label, Modifier.fillMaxWidth().padding(Edge.line).clip(Shapes.card), contentScale = ContentScale.FillWidth, alignment = Alignment.TopCenter) }
    }
}
