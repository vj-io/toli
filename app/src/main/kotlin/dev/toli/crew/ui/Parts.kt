package dev.toli.crew.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.toli.crew.R

/** The heading face has no Devanagari and is set tight, so Hindi headings use the body face with room for the matras. */
fun TextStyle.fit(text: String): TextStyle =
    if (fontFamily == Type.head && isDevanagari(text)) copy(fontFamily = Type.body, fontWeight = FontWeight.SemiBold, fontSize = fontSize * 0.88f, lineHeight = fontSize * 1.22f) else this

@Composable
fun Head(text: String, modifier: Modifier = Modifier, style: TextStyle = Type.title, color: Color = Color.Unspecified, maxLines: Int = Int.MAX_VALUE) =
    Text(text, modifier.semantics { heading() }, style = style.fit(text), color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)

@Composable
fun Ico(@DrawableRes id: Int, label: String? = null, tint: Color = LocalContentColor.current, size: Dp = 24.dp) =
    Icon(painterResource(id), label, Modifier.size(size), tint)

@Composable
fun IcoButton(@DrawableRes id: Int, label: String, onClick: () -> Unit, modifier: Modifier = Modifier) =
    IconButton(onClick, modifier.size(Space.touch)) { Ico(id, label, Ink.text) }

private val buttonPad = PaddingValues(horizontal = Space.m, vertical = Space.s)

@Composable
private fun RowScope.ButtonWords(text: String, @DrawableRes icon: Int?) {
    if (icon != null) { Ico(icon, size = 20.dp); Spacer(Modifier.width(Space.s)) }
    Text(text, style = Type.strong, color = LocalContentColor.current)
}

/** The one filled button of a screen. */
@Composable
fun WorkButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null, enabled: Boolean = true) =
    Button(onClick, modifier.heightIn(min = Space.touch), enabled, Shapes.panel,
        ButtonDefaults.buttonColors(Ink.work, Ink.onWork, Ink.panelHigh, Ink.muted), contentPadding = buttonPad) { ButtonWords(text, icon) }

@Composable
fun LineButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null, enabled: Boolean = true) =
    OutlinedButton(onClick, modifier.heightIn(min = Space.touch), enabled, Shapes.panel,
        ButtonDefaults.outlinedButtonColors(contentColor = Ink.text, disabledContentColor = Ink.muted), border = BorderStroke(1.dp, Ink.muted), contentPadding = buttonPad) { ButtonWords(text, icon) }

@Composable
fun QuietButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null) =
    TextButton(onClick, modifier.heightIn(min = Space.touch), shape = Shapes.panel,
        colors = ButtonDefaults.textButtonColors(contentColor = Ink.work), contentPadding = PaddingValues(horizontal = Space.s)) { ButtonWords(text, icon) }

@Composable
fun Field(
    value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, hint: String = "", lines: Int = 1,
    secret: Boolean = false, keyboard: KeyboardOptions = KeyboardOptions.Default, help: String? = null, trailing: (@Composable () -> Unit)? = null,
) = OutlinedTextField(
    value, onChange, modifier.fillMaxWidth(), textStyle = Type.bodyText, label = { Text(label, color = LocalContentColor.current) },
    placeholder = { Text(hint, style = Type.bodyText, color = Ink.muted) }, trailingIcon = trailing,
    supportingText = help?.let { { Text(it, style = Type.small, color = Ink.text) } },
    visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
    keyboardOptions = keyboard, singleLine = lines == 1, minLines = lines, shape = Shapes.panel,
    colors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = Ink.work, unfocusedBorderColor = Ink.muted, focusedLabelColor = Ink.work, unfocusedLabelColor = Ink.muted, cursorColor = Ink.work,
        focusedTextColor = Ink.text, unfocusedTextColor = Ink.text,
    ),
)

/** WORKING is amber; PASS and FAIL belong to proof results only. Always drawn next to a word that says the same. */
enum class Mark { WAITING, WORKING, DONE, PASS, FAIL }

@Composable
fun MarkIcon(mark: Mark, modifier: Modifier = Modifier) = Canvas(modifier.size(20.dp)) {
    val u = size.width / 20
    val thin = Stroke(1.75f * u)
    fun line(color: Color, ax: Float, ay: Float, bx: Float, by: Float) = drawLine(color, Offset(ax * u, ay * u), Offset(bx * u, by * u), 2.25f * u, StrokeCap.Round)
    when (mark) {
        Mark.WAITING -> drawCircle(Ink.muted, 5f * u, style = thin)
        Mark.WORKING -> { drawCircle(Ink.work, 8f * u, style = thin); drawCircle(Ink.work, 4f * u) }
        Mark.DONE, Mark.PASS -> (if (mark == Mark.PASS) Ink.pass else Ink.text).let { line(it, 3f, 10.5f, 8f, 15.5f); line(it, 8f, 15.5f, 17f, 5f) }
        Mark.FAIL -> { line(Ink.fail, 4.5f, 4.5f, 15.5f, 15.5f); line(Ink.fail, 15.5f, 4.5f, 4.5f, 15.5f) }
    }
}

@Composable
fun Marked(mark: Mark, modifier: Modifier = Modifier, gap: Dp = 12.dp, content: @Composable ColumnScope.() -> Unit) =
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(gap)) {
        MarkIcon(mark, Modifier.padding(top = 2.dp))
        Column(Modifier.weight(1f), content = content)
    }

@Composable
fun TopBar(onBack: (() -> Unit)?, title: String = "", actions: @Composable RowScope.() -> Unit = {}) =
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IcoButton(R.drawable.ic_back, stringResource(R.string.back), onBack)
        Head(title, Modifier.weight(1f).padding(horizontal = Space.s), maxLines = 1)
        actions()
    }

/** One scrolling column on a phone held upright, two side by side when there is room. */
@Composable
fun TwoPane(modifier: Modifier = Modifier, start: LazyListScope.() -> Unit, end: LazyListScope.() -> Unit) = BoxWithConstraints(modifier) {
    val pad = PaddingValues(bottom = Space.xl)
    if (maxWidth < 600.dp) LazyColumn(Modifier.fillMaxSize(), contentPadding = pad) { start(); end() }
    else Row(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxHeight(), contentPadding = pad, content = start)
        LazyColumn(Modifier.weight(1f).fillMaxHeight(), contentPadding = pad, content = end)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) = ModalBottomSheet(
    onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Ink.panel, contentColor = Ink.text,
    shape = Shapes.panel.copy(bottomStart = CornerSize(0), bottomEnd = CornerSize(0)),
) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(start = Space.m, end = Space.m, bottom = Space.l), Arrangement.spacedBy(Space.m), content = content)
}

/** A sheet with one text box: change the app, or dispute a check. */
@Composable
fun AskSheet(title: String, about: String, label: String, button: String, value: String, onChange: (String) -> Unit, onClose: () -> Unit, onSend: () -> Unit) = Sheet(onClose) {
    Head(title)
    if (about.isNotEmpty()) Text(about, style = Type.bodyText)
    Field(value, onChange, label, lines = 3)
    WorkButton(button, onSend, Modifier.fillMaxWidth(), enabled = value.isNotBlank())
}
