package dev.toli.crew.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.toli.core.NodeId
import dev.toli.crew.R

val PhoneUi.away get() = !isSelf && path == null

private val wire = 36.dp

/**
 * The crew: one tile per phone, joined by a wire. A lime dot runs along the wire only when [working] changes or another check has
 * [finished], because that is when a message really passed. [onAdd] draws the place of the next phone, dashed.
 */
@Composable
fun CrewWire(
    phones: List<PhoneUi>, lead: NodeId?, phase: Phase?, working: List<NodeId>, finished: Int,
    onPhone: (NodeId) -> Unit, modifier: Modifier = Modifier, side: PaddingValues = PaddingValues(horizontal = Space.l), onAdd: (() -> Unit)? = null,
) {
    val still = still()
    val spots = phones.size + if (onAdd != null) 1 else 0
    if (spots == 0) return

    var runs by remember { mutableStateOf(emptyList<Pair<Int, Int>>()) }
    val travel = remember { Animatable(0f) }
    var seenWorking by remember { mutableStateOf(working) }
    var seenFinished by remember { mutableStateOf(finished) }
    LaunchedEffect(working, finished) {
        val now = moves(seenWorking, working, lead).ifEmpty {
            if (finished > seenFinished && lead != null) working.filter { it != lead }.map { it to lead } else emptyList()
        }
        seenWorking = working; seenFinished = finished
        if (still) return@LaunchedEffect
        runs = now.map { (a, b) -> phones.indexOfFirst { it.node == a } to phones.indexOfFirst { it.node == b } }.filter { it.first >= 0 && it.second >= 0 }
        if (runs.isEmpty()) return@LaunchedEffect
        travel.snapTo(0f)
        travel.animateTo(1f, tween(Motion.ring, easing = FastOutSlowInEasing))
        runs = emptyList()
    }

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val room = maxWidth - Space.l * 2
        // Two fit next to each other. With more, the next one shows at the edge, so it is clear that the row goes on.
        val target = when { spots == 1 -> room; spots == 2 -> (room - wire) / 2; else -> (room - wire) / 2 - Space.l }
        val width by animateDpAsState(target, timed(Motion.open), label = "phone")
        val list = rememberLazyListState()
        LazyRow(state = list, contentPadding = side, flingBehavior = rememberSnapFlingBehavior(list, SnapPosition.Start), userScrollEnabled = spots > 2, verticalAlignment = Alignment.CenterVertically) {
            itemsIndexed(phones, key = { _, p -> p.node }) { i, p ->
                Row(if (still) Modifier else Modifier.animateItem(), verticalAlignment = Alignment.CenterVertically) {
                    PhoneTile(p, phase, p.node in working, phones.size, Modifier.width(width)) { onPhone(p.node) }
                    if (i < spots - 1) Wire(loose = i == phones.size - 1 || p.away || phones[i + 1].away) {
                        // The dot crosses each wire of its way in turn and passes behind the phones between them.
                        runs.firstNotNullOfOrNull { (a, b) ->
                            val hop = if (b > a) i - a else a - 1 - i
                            val at = travel.value * kotlin.math.abs(b - a) - hop
                            if (i in minOf(a, b) until maxOf(a, b) && at in 0f..1f) (if (b > a) at else 1 - at) else null
                        }
                    }
                }
            }
            if (onAdd != null) item("add") {
                Column(Modifier.width(width).dashed().tap(null, shape = Shapes.tile, onClick = onAdd).padding(Space.m), Arrangement.spacedBy(2.dp)) {
                    Ico(R.drawable.ic_plus, size = with(LocalDensity.current) { Type.label.lineHeight.toDp() } * lines())
                    Say(stringResource(R.string.add_phone), Type.strong, maxLines = 1)
                }
            }
        }
    }
}

/** Larger text wraps. Every tile then keeps two lines, so that the row stays level. */
@Composable
private fun lines() = if (LocalDensity.current.fontScale > 1.15f) 2 else 1

@Composable
private fun PhoneTile(p: PhoneUi, phase: Phase?, working: Boolean, crew: Int, modifier: Modifier, onClick: () -> Unit) =
    Tile(modifier, if (working) Face.WORK else Face.WAIT, onClick = onClick, clickLabel = stringResource(R.string.see_phones)) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Say(doing(p, phase, working, crew), Type.label, maxLines = lines(), minLines = lines())
            Say(if (p.isSelf) stringResource(R.string.this_phone) else p.name, Type.strong, maxLines = 1)
        }
    }

@Composable
private fun Wire(loose: Boolean, dot: () -> Float?) = Canvas(Modifier.width(wire).height(16.dp)) {
    val y = size.height / 2
    val w = Edge.line.toPx()
    drawLine(Ink.ink, Offset(0f, y), Offset(size.width, y), w, pathEffect = if (loose) PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())) else null)
    dot()?.let { val c = Offset(size.width * it, y); drawCircle(Ink.fixed, 6.dp.toPx(), c); drawCircle(Ink.ink, 6.dp.toPx(), c, style = Stroke(w)) }
}
