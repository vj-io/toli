package dev.toli.crew.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import dev.toli.core.job.AppBundle
import dev.toli.core.job.editProblem
import dev.toli.crew.R

/** The symbols a phone keyboard hides. Tab is two spaces. */
private val symbols = listOf("\t", "{", "}", "(", ")", "[", "]", "<", ">", "/", "=", ";", ":", "\"", "'", ".", ",", "+")

/** Colours come from the palette, and only as weight, slant and tints: lime and coral are fills, never text. */
private fun style(tok: Tok) = when (tok) {
    Tok.TAG -> SpanStyle(fontWeight = FontWeight.Bold)
    Tok.ATTR -> SpanStyle(fontWeight = FontWeight.SemiBold, color = Ink.muted)
    Tok.STRING -> SpanStyle(background = Ink.fixed.copy(alpha = 0.45f))
    Tok.COMMENT -> SpanStyle(fontStyle = FontStyle.Italic, color = Ink.muted)
    Tok.KEYWORD -> SpanStyle(fontWeight = FontWeight.Bold, background = Ink.problem.copy(alpha = 0.2f))
}

private fun coloured(file: String, text: String): AnnotatedString = buildAnnotatedString {
    append(text)
    highlight(file, text).forEach { addStyle(style(it.tok), it.start, it.end) }
}

private val codeStyle = Type.code.copy(color = Ink.ink)

/** The text of a file or of the checks while it is edited: no corrections, a keyboard of plain characters, and a row of the symbols a phone keyboard hides. */
@Composable
fun CodeField(field: TextFieldValue, onChange: (TextFieldValue) -> Unit, description: String, modifier: Modifier = Modifier) = Column(modifier) {
    val context = LocalContext.current
    BasicTextField(
        field, onChange, Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).semantics { contentDescription = description },
        textStyle = codeStyle, cursorBrush = SolidColor(Ink.ink),
        // The code is not prose: no corrections, and a keyboard that types plain characters.
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
        decorationBox = { text -> Box(Modifier.padding(Space.m)) { text() } },
    )
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).semantics { contentDescription = context.getString(R.string.code_symbols) }) {
        symbols.forEach { s ->
            val insert = if (s == "\t") "  " else s
            val label = if (s == "\t") stringResource(R.string.code_tab) else s
            // Plain clicks, not the debounced taps of buttons: two brackets in a row are two taps.
            Box(
                Modifier.defaultMinSize(Space.touch, Space.touch).clickable(role = Role.Button) { insertAt(field.text, field.selection.start, field.selection.end, insert).let { (t, at) -> onChange(TextFieldValue(t, TextRange(at))) } },
                Alignment.Center,
            ) { Say(label, Type.strong, Modifier.padding(horizontal = Space.s).semantics { contentDescription = label }) }
        }
    }
}

/** The files of the open job's current version: read with colours and copied, or edited and saved as a new version that the crew tests. Export zip shares it all. */
@Composable
fun CodeScreen(job: JobUi, actions: CrewActions, onClose: () -> Unit) = Column(Modifier.fillMaxSize()) {
    val names = remember(job.files.keys) { job.files.keys.sortedBy { if (it == "index.html") "" else it } }
    var tab by rememberSaveable { mutableStateOf(names.firstOrNull().orEmpty()) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var drafts by rememberSaveable { mutableStateOf<Map<String, String>>(emptyMap()) } // the typed text of the files that were changed
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    val now = drafts[tab] ?: job.files[tab].orEmpty()
    val note = stringResource(R.string.changed_by_hand)
    val context = LocalContext.current
    TopRow(onClose, label = stringResource(R.string.back), title = stringResource(R.string.code_title))
    // Not DeskButton: its weighted text gets no width inside a scrolling row, and it is taller than a tab needs to be.
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Space.l), Arrangement.spacedBy(Space.s)) {
        names.forEach { name ->
            val on = name == tab
            Box(Modifier.defaultMinSize(Space.touch, Space.touch).clickable(role = Role.Tab) { tab = name }.semantics { selected = on }, Alignment.Center) {
                Box(Modifier.background(if (on) Ink.fixed else Ink.tile, Shapes.chip).border(Edge.line, Ink.ink, Shapes.chip).padding(horizontal = Space.m, vertical = Space.xs)) { Say(name, Type.strong, maxLines = 1) }
            }
        }
    }
    Box(Modifier.weight(1f).fillMaxWidth().padding(Space.l).background(Ink.tile, Shapes.button).border(Edge.line, Ink.ink, Shapes.button)) {
        key(tab) { if (editing) {
            var field by remember(tab) { mutableStateOf(TextFieldValue(now)) }
            val put = { v: TextFieldValue -> field = v; drafts = drafts + (tab to v.text); problem = null }
            CodeField(field, put, tab, Modifier.fillMaxSize())
        } else Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
            // ponytail: one Text for the whole file, coloured in one go when the file or tab changes (200 KB at most). Lazy lines if files ever grow.
            BasicText(remember(tab, now) { coloured(tab, now) }, Modifier.padding(Space.m), style = codeStyle)
        } }
    }
    problem?.let { Say(said(it), Type.strong, Modifier.padding(horizontal = Space.l)) }
    FlowRow(Modifier.fillMaxWidth().padding(Space.l).clearOfBar(), Arrangement.spacedBy(Space.s), Arrangement.spacedBy(Space.s)) {
        if (editing) {
            DeskButton(stringResource(R.string.code_save), {
                val all = job.files + drafts.filterKeys { it in job.files }
                val why = editProblem(AppBundle(all))
                val refused = job.handEditRefusal()
                when {
                    why != null -> problem = why
                    all == job.files -> onClose()
                    refused != null -> problem = refused // The screen and the draft stay.
                    else -> { onClose(); actions.editApp(all, note) }
                }
            }, look = Look.MAIN, icon = R.drawable.ic_check)
            DeskButton(stringResource(R.string.code_discard), { drafts = emptyMap(); problem = null; editing = false })
        } else {
            DeskButton(stringResource(R.string.code_copy), { (context.getSystemService(ClipboardManager::class.java)).setPrimaryClip(ClipData.newPlainText(tab, now)) }, icon = R.drawable.ic_paste)
            DeskButton(stringResource(R.string.code_edit), { editing = true }, look = Look.MAIN, icon = R.drawable.ic_edit)
            DeskButton(stringResource(R.string.export_zip), actions::exportZip, icon = R.drawable.ic_share)
        }
    }
}
