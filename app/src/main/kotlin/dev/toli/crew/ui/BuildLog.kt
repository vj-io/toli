package dev.toli.crew.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import dev.toli.core.Hash
import dev.toli.core.NodeId
import dev.toli.core.job.LogEntry
import dev.toli.crew.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class Chain(val hashes: List<Hash>, val broken: Int?)

@Composable
fun LogScreen(log: List<LogEntry>, name: (NodeId) -> String, onClose: () -> Unit) = Column(Modifier.fillMaxSize()) {
    // Hashing a line means hashing the app inside it, so it happens off the main thread.
    val chain by produceState<Chain?>(null, log) { value = withContext(Dispatchers.Default) { Chain(log.map { it.hash }, brokenAt(log)) } }
    TopBar(onClose, stringResource(R.string.build_log))
    LazyColumn(contentPadding = PaddingValues(start = Space.m, end = Space.m, bottom = Space.xl), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        item("about") {
            val c = chain
            Text(
                when {
                    log.isEmpty() -> stringResource(R.string.log_empty)
                    c == null -> stringResource(R.string.log_checking)
                    c.broken != null -> stringResource(R.string.log_broken, c.broken + 1)
                    else -> pluralStringResource(R.plurals.log_whole, log.size, log.size)
                },
                style = Type.bodyText, color = Ink.muted,
            )
        }
        itemsIndexed(log, key = { i, _ -> i }) { i, e ->
            Column(Modifier.semantics(mergeDescendants = true) {}) {
                Text(logWords(e, name), style = Type.bodyText, maxLines = 6, overflow = TextOverflow.Ellipsis)
                Text("${clock(e.at)}  ${name(e.node)}  ${chain?.hashes?.getOrNull(i)?.let(::short) ?: ""}", style = Type.data)
            }
        }
    }
}
