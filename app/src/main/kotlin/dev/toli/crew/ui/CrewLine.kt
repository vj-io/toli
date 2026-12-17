package dev.toli.crew.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.toli.core.NodeId
import dev.toli.core.crew.Role
import dev.toli.crew.R

/** True draws everything without movement, as if the phone's animations were off. */
val LocalStill = staticCompositionLocalOf { false }

/** Faint squared paper, so that the crew line reads as a drawing. */
fun Modifier.paper() = clipToBounds().drawBehind {
    val step = 24.dp.toPx()
    var x = step / 2
    while (x < size.width) { drawLine(Ink.lineFaint, Offset(x, 0f), Offset(x, size.height)); x += step }
    var y = step / 2
    while (y < size.height) { drawLine(Ink.lineFaint, Offset(0f, y), Offset(size.width, y)); y += step }
}

private val nodeW = 28.dp
private val nodeH = 46.dp
private val nodeTop = 14.dp

/**
 * The crew, drawn as phones on one line. A pulse runs from phone to phone only when [working] changes or another check
 * has [finished], because that is when a message really went between them. [onAdd] draws the next phone dashed.
 */
@Composable
fun CrewLine(
    phones: List<PhoneUi>, lead: NodeId?, phase: Phase?, working: List<NodeId>, finished: Int,
    onTap: () -> Unit, modifier: Modifier = Modifier, onAdd: (() -> Unit)? = null,
) {
    val still = LocalStill.current || !ValueAnimator.areAnimatorsEnabled()
    val spots = phones.size + if (onAdd != null) 1 else 0
    if (spots == 0) return

    var pulses by remember { mutableStateOf(emptyList<Pair<NodeId, NodeId>>()) }
    val travel = remember { Animatable(0f) }
    var seenWorking by remember { mutableStateOf(working) }
    var seenFinished by remember { mutableStateOf(finished) }
    LaunchedEffect(working, finished) {
        val now = moves(seenWorking, working, lead).ifEmpty {
            if (finished > seenFinished && lead != null) working.filter { it != lead }.map { it to lead } else emptyList()
        }
        seenWorking = working; seenFinished = finished
        if (now.isEmpty() || still) return@LaunchedEffect
        pulses = now
        travel.snapTo(0f)
        travel.animateTo(1f, tween(900, easing = FastOutSlowInEasing))
        pulses = emptyList()
    }
    // While a phone joins, the cells narrow and the new one slides in from the edge: the line gets longer.
    val drawn by animateFloatAsState(spots.toFloat(), if (still) tween(0) else tween(500), label = "spots")

    BoxWithConstraints(modifier.fillMaxWidth().paper()) {
        val cell = maxOf(maxWidth / drawn, 104.dp)
        Box(Modifier.horizontalScroll(rememberScrollState())) {
            Canvas(Modifier.width(cell * spots).height(nodeTop + nodeH + 8.dp)) {
                val y = (nodeTop + nodeH / 2).toPx()
                fun centre(i: Int) = cell.toPx() * i + (Space.m + nodeW / 2).toPx()
                val stroke = 1.75.dp.toPx()
                val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
                fun away(i: Int) = i >= phones.size || phones[i].away
                drawLine(Ink.muted, Offset(0f, y), Offset(centre(0), y), stroke)
                for (i in 1 until spots) drawLine(Ink.muted, Offset(centre(i - 1), y), Offset(centre(i), y), stroke, pathEffect = if (away(i) || away(i - 1)) dash else null)
                if (onAdd == null) drawLine(Ink.line, Offset(centre(spots - 1), y), Offset(maxOf(size.width, this@BoxWithConstraints.maxWidth.toPx()), y), stroke)

                for ((from, to) in pulses) {
                    val a = phones.indexOfFirst { it.node == from }
                    val b = phones.indexOfFirst { it.node == to }
                    if (a < 0 || b < 0) continue
                    val x = centre(a) + (centre(b) - centre(a)) * travel.value
                    val tail = (if (b > a) -1 else 1) * 22.dp.toPx()
                    drawLine(Ink.work, Offset(x + tail, y), Offset(x, y), 3.dp.toPx(), StrokeCap.Round)
                    drawCircle(Ink.work, 4.5.dp.toPx(), Offset(x, y))
                }
                for (i in 0 until spots) {
                    val phone = phones.getOrNull(i)
                    val busy = phone != null && phone.node in working
                    node(
                        Offset(centre(i), y), if (busy || phone == null) Ink.work else if (away(i)) Ink.muted else Ink.text,
                        if (away(i)) dash else null, phone?.let { roleNow(it.roles, phase) }, plus = phone == null, strong = busy,
                    )
                }
            }
            Row {
                phones.forEach { p ->
                    key(p.node) {
                        Spot(Modifier.width(cell).clickable(onClickLabel = stringResource(R.string.see_phones), onClick = onTap),
                            if (p.isSelf) stringResource(R.string.this_phone) else p.name, doing(p, phase, p.node in working, phones.size), p.node in working)
                    }
                }
                if (onAdd != null) Spot(Modifier.width(cell).clickable(onClick = onAdd), stringResource(R.string.add_phone), "", true)
            }
        }
    }
}

val PhoneUi.away get() = !isSelf && path == null

@Composable
private fun Spot(modifier: Modifier, name: String, doing: String, amber: Boolean) =
    Column(modifier.padding(start = Space.m, end = Space.xs, top = nodeTop + nodeH + 6.dp, bottom = 10.dp)) {
        Text(name, style = Type.small, color = if (amber && doing.isEmpty()) Ink.work else Ink.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (doing.isNotEmpty()) Text(doing, style = Type.small, color = if (amber) Ink.work else Ink.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }

/** One phone as drawn on the line. Also used, larger, around a screenshot on the evidence card. */
private fun DrawScope.node(c: Offset, ink: Color, dash: PathEffect?, role: Role?, plus: Boolean, strong: Boolean) {
    val w = nodeW.toPx(); val h = nodeH.toPx()
    val corner = CornerRadius(5.dp.toPx())
    val at = Offset(c.x - w / 2, c.y - h / 2)
    drawRoundRect(Ink.ground, at, Size(w, h), corner)
    drawRoundRect(ink, at, Size(w, h), corner, style = Stroke((if (strong) 2.5.dp else 1.75.dp).toPx(), pathEffect = dash))
    drawLine(ink, Offset(c.x - 4.dp.toPx(), at.y + h - 5.dp.toPx()), Offset(c.x + 4.dp.toPx(), at.y + h - 5.dp.toPx()), 1.5.dp.toPx(), StrokeCap.Round)
    val u = 1.dp.toPx()
    val glyph = Path().apply {
        fun m(x: Float, y: Float) = moveTo(c.x + x * u, c.y + y * u)
        fun l(x: Float, y: Float) = lineTo(c.x + x * u, c.y + y * u)
        when {
            plus -> { m(0f, -5f); l(0f, 5f); m(-5f, 0f); l(5f, 0f) }
            role == Role.LEAD -> { m(-3f, -5f); l(-7f, 0f); l(-3f, 5f); m(3f, -5f); l(7f, 0f); l(3f, 5f) }
            role == Role.STAGE -> { m(-3.5f, -5f); l(5f, 0f); l(-3.5f, 5f); close() }
            role == Role.PROVER -> { m(-6f, 0.5f); l(-2f, 4.5f); l(6f, -5f) }
            role == Role.HELPER -> { m(0f, 6f); l(0f, 1f); l(-5f, -5f); m(0f, 1f); l(5f, -5f) }
        }
    }
    drawPath(glyph, ink, style = Stroke((if (strong) 2.5f else 2f) * u, cap = StrokeCap.Round, join = StrokeJoin.Round))
}
