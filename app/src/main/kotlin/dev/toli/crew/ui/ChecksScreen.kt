package dev.toli.crew.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.input.TextFieldValue
import dev.toli.core.agent.CheckEdit
import dev.toli.core.job.checksJson
import dev.toli.crew.R

/** The checks the open job's app is tested against: each with its steps in plain words, to remove, add to in plain words, or edit all at once as JSON. */
@Composable
fun ChecksScreen(job: JobUi, actions: CrewActions, onClose: () -> Unit) = Column(Modifier.fillMaxSize()) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var json by rememberSaveable { mutableStateOf("") }
    var add by rememberSaveable { mutableStateOf("") }
    var reasons by remember { mutableStateOf<List<String>>(emptyList()) }
    TopRow(onClose, label = stringResource(R.string.back), title = stringResource(R.string.checks_title))
    if (editing) {
        var field by remember { mutableStateOf(TextFieldValue(json)) }
        Box(Modifier.weight(1f).fillMaxWidth().padding(Space.l).background(Ink.tile, Shapes.button).border(Edge.line, Ink.ink, Shapes.button)) {
            CodeField(field, { field = it; json = it.text; reasons = emptyList() }, stringResource(R.string.checks_json_label), Modifier.fillMaxSize())
        }
        // Every reason, each in the language of the screen.
        Column(Modifier.padding(horizontal = Space.l), Arrangement.spacedBy(Space.xs)) { reasons.forEach { Say(said(it), Type.strong) } }
        FlowRow(Modifier.fillMaxWidth().padding(Space.l).clearOfBar(), Arrangement.spacedBy(Space.s), Arrangement.spacedBy(Space.s)) {
            DeskButton(stringResource(R.string.code_save), {
                when (val edit = editChecks(json)) {
                    is CheckEdit.Refused -> reasons = edit.reasons
                    is CheckEdit.Ok -> when (val no = job.handEditRefusal(checks = true)) {
                        null -> { onClose(); actions.setChecksJson(json) }
                        else -> reasons = listOf(no) // The screen and the text stay.
                    }
                }
            }, look = Look.MAIN, icon = R.drawable.ic_check)
            DeskButton(stringResource(R.string.code_discard), { reasons = emptyList(); editing = false })
        }
    } else Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(Space.l).clearOfBar(), Arrangement.spacedBy(Space.m)) {
        Say(stringResource(R.string.checks_about))
        // A stopped job whose last request was never built: the crew finishes it first. While it works, Remove and Add stay as they were.
        val stuck = job.handEditRefusal(checks = true)?.takeIf { job.phase.ended }
        stuck?.let { Say(said(it), Type.strong) }
        job.checks.forEachIndexed { i, row ->
            Tile(Modifier.fillMaxWidth()) {
                Head(checkTitle(row.check.title), style = Type.strong)
                if (row.check.why.isNotEmpty()) Say(stringResource(R.string.check_why, row.check.why), Type.small)
                row.check.steps.forEachIndexed { n, s -> Say("${n + 1}. " + stepWords(s), Type.body) }
                // The engine keeps the last check: a job is never left with nothing to test.
                if (job.checks.size > 1) {
                    val name = stringResource(R.string.checks_remove_named, checkTitle(row.check.title))
                    DeskButton(stringResource(R.string.checks_remove), { actions.dropCheck(row.check.id, REMOVED_BY_YOU) }, Modifier.semantics { contentDescription = name }, Look.DANGER, enabled = stuck == null)
                }
            }
        }
        LabelledField(add, { add = it }, stringResource(R.string.checks_add_label), hint = stringResource(R.string.checks_add_hint), lines = 2)
        DeskButton(stringResource(R.string.checks_add_send), { onClose(); actions.addCheck(add) }, Modifier.fillMaxWidth(), Look.MAIN, R.drawable.ic_plus, enabled = add.isNotBlank() && stuck == null)
        DeskButton(stringResource(R.string.checks_json), { json = checksJson(job.ui, job.checks.map { it.check }); reasons = emptyList(); editing = true }, Modifier.fillMaxWidth(), icon = R.drawable.ic_edit)
    }
}
