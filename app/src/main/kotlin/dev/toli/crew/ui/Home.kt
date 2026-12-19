package dev.toli.crew.ui

import android.content.Context
import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dev.toli.core.NodeId
import dev.toli.crew.R
import dev.toli.crew.link.Hint

/** Example requests: what the row says, and the full request it puts into the field. */
private val examples = listOf(
    R.string.example_split to R.string.example_split_full,
    R.string.example_fees to R.string.example_fees_full,
    R.string.example_water to R.string.example_water_full,
    R.string.example_udhaar to R.string.example_udhaar_full,
    R.string.example_tuition to R.string.example_tuition_full,
    R.string.example_doodh to R.string.example_doodh_full,
    R.string.example_daybook to R.string.example_daybook_full,
)

internal const val MAX_REQUEST = 2_000

@Composable
fun HomeScreen(
    crew: Crew, history: List<JobRow>, voice: VoiceUi, draft: MutableState<String>, ring: Ring, actions: CrewActions,
    onAsk: () -> Unit, onModel: () -> Unit, onRules: () -> Unit, onGithub: () -> Unit, onPhone: (NodeId) -> Unit, onAdd: () -> Unit, photo: PhotoUi = PhotoUi(),
    webView: String? = null, hints: List<Hint> = emptyList(),
) {
    val side = Modifier.padding(horizontal = Space.l)
    TwoPane(gap = Space.l, last = true, start = {
        Head(stringResource(R.string.home_question), side.padding(top = Space.xl), Type.hero)
        // Every job would be refused, so this comes before the request.
        webView?.let { Line(Face.PROBLEM, side) { Say(said(it), Type.strong) } }
        if (history.all { it.example }) Say(stringResource(R.string.home_about), modifier = side)
        Column(side, Arrangement.spacedBy(Space.s)) {
            RequestTile(draft, voice, photo, ring, actions, onAsk)
            BrainLine(crew.brain, onModel)
            DeskButton(stringResource(R.string.rules_title), onRules, Modifier.fillMaxWidth(), icon = R.drawable.ic_edit)
            DeskButton(stringResource(R.string.github_title), onGithub, Modifier.fillMaxWidth(), icon = R.drawable.ic_share)
        }
        BeforeLongJob(hints, side)
        Column(side, Arrangement.spacedBy(Space.s)) {
            Say(stringResource(R.string.home_try), Type.small)
            Rows(examples) { (row, full) -> ExampleRow(row, full) { draft.value = it } }
        }
    }, end = {
        CrewWire(crew.phones, crew.lead, null, emptyList(), 0, onPhone, onAdd = onAdd)
        if (history.isNotEmpty()) Column(side, Arrangement.spacedBy(Space.s)) {
            Head(stringResource(R.string.home_apps), Modifier.padding(top = Space.s))
            Rows(history) { job -> key(job.id) { JobLine(job) { actions.openJob(job.id) } } }
        }
    })
}

/** The phone maker's battery settings, for jobs that go on with the screen off. A row hides once it is tapped. */
@Composable
private fun BeforeLongJob(hints: List<Hint>, modifier: Modifier) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("toli_brain", Context.MODE_PRIVATE) }
    var done by remember { mutableStateOf(prefs.getStringSet("hints_done", null).orEmpty().toSet()) }
    val left = hints.filter { it.key !in done }
    if (left.isEmpty()) return
    Column(modifier, Arrangement.spacedBy(Space.s)) {
        Say(stringResource(R.string.hints_title), Type.small)
        Rows(left) { hint ->
            Column(Modifier.fillMaxWidth().tap(stringResource(R.string.open)) {
                runCatching { context.startActivity(hint.intent) }
                done = done + hint.key
                prefs.edit().putStringSet("hints_done", done).apply()
            }.padding(horizontal = Space.l, vertical = Space.m), Arrangement.spacedBy(Space.xs)) {
                Say(hint.title, Type.strong)
                Say(hint.why, Type.small)
            }
        }
    }
}

/** A list inside one tile, ruled like a form. */
@Composable
private fun <T> Rows(all: List<T>, row: @Composable (T) -> Unit) = Tile(Modifier.fillMaxWidth(), pad = PaddingValues(0.dp)) {
    Column { all.forEachIndexed { i, it -> if (i > 0) HorizontalDivider(thickness = Edge.line, color = Ink.ink); row(it) } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RequestTile(draft: MutableState<String>, voice: VoiceUi, photo: PhotoUi, ring: Ring, actions: CrewActions, onAsk: () -> Unit) {
    val question = stringResource(R.string.home_question)
    val bring = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    val keyboard = WindowInsets.isImeVisible
    // The button sits in the same tile as the text, so the whole tile has to clear the keyboard.
    LaunchedEffect(focused, keyboard) { if (focused) bring.bringIntoView() }

    var beforeVoice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(voice.heard) { beforeVoice?.let { if (voice.heard.isNotBlank()) draft.value = "$it ${voice.heard}".trim().take(MAX_REQUEST) } }
    val hindi = LocalConfiguration.current.locales[0].language == "hi"

    Tile(Modifier.bringIntoViewRequester(bring).fillMaxWidth().border(BorderStroke(if (focused) Edge.heavy else Edge.line, Ink.ink), Shapes.tile), pad = PaddingValues(0.dp)) {
        BasicTextField(
            draft.value, { draft.value = it.take(MAX_REQUEST) },
            Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.semantics { contentDescription = question }.padding(start = Space.l, end = Space.l, top = Space.l),
            textStyle = Type.body.fit(draft.value), cursorBrush = SolidColor(Ink.ink), minLines = 3, maxLines = 8,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        ) { field -> Hinted(draft.value.isEmpty(), stringResource(if (voice.listening) R.string.voice_speak else R.string.home_hint), field) }
        Row(Modifier.fillMaxWidth().padding(start = Space.s, end = Space.s, bottom = Space.s), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            if (voice.listening) DeskButton(stringResource(R.string.voice_stop), actions::stopListening, Modifier.weight(1f, fill = false).padding(end = Space.s), icon = R.drawable.ic_stop)
            else Row {
                IcoButton(R.drawable.ic_mic, stringResource(R.string.voice_start), { beforeVoice = draft.value; actions.listen(if (hindi) "hi-IN" else "en-IN") })
                if (!photo.reading) IcoButton(R.drawable.ic_camera, stringResource(R.string.photo_start), { actions.readPhoto(if (hindi) "hi" else "en") })
            }
            DeskButton(stringResource(R.string.build_it), onAsk, look = Look.MAIN, enabled = draft.value.isNotBlank(), ring = ring)
        }
    }
    if (voice.listening) {
        val inHindi = voice.lang.startsWith("hi")
        Row(horizontalArrangement = Arrangement.spacedBy(Space.m), verticalAlignment = Alignment.CenterVertically) {
            Badge(stringResource(if (inHindi) R.string.voice_in_hindi else R.string.voice_in_english), Face.WORK, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            DeskButton(stringResource(if (inHindi) R.string.voice_use_english else R.string.voice_use_hindi), { actions.listen(if (inHindi) "en-IN" else "hi-IN") })
        }
    } else voice.error?.let { Say(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
    if (photo.reading) Badge(stringResource(R.string.photo_reading), Face.WORK, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

/** Which model writes the code. Nothing is shown before one is chosen: the first "Build it" asks. */
@Composable
private fun BrainLine(brain: BrainUi, onModel: () -> Unit) {
    val words = brainWords(brain) ?: return
    if (brain is BrainUi.Failed) Badge(stringResource(R.string.problem), Face.PROBLEM, Modifier.padding(top = Space.s))
    Row(Modifier.fillMaxWidth().heightIn(min = Space.touch).tap(stringResource(R.string.model_title), shape = Shapes.chip, onClick = onModel), Arrangement.spacedBy(Space.m), Alignment.CenterVertically) {
        Say(words, Type.small.copy(color = Ink.ink), Modifier.weight(1f))
        Say(stringResource(R.string.change), Type.strong)
    }
    if (brain is BrainUi.Downloading) Bar(brain.part, words, paused = brain.paused)
}

@Composable
private fun ExampleRow(@StringRes row: Int, @StringRes full: Int, onPick: (String) -> Unit) {
    val request = stringResource(full)
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).tap(stringResource(R.string.example_use)) { onPick(request) }.padding(horizontal = Space.l, vertical = Space.s), Arrangement.spacedBy(Space.m), Alignment.CenterVertically) {
        Say(stringResource(row), Type.strong, Modifier.weight(1f))
        Ico(R.drawable.ic_fill, size = 20.dp)
    }
}

@Composable
private fun JobLine(job: JobRow, onOpen: () -> Unit) = Column(Modifier.fillMaxWidth().tap(stringResource(R.string.open), onClick = onOpen).padding(horizontal = Space.l, vertical = Space.m), Arrangement.spacedBy(Space.s)) {
    Say(job.title, Type.strong, maxLines = 2)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.m), verticalArrangement = Arrangement.spacedBy(Space.xs), itemVerticalAlignment = Alignment.CenterVertically) {
        if (job.example) Badge(stringResource(R.string.example), Face.WAIT)
        Badge(
            stringResource(phaseWord(job.phase)) + if (job.phase.ended && job.of > 0) " ${job.passed}/${job.of}" else "",
            when (job.phase) { Phase.DONE -> Face.FIXED; Phase.STOPPED -> Face.PROBLEM; else -> Face.WORK },
        )
        Say(DateUtils.getRelativeTimeSpanString(job.at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString(), Type.small)
    }
}
