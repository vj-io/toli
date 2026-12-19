package dev.toli.crew.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.toli.core.prove.A11y
import dev.toli.core.prove.A11yProblem
import dev.toli.core.prove.fixRequest
import dev.toli.crew.R

private const val SHOWN = 8

/** The four accessibility rules on the app's first screen, in plain words. "Fix these" sends a change request through the usual change path. */
@Composable
fun A11yTile(a: A11y, onFix: (String) -> Unit, modifier: Modifier) = Tile(modifier.fillMaxWidth()) {
    val n = a.problems.size
    if (n == 0) Badge(stringResource(R.string.a11y_none), Face.FIXED) else Badge(pluralStringResource(R.plurals.a11y_problems, n, n), Face.WAIT)
    Say(pluralStringResource(R.plurals.a11y_about, a.checked, a.checked), Type.small)
    a.problems.take(SHOWN).forEach { Say(words(it), Type.strong) }
    if (n > SHOWN) Say(pluralStringResource(R.plurals.a11y_more, n - SHOWN, n - SHOWN))
    if (a.unmeasured > 0) Say(pluralStringResource(R.plurals.a11y_unmeasured, a.unmeasured, a.unmeasured), Type.small)
    fixRequest(a.problems)?.let { ask -> DeskButton(stringResource(R.string.a11y_fix), { onFix(ask) }, Modifier.fillMaxWidth(), icon = R.drawable.ic_edit) }
}

@Composable
private fun words(p: A11yProblem): String = when (p.rule) {
    "size" -> stringResource(R.string.a11y_size, p.target, number(p.got), number(p.need))
    "text" -> stringResource(R.string.a11y_text, p.target, number(p.got), number(p.need))
    "contrast" -> stringResource(R.string.a11y_contrast, p.target, number(p.got), number(p.need))
    else -> stringResource(R.string.a11y_name, p.target)
}
