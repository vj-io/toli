package dev.toli.crew.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.toli.core.NodeId
import dev.toli.core.crew.Doing
import dev.toli.core.job.Best
import dev.toli.crew.BuildConfig
import dev.toli.crew.R

/** Every phone of the crew in full, the one that was tapped first. */
@Composable
fun PhonesSheet(phones: List<PhoneUi>, first: NodeId?, onAdd: () -> Unit, onLeave: () -> Unit, onClose: () -> Unit, learned: Best? = null) = Sheet(onClose) {
    Head(stringResource(R.string.phones_title))
    learned?.let { Say(pluralStringResource(R.plurals.learned_line, it.races, it.races, said(it.strategy), it.wins, it.tried), Type.small) }
    phones.sortedBy { it.node != first }.forEach { p ->
        Rule()
        Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, Arrangement.spacedBy(2.dp)) {
            Say(if (p.isSelf) stringResource(R.string.name_this_phone, p.name) else p.name, Type.strong)
            if (p.roles.isNotEmpty()) Say(p.roles.map { stringResource(roleWord(it)) }.joinToString(". "))
            // The role score in shadow mode: it decides nothing, it only says what it sees. Alone there is nothing to choose.
            if (phones.size > 1) p.roles.forEach { r -> p.why[r]?.let { Say(stringResource(R.string.role_why, stringResource(roleWord(r)), stringResource(factorWord(it))), Type.small) } }
            if (BuildConfig.DEBUG && phones.size > 1) p.wouldBe?.let { w -> Say(stringResource(R.string.shadow_would, w.map { stringResource(roleWord(it)) }.ifEmpty { listOf(stringResource(R.string.doing_ready)) }.joinToString(". ")), Type.small) }
            (told(p)?.takeIf { it != Doing.READY && it != Doing.AWAY }?.let { stringResource(toldWord(it)) } ?: p.doing.takeIf { told(p) == null && it.isNotEmpty() })?.let { Say(it) }
            if (!p.isSelf) Say(linkWords(p) + if (p.moves > 0) ". " + pluralStringResource(R.plurals.path_moves, p.moves, p.moves) else "", Type.small)
            p.status?.let { Say(powerWords(it), Type.small); Say(it.model, Type.small) }
        }
    }
    DeskButton(stringResource(R.string.add_phone), onAdd, Modifier.fillMaxWidth().padding(top = Space.m), icon = R.drawable.ic_plus)
    if (phones.size > 1) DeskButton(stringResource(R.string.leave_crew), onLeave, Modifier.fillMaxWidth())
}
