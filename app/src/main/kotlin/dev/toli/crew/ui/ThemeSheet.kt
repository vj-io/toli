package dev.toli.crew.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.annotation.StringRes
import dev.toli.crew.R
import dev.toli.core.job.Theme as AppTheme

// The same six colours as the apps' base style (core BaseStyle.kt), so a swatch shows what the app will get.
private val accents = listOf(
    Triple("teal", 0xFF0F766E, R.string.accent_teal), Triple("blue", 0xFF1D4ED8, R.string.accent_blue), Triple("violet", 0xFF6D28D9, R.string.accent_violet),
    Triple("rose", 0xFFBE123C, R.string.accent_rose), Triple("orange", 0xFFC2410C, R.string.accent_orange), Triple("green", 0xFF15803D, R.string.accent_green),
)
private val modes = listOf("light" to R.string.mode_light, "dark" to R.string.mode_dark, "auto" to R.string.mode_auto)

/** The name of an accent in the language of the screen. An unknown id is shown as it came. */
@Composable
fun accentName(id: String): String = accents.firstOrNull { it.first == id }?.let { stringResource(it.third) } ?: id

/** How the app on the stage, the full-screen app, the shared file and the home-screen shortcut look. Every change is sent at once. */
@Composable
fun ThemeSheet(theme: AppTheme, actions: CrewActions, onClose: () -> Unit) = Sheet(onClose) {
    val now = theme.safe()
    Head(stringResource(R.string.theme_title))
    Say(stringResource(R.string.theme_colour), Type.label)
    FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(Space.s), Arrangement.spacedBy(Space.s)) {
        accents.forEach { (id, rgb, name) ->
            val on = now.accent == id
            val label = stringResource(name)
            Box(
                Modifier.size(Space.touch).background(Color(rgb), Shapes.pill).border(if (on) Edge.heavy else Edge.line, Ink.ink, Shapes.pill)
                    .semantics { contentDescription = label; selected = on }.tap(null, Role.RadioButton, Shapes.pill) { actions.setTheme(now.copy(accent = id)) },
                Alignment.Center,
            ) { if (on) Ico(R.drawable.ic_check, null, tint = Color.White) }
        }
    }
    Say(stringResource(R.string.theme_mode), Type.label)
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(Space.s)) {
        modes.forEach { (id, name) ->
            val on = now.mode == id
            DeskButton(stringResource(name), { actions.setTheme(now.copy(mode = id)) }, Modifier.weight(1f).semantics { selected = on }, if (on) Look.MAIN else Look.PLAIN, if (on) R.drawable.ic_check else null)
        }
    }
    Option(R.string.theme_large, now.large) { actions.setTheme(now.copy(large = it)) }
    Option(R.string.theme_square, now.square) { actions.setTheme(now.copy(square = it)) }
}

@Composable
private fun Option(@StringRes text: Int, on: Boolean, change: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = Space.touch).toggleable(on, role = Role.Switch, onValueChange = change), Arrangement.spacedBy(Space.m), Alignment.CenterVertically) {
        Say(stringResource(text), Type.strong, Modifier.weight(1f))
        Switch(
            on, null, colors = SwitchDefaults.colors(
                checkedThumbColor = Ink.ink, checkedTrackColor = Ink.fixed, checkedBorderColor = Ink.ink,
                uncheckedThumbColor = Ink.ink, uncheckedTrackColor = Ink.tile, uncheckedBorderColor = Ink.ink,
            ),
        )
    }
