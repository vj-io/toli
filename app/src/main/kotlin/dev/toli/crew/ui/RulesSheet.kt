package dev.toli.crew.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import dev.toli.core.job.MAX_RULES
import dev.toli.crew.R

/** Rules that travel with every build, change and retry. They are saved when the sheet goes away, however it is closed. */
@Composable
fun RulesSheet(saved: String, actions: CrewActions, onClose: () -> Unit) = Sheet(onClose) {
    var text by rememberSaveable { mutableStateOf(saved) }
    val latest by rememberUpdatedState(text)
    DisposableEffect(Unit) { onDispose { if (cleanRules(latest) != saved) actions.setRules(latest) } }
    Head(stringResource(R.string.rules_title))
    Say(stringResource(R.string.rules_about))
    LabelledField(text, { text = it.take(MAX_RULES) }, stringResource(R.string.rules_label), hint = stringResource(R.string.rules_hint), lines = 4, help = stringResource(R.string.rules_count, text.length, MAX_RULES))
}
