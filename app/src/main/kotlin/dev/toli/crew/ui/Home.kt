package dev.toli.crew.ui

import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.toli.crew.R

/** Example requests: what the row says, and the full request it puts into the field. */
private val examples = listOf(
    R.string.example_split to R.string.example_split_full,
    R.string.example_fees to R.string.example_fees_full,
    R.string.example_water to R.string.example_water_full,
)

private const val MAX_REQUEST = 2_000

@Composable
fun HomeScreen(
    phones: List<PhoneUi>, lead: String?, brain: BrainUi, history: List<JobRow>, voice: VoiceUi, draft: MutableState<String>, actions: CrewActions,
    onAsk: () -> Unit, onModel: () -> Unit, onPhones: () -> Unit, onAdd: () -> Unit,
) = TwoPane(
    Modifier.fillMaxSize(),
    start = {
        item("ask") {
            Column(Modifier.padding(horizontal = Space.m).padding(top = Space.l), Arrangement.spacedBy(Space.m)) {
                Head(stringResource(R.string.home_question), style = Type.display)
                RequestBox(draft, voice, actions, onAsk)
                BrainLine(brain, onModel)
            }
        }
        item("examples") {
            Column(Modifier.padding(horizontal = Space.m).padding(top = Space.s, bottom = Space.l)) {
                Text(stringResource(R.string.home_try), style = Type.small, modifier = Modifier.padding(bottom = Space.xs))
                examples.forEach { (row, full) -> ExampleRow(row, full) { draft.value = it } }
            }
        }
    },
    end = {
        item("crew") { CrewLine(phones, lead, null, emptyList(), 0, onPhones, onAdd = onAdd) }
        if (history.isNotEmpty()) item("apps") {
            Head(stringResource(R.string.home_apps), Modifier.padding(start = Space.m, end = Space.m, top = Space.l, bottom = Space.s))
        }
        items(history, key = { it.id }) { JobLine(it) { actions.openJob(it.id) } }
    },
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RequestBox(draft: MutableState<String>, voice: VoiceUi, actions: CrewActions, onAsk: () -> Unit) {
    val question = stringResource(R.string.home_question)
    val bring = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    val keyboard = WindowInsets.isImeVisible
    // The button sits in the same box as the text, so the whole box has to clear the keyboard.
    LaunchedEffect(focused, keyboard) { if (focused) bring.bringIntoView() }

    var beforeVoice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(voice.heard) { beforeVoice?.let { if (voice.heard.isNotBlank()) draft.value = "$it ${voice.heard}".trim() } }
    val hindi = LocalConfiguration.current.locales[0].language == "hi"

    Column(
        Modifier.bringIntoViewRequester(bring).fillMaxWidth().background(Ink.panel, Shapes.panel)
            .border(if (focused || voice.listening) BorderStroke(2.dp, Ink.work) else BorderStroke(1.dp, Ink.muted), Shapes.panel)
    ) {
        BasicTextField(
            draft.value, { draft.value = it.take(MAX_REQUEST) },
            Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.semantics { contentDescription = question }.padding(Space.m),
            textStyle = Type.bodyText, cursorBrush = SolidColor(Ink.work), minLines = 3, maxLines = 8,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        ) { field ->
            if (draft.value.isEmpty()) Text(stringResource(if (voice.listening) R.string.voice_speak else R.string.home_hint), style = Type.bodyText, color = Ink.muted)
            field()
        }
        Row(Modifier.fillMaxWidth().padding(Space.s), Arrangement.spacedBy(Space.s), Alignment.CenterVertically) {
            if (voice.listening) LineButton(stringResource(R.string.voice_stop), actions::stopListening, icon = R.drawable.ic_stop)
            else IcoButton(R.drawable.ic_mic, stringResource(R.string.voice_start), { beforeVoice = draft.value; actions.listen(if (hindi) "hi-IN" else "en-IN") })
            Text("", Modifier.weight(1f))
            WorkButton(stringResource(R.string.build_it), onAsk, enabled = draft.value.isNotBlank())
        }
    }
    if (voice.listening) {
        val inHindi = voice.lang.startsWith("hi")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(if (inHindi) R.string.voice_in_hindi else R.string.voice_in_english), Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, style = Type.small, color = Ink.work)
            QuietButton(stringResource(if (inHindi) R.string.voice_use_english else R.string.voice_use_hindi), { actions.listen(if (inHindi) "en-IN" else "hi-IN") })
        }
    } else voice.error?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = Type.bodyText) }
}

/** Which model writes the code. Nothing is shown before one is chosen: the first "Build it" asks. */
@Composable
private fun BrainLine(brain: BrainUi, onModel: () -> Unit) {
    val words = when (brain) {
        BrainUi.None -> return
        is BrainUi.Ready -> brainName(brain)
        is BrainUi.Downloading -> stringResource(if (brain.paused) R.string.model_paused else R.string.model_downloading, brain.name, brain.percent)
        is BrainUi.Loading -> stringResource(R.string.model_loading, brain.name)
        is BrainUi.Failed -> stringResource(R.string.model_failed, brain.why)
    }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = Space.touch).clickable(onClick = onModel), Arrangement.spacedBy(Space.s), Alignment.CenterVertically) {
            Text(words, Modifier.weight(1f), style = Type.small, color = if (brain is BrainUi.Failed) Ink.text else Ink.muted)
            Text(stringResource(R.string.change), style = Type.strong, color = Ink.work)
        }
        if (brain is BrainUi.Downloading) Progress(brain)
    }
}

val BrainUi.Downloading.percent get() = if (totalMb > 0) (doneMb * 100L / totalMb).toInt().coerceIn(0, 100) else 0

@Composable
fun brainName(b: BrainUi.Ready): String = when {
    b.borrowedFrom != null -> stringResource(R.string.model_borrowed, b.name, b.borrowedFrom)
    b.local -> stringResource(R.string.model_local, b.name)
    else -> stringResource(R.string.model_cloud, b.name)
}

@Composable
fun Progress(b: BrainUi.Downloading) =
    LinearProgressIndicator({ b.percent / 100f }, Modifier.fillMaxWidth(), color = if (b.paused) Ink.muted else Ink.work, trackColor = Ink.panelHigh, drawStopIndicator = {})

@Composable
private fun ExampleRow(@StringRes row: Int, @StringRes full: Int, onPick: (String) -> Unit) {
    val request = stringResource(full)
    HorizontalDivider(color = Ink.lineFaint)
    Row(Modifier.fillMaxWidth().heightIn(min = Space.touch).clickable(onClickLabel = stringResource(R.string.example_use)) { onPick(request) }, Arrangement.spacedBy(Space.m), Alignment.CenterVertically) {
        Text(stringResource(row), Modifier.weight(1f).padding(vertical = Space.xs), style = Type.bodyText)
        Ico(R.drawable.ic_fill, tint = Ink.muted, size = 20.dp)
    }
}

@Composable
private fun JobLine(job: JobRow, onOpen: () -> Unit) = Column(Modifier.clickable(onClick = onOpen).padding(horizontal = Space.m)) {
    HorizontalDivider(color = Ink.lineFaint)
    Text(job.title, Modifier.padding(top = Space.s), style = Type.strong, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Row(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 10.dp), Arrangement.spacedBy(Space.s), Alignment.CenterVertically) {
        MarkIcon(if (job.phase == Phase.DONE) Mark.PASS else if (job.phase == Phase.STOPPED) Mark.FAIL else Mark.WORKING)
        Text(
            when {
                job.phase == Phase.DONE -> passedWords(job.passed, job.of)
                job.phase == Phase.STOPPED && job.of > 0 -> stringResource(R.string.not_proven_count, job.passed, job.of)
                else -> stringResource(phaseWord(job.phase))
            },
            Modifier.weight(1f), style = Type.small, color = if (job.phase.ended) Ink.text else Ink.work,
        )
        Text(DateUtils.getRelativeTimeSpanString(job.at, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString(), style = Type.small)
    }
}
