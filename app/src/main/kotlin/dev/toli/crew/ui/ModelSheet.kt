package dev.toli.crew.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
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
import dev.toli.core.model.USD_TO_INR
import dev.toli.core.model.spendIn
import dev.toli.crew.R
import dev.toli.crew.model.Brain
import dev.toli.crew.model.BrainStore
import dev.toli.crew.model.spendFile
import kotlinx.coroutines.launch

/**
 * [waiting] means a request is written and only a model is missing: once one is ready the sheet offers to build it.
 * [localModelMb] is the size of the download this phone would make, when the app knows it.
 */
@Composable
fun ModelSheet(brain: BrainUi, lender: String?, localModelMb: Int?, waiting: Boolean, actions: CrewActions, onBuild: () -> Unit, onClose: () -> Unit) = Sheet(onClose) {
    Head(stringResource(R.string.model_title))
    Say(stringResource(R.string.model_about))
    if (brain is BrainUi.Failed) { Badge(stringResource(R.string.problem), Face.PROBLEM); Say(stringResource(R.string.model_failed, said(brain.why)), Type.strong) }
    if (brain is BrainUi.Ready) {
        Line(Face.DONE) { Say(stringResource(R.string.model_in_use, brainWords(brain).orEmpty()), Type.strong) }
        if (waiting) DeskButton(stringResource(R.string.build_it), onBuild, Modifier.fillMaxWidth(), Look.MAIN)
    }

    Rule()
    Choice(stringResource(R.string.model_phone), if (localModelMb != null) stringResource(R.string.model_phone_about_size, number((localModelMb / 100) / 10.0)) else stringResource(R.string.model_phone_about)) {
        when {
            brain is BrainUi.Downloading -> {
                Bar(brain.part, brainWords(brain).orEmpty(), paused = brain.paused)
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Space.m), Alignment.CenterVertically) {
                    Say(stringResource(R.string.model_mb, brain.doneMb, brain.totalMb), Type.label.copy(color = Ink.ink), Modifier.weight(1f))
                    if (brain.paused) DeskButton(stringResource(R.string.resume), actions::downloadLocalModel, icon = R.drawable.ic_download)
                    else DeskButton(stringResource(R.string.pause), actions::pauseDownload, icon = R.drawable.ic_pause)
                }
            }
            brain is BrainUi.Loading -> Line(Face.WORK) { Say(stringResource(R.string.model_loading, brain.name)) }
            brain is BrainUi.Ready && brain.local && brain.borrowedFrom == null -> {}
            // With another model in use this phone may already hold the file, and only the controller knows.
            brain is BrainUi.Ready -> {
                DeskButton(stringResource(R.string.model_phone_use), actions::useLocalModel)
                DeskButton(stringResource(R.string.model_import), actions::importLocalModel)
            }
            else -> {
                DeskButton(stringResource(R.string.model_phone_get), actions::downloadLocalModel, icon = R.drawable.ic_download)
                DeskButton(stringResource(R.string.model_import), actions::importLocalModel) // no venue Wi-Fi and no adb copy needed
            }
        }
    }

    Rule()
    Choice(stringResource(R.string.model_cloud_title), stringResource(R.string.model_cloud_about)) { CloudForm(actions); CheapModel(actions); SpendLimit(actions) }

    // A phone with its own model has no reason to borrow one.
    if (lender != null && brain !is BrainUi.Ready) {
        Rule()
        Choice(stringResource(R.string.model_borrow, lender), stringResource(R.string.model_borrow_about)) {
            DeskButton(stringResource(if (waiting) R.string.model_borrow_build else R.string.model_borrow_ok), if (waiting) onBuild else onClose)
        }
    }
}

@Composable
fun Rule() = HorizontalDivider(thickness = Edge.line, color = Ink.ink)

@Composable
private fun Choice(title: String, about: String, content: @Composable () -> Unit) = Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(Space.s)) {
    Say(title, Type.strong)
    Say(about, Type.small)
    content()
}

@Composable
private fun CloudForm(actions: CrewActions) {
    var open by rememberSaveable { mutableStateOf(false) }
    if (!open) return DeskButton(stringResource(R.string.model_cloud_open), { open = true })
    var address by rememberSaveable { mutableStateOf("") }
    var model by rememberSaveable { mutableStateOf("") }
    var key by remember { mutableStateOf("") } // never in saved state, which Android may write to disk
    val clipboard = LocalClipboard.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val safe = address.trim().let { it.startsWith("https://") || it.startsWith("http://localhost") || it.startsWith("http://127.0.0.1") }
    val next = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next)

    LabelledField(address, { address = it }, stringResource(R.string.cloud_address), hint = "https://", keyboard = next,
        help = if (address.length > 8 && !safe) stringResource(R.string.cloud_address_bad) else null)
    LabelledField(model, { model = it }, stringResource(R.string.cloud_model), keyboard = next)
    LabelledField(key, { key = it }, stringResource(R.string.cloud_key), secret = true,
        keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done), help = stringResource(R.string.cloud_key_safe)) {
        IcoButton(R.drawable.ic_paste, stringResource(R.string.paste_key), {
            scope.launch { clipboard.getClipEntry()?.clipData?.let { if (it.itemCount > 0) key = it.getItemAt(0).coerceToText(context).toString().trim() } }
        })
    }
    DeskButton(stringResource(R.string.cloud_use), { actions.setCloudModel(address.trim(), model.trim(), key.trim()) }, Modifier.fillMaxWidth(), Look.MAIN,
        enabled = safe && model.isNotBlank() && key.isNotBlank())
}

/** An optional second model on the same address and key. Saving connects a cloud model in use again. */
@Composable
private fun CheapModel(actions: CrewActions) {
    val context = LocalContext.current
    var model by rememberSaveable { mutableStateOf(BrainStore(context).cheapModel) }
    LabelledField(model, { model = it }, stringResource(R.string.cheap_model), help = stringResource(R.string.cheap_model_about),
        keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done))
    DeskButton(stringResource(R.string.cheap_model_save), { actions.setCheapModel(model.trim()) }, Modifier.fillMaxWidth())
}

/** What the cloud model has spent and may cost before Toli stops using it. Saving connects a cloud model in use again, so the new limit counts at once. */
@Composable
private fun SpendLimit(actions: CrewActions) {
    val context = LocalContext.current
    val store = remember { BrainStore(context) }
    val spent = remember { spendIn(spendFile(context), store.spendCapUsd) }
    Say(stringResource(R.string.spent_so_far, number(cents(spent.usd)), number(spent.capUsd), rupees(spent.usd * USD_TO_INR)), Type.strong)
    if (spent.estimated) Say(stringResource(R.string.spent_guessed), Type.small)
    var limit by rememberSaveable { mutableStateOf(number(store.spendCapUsd)) }
    val usd = limit.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }
    LabelledField(limit, { limit = it }, stringResource(R.string.spend_limit), keyboard = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
        help = if (usd == null) stringResource(R.string.spend_limit_bad) else stringResource(R.string.spend_limit_about))
    DeskButton(stringResource(R.string.spend_limit_save), {
        store.spendCapUsd = usd ?: return@DeskButton
        if (store.brain == Brain.CLOUD && store.baseUrl.isNotBlank()) actions.setCloudModel(store.baseUrl, store.modelName, "") // a blank key keeps the saved one
    }, Modifier.fillMaxWidth(), enabled = usd != null)
}

val BrainUi.Downloading.part get() = if (totalMb > 0) (doneMb.toFloat() / totalMb).coerceIn(0f, 1f) else 0f

/** The state of the model in one line; null when none was chosen. */
@Composable
fun brainWords(brain: BrainUi): String? = when (brain) {
    BrainUi.None -> null
    is BrainUi.Ready -> when {
        brain.borrowedFrom != null -> stringResource(R.string.model_borrowed, brain.name.removeSuffix(" on this phone"), brain.borrowedFrom)
        brain.local -> stringResource(R.string.model_local, brain.name)
        else -> stringResource(R.string.model_cloud, brain.name)
    }
    is BrainUi.Downloading -> stringResource(if (brain.paused) R.string.model_paused else R.string.model_downloading, brain.name, (brain.part * 100).toInt())
    is BrainUi.Loading -> stringResource(R.string.model_loading, brain.name)
    is BrainUi.Failed -> stringResource(R.string.model_failed, said(brain.why))
}
