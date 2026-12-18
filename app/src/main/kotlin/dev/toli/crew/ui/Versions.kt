package dev.toli.crew.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.toli.crew.R

private const val SHOWN_LINES = 300

/** Every main version of the open job: its tests, and what can be done with it. Comparing shows what changed since the version before. */
@Composable
fun VersionsSheet(job: JobUi, actions: CrewActions, onClose: () -> Unit) = Sheet(onClose) {
    var compare by rememberSaveable { mutableStateOf<Int?>(null) }
    Head(stringResource(R.string.versions_title))
    val newest = job.history.lastOrNull { it.version == job.version }?.n // after Try again or a restore, older rows can hold the same files
    val top = job.commits.keys.maxOrNull() ?: 0
    job.history.asReversed().forEach { row ->
        val now = row.n == newest
        val before = job.history.firstOrNull { it.n == row.n - 1 }
        Tile(Modifier.fillMaxWidth()) {
            Say(stringResource(R.string.version_n, row.n) + if (now) "  ·  " + stringResource(R.string.version_current) else "", Type.strong)
            if (row.note.isNotBlank()) Say(said(row.note))
            Say(
                listOfNotNull(
                    if (row.passed != null && row.of != null) stringResource(R.string.version_checks, row.passed, row.of) else stringResource(R.string.version_untested),
                    row.model.ifBlank { null }, day(row.at),
                    // A row below the newest one on GitHub that has no commit was left behind and is never sent.
                    job.commits[row.n]?.let { stringResource(R.string.version_commit, it.take(7)) }
                        ?: if (job.repo.isEmpty()) null else stringResource(if (row.n < top) R.string.version_not_sent else R.string.version_not_yet),
                ).joinToString("  ·  "),
                Type.label,
            )
            // Each button names its version, so a screen reader tells the rows apart.
            val open = stringResource(R.string.version_open_named, row.n)
            val comparing = stringResource(R.string.version_compare_named, row.n)
            val restore = stringResource(R.string.version_restore_named, row.n)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                DeskButton(stringResource(R.string.version_open), { actions.runApp(job.id, row.version) }, Modifier.semantics { contentDescription = open }, icon = R.drawable.ic_play)
                if (before != null) DeskButton(stringResource(R.string.version_compare), { compare = if (compare == row.n) null else row.n }, Modifier.semantics { contentDescription = comparing })
                // Not while the crew works, nor on a stopped job whose last request was never built: the engine would refuse it.
                if (row.version != job.version && job.changeable) DeskButton(stringResource(R.string.version_restore), { onClose(); actions.restore(row.version, row.n) }, Modifier.semantics { contentDescription = restore }, icon = R.drawable.ic_again)
            }
            if (compare == row.n && before != null) Compare(before.files, row.files)
        }
    }
}

/** Changed lines of each file that differs: `+` on lime, `-` on coral, ink text on both. */
@Composable
private fun Compare(old: Map<String, String>, new: Map<String, String>) {
    val diffs = remember(old, new) { versionDiff(old, new) }
    if (diffs.isEmpty()) return Say(stringResource(R.string.compare_same), Type.small)
    diffs.forEach { d ->
        Say(d.name + "  " + stringResource(R.string.diff_counts, d.added, d.removed), Type.strong, Modifier.padding(top = Space.s))
        val changed = d.lines.filter { it.kind != ' ' }
        Column(Modifier.fillMaxWidth()) {
            changed.take(SHOWN_LINES).forEach { l ->
                val tint = if (l.kind == '+') Ink.fixed else Ink.problem.copy(alpha = 0.45f)
                Say(l.kind + " " + l.text, Type.code.copy(color = Ink.ink, fontWeight = FontWeight.Normal), Modifier.fillMaxWidth().background(tint).padding(horizontal = 4.dp))
            }
        }
        if (changed.size > SHOWN_LINES) Say(stringResource(R.string.diff_more, changed.size - SHOWN_LINES), Type.small)
    }
}
