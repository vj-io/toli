package dev.toli.crew.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import dev.toli.crew.R
import kotlinx.coroutines.launch

/**
 * [waiting] means a request is written and only a model is missing: once one is ready the sheet offers to build it.
 * [localModelMb] is the size of the download this phone would make, when the app knows it.
 */
@Composable
fun ModelSheet(brain: BrainUi, lender: String?, localModelMb: Int?, waiting: Boolean, actions: CrewActions, onBuild: () -> Unit, onClose: () -> Unit) = Sheet(onClose) {
    Head(stringResource(R.string.model_title))
    Text(stringResource(R.string.model_about), style = Type.bodyText)
    if (brain is BrainUi.Failed) Text(stringResource(R.string.model_failed, brain.why), style = Type.strong)
    if (brain is BrainUi.Ready) {
        Marked(Mark.DONE) { Text(stringResource(R.string.model_in_use, brainName(brain)), style = Type.strong) }
        if (waiting) WorkButton(stringResource(R.string.build_it), onBuild, Modifier.fillMaxWidth())
    }

    HorizontalDivider(color = Ink.line)
    Choice(stringResource(R.string.model_phone), if (localModelMb != null) stringResource(R.string.model_phone_about_size, number((localModelMb / 100) / 10.0)) else stringResource(R.string.model_phone_about)) {
        when {
            brain is BrainUi.Downloading -> {
                Progress(brain)
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                    Text(stringResource(R.string.model_mb, brain.doneMb, brain.totalMb), style = Type.data, color = Ink.text)
                    if (brain.paused) LineButton(stringResource(R.string.resume), actions::downloadLocalModel, icon = R.drawable.ic_download)
                    else LineButton(stringResource(R.string.pause), actions::pauseDownload, icon = R.drawable.ic_pause)
                }
            }
            brain is BrainUi.Loading -> Marked(Mark.WORKING) { Text(stringResource(R.string.model_loading, brain.name), style = Type.bodyText) }
            brain is BrainUi.Ready && brain.local && brain.borrowedFrom == null -> {}
            // With another model in use this phone may already hold the file, and only the controller knows.
            brain is BrainUi.Ready -> LineButton(stringResource(R.string.model_phone_use), actions::useLocalModel)
            else -> LineButton(stringResource(R.string.model_phone_get), actions::downloadLocalModel, icon = R.drawable.ic_download)
        }
    }

    HorizontalDivider(color = Ink.line)
    Choice(stringResource(R.string.model_cloud_title), stringResource(R.string.model_cloud_about)) { CloudForm(actions) }

    // A phone with its own model has no reason to borrow one.
    if (lender != null && (brain !is BrainUi.Ready)) {
        HorizontalDivider(color = Ink.line)
        Choice(stringResource(R.string.model_borrow, lender), stringResource(R.string.model_borrow_about)) {
            LineButton(stringResource(if (waiting) R.string.model_borrow_build else R.string.model_borrow_ok), if (waiting) onBuild else onClose)
        }
    }
}

@Composable
private fun Choice(title: String, about: String, content: @Composable () -> Unit) = Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(Space.s)) {
    Text(title, style = Type.strong)
    Text(about, style = Type.bodyText, color = Ink.muted)
    content()
}

@Composable
private fun CloudForm(actions: CrewActions) {
    var open by rememberSaveable { mutableStateOf(false) }
    if (!open) return LineButton(stringResource(R.string.model_cloud_open), { open = true })
    var address by rememberSaveable { mutableStateOf("") }
    var model by rememberSaveable { mutableStateOf("") }
    var key by remember { mutableStateOf("") } // never in saved state, which Android may write to disk
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val safe = address.trim().let { it.startsWith("https://") || it.startsWith("http://localhost") || it.startsWith("http://127.0.0.1") }
    val next = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next)

    Field(address, { address = it }, stringResource(R.string.cloud_address), hint = "https://", keyboard = next,
        help = if (address.length > 8 && !safe) stringResource(R.string.cloud_address_bad) else null)
    Field(model, { model = it }, stringResource(R.string.cloud_model), keyboard = next)
    Field(key, { key = it }, stringResource(R.string.cloud_key), secret = true,
        keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done), help = stringResource(R.string.cloud_key_safe)) {
        IcoButton(R.drawable.ic_paste, stringResource(R.string.paste_key), {
            scope.launch { clipboard.getClipEntry()?.clipData?.let { if (it.itemCount > 0) key = it.getItemAt(0).coerceToText(context).toString().trim() } }
        })
    }
    WorkButton(stringResource(R.string.cloud_use), { actions.setCloudModel(address.trim(), model.trim(), key.trim()) }, Modifier.fillMaxWidth(),
        enabled = safe && model.isNotBlank() && key.isNotBlank())
}
