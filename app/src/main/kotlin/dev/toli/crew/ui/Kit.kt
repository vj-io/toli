package dev.toli.crew.ui

import android.animation.ValueAnimator
import android.os.SystemClock
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.res.stringResource
import dev.toli.crew.R
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

// The parts every screen is made of. Look and behaviour of a tile, a button or a badge change here and nowhere else.

// ---- Motion ----

/** True makes every change a cut, as Android's "remove animations" does. Set by the gallery and by tests. */
val LocalStill = staticCompositionLocalOf { false }

@Composable
fun still() = LocalStill.current || !ValueAnimator.areAnimatorsEnabled()

@Composable
fun <T> timed(ms: Int, wait: Int = 0): FiniteAnimationSpec<T> = if (still()) snap() else tween(ms, wait)

/** Slides a tile in, [order] tiles after the first one. */
@Composable
fun Modifier.arrive(order: Int, on: Boolean): Modifier {
    if (!on) return this
    val p = remember { Animatable(0f) }
    val spec = timed<Float>(Motion.open, order * Motion.stagger)
    LaunchedEffect(Unit) { p.animateTo(1f, spec) }
    return graphicsLayer { alpha = p.value; translationY = (1 - p.value) * 28.dp.toPx() }
}

/** The ring that spreads from the finger when a job is sent off. Drawn over the whole board by ToliApp. */
class Ring { var at by mutableStateOf<Offset?>(null); val size = Animatable(0f) }

fun ContentDrawScope.drawRing(ring: Ring) {
    val at = ring.at ?: return
    val r = ring.size.value * maxOf(size.width, size.height)
    drawCircle(Ink.ink, r, at, style = Stroke(22.dp.toPx()))
    drawCircle(Ink.fixed, r, at, style = Stroke(16.dp.toPx()))
}

// ---- Words ----

/** What the words stand on, so that their colour always has enough contrast. */
enum class Ground { LIGHT, INK, COLOUR }
val LocalGround = compositionLocalOf { Ground.LIGHT }

fun TextStyle.on(ground: Ground): Color = when (ground) {
    Ground.LIGHT -> color
    Ground.INK -> if (color == Ink.muted) Ink.onInkMuted else Ink.onInk
    Ground.COLOUR -> Ink.ink
}

/** Devanagari needs room above and below the line for its vowel signs, and its letters must stay joined. */
fun TextStyle.fit(text: String): TextStyle = if (isDevanagari(text)) copy(lineHeight = lineHeight * 1.2f, letterSpacing = 0.em) else this

@Composable
fun Say(text: String, style: TextStyle = Type.body, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE, minLines: Int = 1, align: TextAlign? = null) =
    Text(text, modifier, style.on(LocalGround.current), style = style.fit(text), maxLines = maxLines, minLines = minLines, overflow = TextOverflow.Ellipsis, textAlign = align)

@Composable
fun Head(text: String, modifier: Modifier = Modifier, style: TextStyle = Type.title, maxLines: Int = Int.MAX_VALUE) = Say(text, style, modifier.semantics { heading() }, maxLines)

/** One or two Latin words in capitals. Longer facts and Hindi stay as written. */
fun caps(text: String) = if (isDevanagari(text) || text.trim().count { it == ' ' } > 1) text else text.uppercase(Locale.ROOT)

// ---- Faces: the five states anything on the board can be in ----

/** WAIT white, WORK ink, DONE a plain tick, FIXED lime, PROBLEM coral. */
enum class Face { WAIT, WORK, DONE, FIXED, PROBLEM }

val Face.fill get() = when (this) { Face.WORK -> Ink.ink; Face.FIXED -> Ink.fixed; Face.PROBLEM -> Ink.problem; else -> Ink.tile }
val Face.ground get() = when (this) { Face.WORK -> Ground.INK; Face.FIXED, Face.PROBLEM -> Ground.COLOUR; else -> Ground.LIGHT }

@Composable
fun Badge(text: String, face: Face, modifier: Modifier = Modifier) {
    val onInkTile = LocalGround.current == Ground.INK
    CompositionLocalProvider(LocalGround provides face.ground) {
        Row(
            modifier.background(face.fill, Shapes.pill).border(Edge.line, if (onInkTile) Ink.onInk else Ink.ink, Shapes.pill).padding(horizontal = 10.dp, vertical = 4.dp)
                .clearAndSetSemantics { this.text = AnnotatedString(text) },
            Arrangement.spacedBy(Space.xs), Alignment.CenterVertically,
        ) {
            Say(caps(text), Type.label.copy(color = Ink.ink), maxLines = 1)
            if (face == Face.FIXED) Ico(R.drawable.ic_check, size = 12.dp)
            if (face == Face.PROBLEM) Ico(R.drawable.ic_close, size = 12.dp)
        }
    }
}

/** One square. It fills from the left while its tile flips. */
@Composable
fun Pip(face: Face, modifier: Modifier = Modifier, size: Dp = 18.dp) {
    var from by remember { mutableStateOf(face) }
    val p = remember { Animatable(1f) }
    val spec = timed<Float>(Motion.flip)
    LaunchedEffect(face) { if (from != face) { p.snapTo(0f); p.animateTo(1f, spec); from = face } }
    val edge = if (LocalGround.current == Ground.INK) Ink.onInk else Ink.ink
    Box(modifier.size(size).background(from.fill, Shapes.pip).drawBehind {
        if (p.value > 0 && face != from) drawRoundRect(face.fill, size = Size(this.size.width * p.value, this.size.height), cornerRadius = CornerRadius(5.dp.toPx()))
        val u = this.size.width / 18
        fun line(ax: Float, ay: Float, bx: Float, by: Float) = drawLine(Ink.ink, Offset(ax * u, ay * u), Offset(bx * u, by * u), 2.dp.toPx(), StrokeCap.Round)
        if (p.value == 1f) when (face) {
            Face.DONE, Face.FIXED -> { line(5f, 9.5f, 8f, 12.5f); line(8f, 12.5f, 13f, 6f) }
            Face.PROBLEM -> { line(6f, 6f, 12f, 12f); line(12f, 6f, 6f, 12f) }
            else -> {}
        }
    }.border(Edge.line, edge, Shapes.pip))
}

/** One square per check, in the order of the checks. */
@Composable
fun Pips(faces: List<Face>, label: String, modifier: Modifier = Modifier) =
    androidx.compose.foundation.layout.FlowRow(modifier.clearAndSetSemantics { contentDescription = label }, Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp)) { faces.forEach { Pip(it) } }

/** A line of text with its state in front. */
@Composable
fun Line(face: Face, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Row(modifier, Arrangement.spacedBy(Space.m)) { Pip(face, Modifier.padding(top = 2.dp)); Column(Modifier.weight(1f), content = content) }

@Composable
fun Bar(part: Float, label: String, modifier: Modifier = Modifier, paused: Boolean = false) = Box(
    modifier.fillMaxWidth().height(20.dp).background(Ink.tile, Shapes.chip).drawBehind {
        drawRoundRect(if (paused) Ink.muted else Ink.ink, size = Size(size.width * part.coerceIn(0f, 1f), size.height), cornerRadius = CornerRadius(8.dp.toPx()))
    }.border(Edge.line, Ink.ink, Shapes.chip).semantics { contentDescription = label }
)

// ---- Surfaces ----

/** Keeps what it is put on above the navigation bar. The last thing on every screen has it; backgrounds go before it. */
@Composable
fun Modifier.clearOfBar() = windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))

/** White that runs on under the camera hole and the buttons beside a phone that lies down. With [left], on both sides and with a line on top. */
fun Modifier.panel(left: Boolean) = drawBehind {
    val on = 160.dp.toPx()
    val from = if (left) -on else 0f
    drawRect(Ink.tile, Offset(from, 0f), Size(size.width + on - from, size.height))
    if (left) drawLine(Ink.ink, Offset(from, 0f), Offset(size.width + on, 0f), Edge.line.toPx())
}

/** Paper with a faint grid. Lies under every screen. */
fun Modifier.desk() = background(Ink.paper).drawWithCache {
    val step = Edge.grid.toPx()
    val (w, h) = size
    val lines = buildList {
        var x = step; while (x < w) { add(Offset(x, 0f)); add(Offset(x, h)); x += step }
        var y = step; while (y < h) { add(Offset(0f, y)); add(Offset(w, y)); y += step }
    }
    onDrawBehind { drawPoints(lines, PointMode.Lines, Ink.grid, 1.dp.toPx()) }
}

fun Modifier.dashed(corner: Dp = 18.dp) = drawBehind {
    val w = Edge.line.toPx()
    drawRoundRect(Ink.ink, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(corner.toPx()), Stroke(w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 5.dp.toPx()))))
}

/**
 * A tile on the board. WORK fills it with ink; a FIXED tile keeps its white face and gets a lime ring, so that a board full of
 * proved checks stays readable and lime stays strong.
 */
@Composable
fun Tile(
    modifier: Modifier = Modifier, face: Face = Face.WAIT, pad: PaddingValues = PaddingValues(Space.m), onClick: (() -> Unit)? = null, clickLabel: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val ink = face == Face.WORK
    CompositionLocalProvider(LocalGround provides if (ink) Ground.INK else Ground.LIGHT) {
        Column(
            modifier
                .drawBehind { if (face == Face.FIXED) Edge.heavy.toPx().let { o -> drawRoundRect(Ink.fixed, Offset(-o, -o), Size(size.width + 2 * o, size.height + 2 * o), CornerRadius(18.dp.toPx() + o)) } }
                .shadow(if (face == Face.FIXED) 0.dp else 7.dp, Shapes.tile, clip = false, ambientColor = Ink.shade, spotColor = Ink.ink)
                .background(if (ink) Ink.ink else Ink.tile, Shapes.tile).border(Edge.line, Ink.ink, Shapes.tile)
                .then(if (onClick != null) Modifier.tap(clickLabel, shape = Shapes.tile, onClick = onClick).heightIn(min = Space.touch) else Modifier)
                .padding(pad),
            Arrangement.spacedBy(Space.s), content = content,
        )
    }
}

/** A tile that turns over when its [face] changes: the old side until it stands on edge, then the new one. */
@Composable
fun FlipTile(face: Face, modifier: Modifier = Modifier, onClick: () -> Unit, clickLabel: String, content: @Composable ColumnScope.(Face) -> Unit) {
    var shown by remember { mutableStateOf(face) }
    val turn = remember { Animatable(0f) }
    val spec = timed<Float>(Motion.flip / 2)
    LaunchedEffect(face) {
        if (shown == face) { turn.snapTo(0f); return@LaunchedEffect }
        turn.animateTo(90f, spec)
        shown = face
        turn.snapTo(-90f)
        turn.animateTo(0f, spec)
    }
    Tile(modifier.graphicsLayer { rotationX = turn.value; cameraDistance = 14 * density }, shown, onClick = onClick, clickLabel = clickLabel) { content(shown) }
}

/** A small filled card inside a tile. */
@Composable
fun Card(face: Face, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = CompositionLocalProvider(LocalGround provides face.ground) {
    Column(modifier.background(face.fill, Shapes.card).border(Edge.line, Ink.ink, Shapes.card).padding(horizontal = 10.dp, vertical = Space.s), content = content)
}

/** A verdict pressed onto the card. */
@Composable
fun Stamp(text: String, face: Face, modifier: Modifier = Modifier, land: Boolean = false) {
    val p = remember { Animatable(if (land) 0f else 1f) }
    val spec = timed<Float>(Motion.open, Motion.open)
    LaunchedEffect(Unit) { p.animateTo(1f, spec) }
    CompositionLocalProvider(LocalGround provides Ground.COLOUR) {
        Box(modifier.graphicsLayer { rotationZ = -5f; val s = 1.8f - 0.8f * p.value; scaleX = s; scaleY = s; alpha = p.value }
            .background(face.fill, Shapes.chip).border(Edge.heavy, Ink.ink, Shapes.chip).padding(horizontal = Space.m, vertical = 6.dp).clearAndSetSemantics { this.text = AnnotatedString(text) }) {
            Say(caps(text), Type.title)
        }
    }
}

// ---- Touch ----

/** A second tap right after the first is the same intention, so it must not ask twice. */
@Composable
fun once(onClick: () -> Unit): () -> Unit {
    val latest by rememberUpdatedState(onClick)
    return remember { var last = -1_000L; { SystemClock.uptimeMillis().let { if (it - last >= 400) { last = it; latest() } } } }
}

@Composable
fun Modifier.tap(label: String?, role: Role? = null, shape: Shape? = null, onClick: () -> Unit): Modifier =
    (if (shape != null) graphicsLayer { this.shape = shape; clip = true } else this).clickable(onClickLabel = label, role = role, onClick = once(onClick))

enum class Look(val face: Face) { MAIN(Face.FIXED), PLAIN(Face.WAIT), DANGER(Face.PROBLEM) }

/** A button stands on a solid shadow and drops into it while it is pressed. [ring] starts the spreading ring at the finger. */
@Composable
fun DeskButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, look: Look = Look.PLAIN, @DrawableRes icon: Int? = null, enabled: Boolean = true, ring: Ring? = null) {
    val touch = remember { MutableInteractionSource() }
    val down by touch.collectIsPressedAsState()
    val haptic = LocalHapticFeedback.current
    var finger by remember { mutableStateOf(Offset.Zero) }
    var place by remember { mutableStateOf<LayoutCoordinates?>(null) }
    LaunchedEffect(touch) { touch.interactions.collect { if (it is PressInteraction.Press) { finger = it.pressPosition; haptic.performHapticFeedback(HapticFeedbackType.VirtualKey) } } }
    val drop by animateFloatAsState(if (down) 1f else 0f, timed(Motion.press), label = "press")
    val send = once { if (ring != null) ring.at = place?.takeIf { it.isAttached }?.localToRoot(finger); onClick() }
    CompositionLocalProvider(LocalGround provides if (enabled) look.face.ground else Ground.LIGHT) {
        Box(
            modifier.onShadow(enabled) { drop }.then(if (ring != null) Modifier.onGloballyPositioned { place = it } else Modifier)
                .background(if (enabled) look.face.fill else Ink.paper, Shapes.button).border(Edge.line, if (enabled) Ink.ink else Ink.muted, Shapes.button)
                .clickable(touch, null, enabled, role = Role.Button, onClick = send).padding(horizontal = Space.l, vertical = Space.m),
            Alignment.Center,
        ) { ButtonWords(text, icon, if (enabled) Type.button else Type.button.copy(color = Ink.muted)) }
    }
}

@Composable
private fun ButtonWords(text: String, @DrawableRes icon: Int?, style: TextStyle) = Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
    if (icon != null) Ico(icon, size = 20.dp, tint = style.on(LocalGround.current))
    Say(text, style, Modifier.weight(1f, fill = false), align = TextAlign.Center)
}

private fun Modifier.onShadow(on: Boolean = true, drop: () -> Float) = padding(end = Edge.hard, bottom = Edge.hard).defaultMinSize(Space.touch, Space.touch)
    .drawBehind { val h = Edge.hard.toPx(); if (on && drop() < 1f) drawRoundRect(Ink.ink, Offset(h, h), size, CornerRadius(12.dp.toPx())) }
    .graphicsLayer { val h = Edge.hard.toPx() * drop(); translationX = h; translationY = h }

const val HOLD_MS = 600L

/**
 * Must be held, so that a stray touch never ends a job. The time is measured apart from the filling, because with animations
 * turned off the filling is instant. Screen readers get an ordinary button that leads to [onAsk], a question.
 */
@Composable
fun HoldButton(text: String, hint: String, onHeld: () -> Unit, onAsk: () -> Unit, modifier: Modifier = Modifier) {
    val fill = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val held by rememberUpdatedState(onHeld)
    var tooShort by remember { mutableStateOf(false) }
    val ask = once(onAsk)
    Box(
        modifier.onShadow { fill.value.coerceIn(0f, 1f).let { if (it > 0) 1f else 0f } }.background(Ink.tile, Shapes.button)
            .drawBehind { if (fill.value > 0) drawRoundRect(Ink.problem, size = Size(size.width * fill.value, size.height), cornerRadius = CornerRadius(12.dp.toPx())) }
            .border(Edge.line, Ink.ink, Shapes.button)
            .semantics(mergeDescendants = true) { role = Role.Button; onClick { ask(); true } }.focusable()
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    haptic.performHapticFeedback(HapticFeedbackType.VirtualKey)
                    val filling = scope.launch { fill.snapTo(0.02f); fill.animateTo(1f, tween(HOLD_MS.toInt(), easing = LinearEasing)) }
                    val letGo = withTimeoutOrNull(HOLD_MS) { tryAwaitRelease(); true } ?: false
                    filling.cancel()
                    tooShort = letGo
                    if (!letGo) { haptic.performHapticFeedback(HapticFeedbackType.Confirm); held() }
                    scope.launch { fill.animateTo(0f, tween(Motion.press)) }
                })
            }.padding(horizontal = Space.l, vertical = Space.m),
        Alignment.Center,
    ) { ButtonWords(if (tooShort) hint else text, R.drawable.ic_stop, Type.button) }
}

@Composable
fun Ico(@DrawableRes id: Int, label: String? = null, size: Dp = 24.dp, tint: Color = Type.body.on(LocalGround.current)) = Icon(painterResource(id), label, Modifier.size(size), tint)

@Composable
fun IcoButton(@DrawableRes id: Int, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) =
    Box(modifier.size(Space.touch).tap(null, Role.Button, Shapes.button, onClick), Alignment.Center) { Ico(id, label) }

// ---- Overlays and fields ----

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) = ModalBottomSheet(
    onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Ink.tile, contentColor = Ink.ink, scrimColor = Ink.ink.copy(alpha = 0.5f),
    shape = Shapes.tile.copy(bottomStart = CornerSize(0), bottomEnd = CornerSize(0)), dragHandle = {
        // Material lets a tap on the handle close the sheet, so it needs a name and the size of a button.
        val close = stringResource(R.string.close)
        Box(Modifier.size(96.dp, Space.touch).semantics { contentDescription = close }, Alignment.Center) { Box(Modifier.size(40.dp, 5.dp).background(Ink.ink, Shapes.pill)) }
    },
) { Column(Modifier.verticalScroll(rememberScrollState()).padding(start = Space.l, end = Space.l, bottom = Space.xl), Arrangement.spacedBy(Space.m), content = content) }

/** A question with two answers. [danger] marks an answer that ends something. */
@Composable
fun Question(title: String, about: String, yes: String, no: String, danger: Boolean, onYes: () -> Unit, onNo: () -> Unit) =
    Dialog(onNo, DialogProperties(usePlatformDefaultWidth = false)) {
        Tile(Modifier.padding(Space.xl).fillMaxWidth(), pad = PaddingValues(Space.l)) {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(Space.m)) {
                Head(title)
                Say(about)
                DeskButton(yes, onYes, Modifier.fillMaxWidth(), if (danger) Look.DANGER else Look.MAIN)
                DeskButton(no, onNo, Modifier.fillMaxWidth())
            }
        }
    }

@Composable
fun LabelledField(
    value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, hint: String = "", lines: Int = 1,
    secret: Boolean = false, keyboard: KeyboardOptions = KeyboardOptions.Default, help: String? = null, trailing: (@Composable () -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val bring = remember { BringIntoViewRequester() }
    val keyboardInset = WindowInsets.ime
    val density = LocalDensity.current
    // Without this only the line with the cursor stays clear of the keyboard. 96 dp fit above a keyboard on a phone that lies on its side.
    LaunchedEffect(focused) { if (focused) snapshotFlow { keyboardInset.getBottom(density) }.collectLatest { bring.bringIntoView(with(density) { Rect(0f, 0f, 1f, 96.dp.toPx()) }) } }
    Column(modifier.fillMaxWidth().bringIntoViewRequester(bring), Arrangement.spacedBy(Space.xs)) {
        Say(label, Type.label, Modifier.clearAndSetSemantics {})
        Row(
            Modifier.fillMaxWidth().background(Ink.tile, Shapes.button).border(BorderStroke(if (focused) Edge.heavy else Edge.line, Ink.ink), Shapes.button).heightIn(min = 52.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicTextField(
                value, onChange, Modifier.weight(1f).heightIn(min = 52.dp).onFocusChanged { focused = it.isFocused }.semantics { contentDescription = label },
                textStyle = Type.body, cursorBrush = SolidColor(Ink.ink), singleLine = lines == 1, minLines = lines, keyboardOptions = keyboard,
                visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            ) { field -> Box(Modifier.padding(horizontal = Space.m, vertical = 14.dp), Alignment.CenterStart) { Hinted(value.isEmpty(), hint, field) } } // the whole box takes the tap
            trailing?.invoke()
        }
        if (help != null) Say(help, Type.small)
    }
}

@Composable
fun Hinted(empty: Boolean, hint: String, field: @Composable () -> Unit) = Box { if (empty) Say(hint, Type.body.copy(color = Ink.muted)); field() }

@Composable
fun TopRow(onBack: () -> Unit, modifier: Modifier = Modifier, title: String = "", @DrawableRes icon: Int = R.drawable.ic_back, label: String, actions: @Composable () -> Unit = {}) =
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        IcoButton(icon, label, onBack)
        Box(Modifier.weight(1f).padding(horizontal = Space.s)) { if (title.isNotEmpty()) Head(title, maxLines = 1) }
        actions()
    }
