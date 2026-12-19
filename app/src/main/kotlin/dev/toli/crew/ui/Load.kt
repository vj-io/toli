package dev.toli.crew.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import dev.toli.core.NodeId
import dev.toli.core.job.JobEvent
import dev.toli.core.job.LogEntry
import dev.toli.crew.R
import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/** What this phone said about itself at one moment. Null: no reading. */
@Serializable
data class Reading(val thermal: Int? = null, val tempC: Float? = null, val pct: Int? = null, val charging: Boolean = false)

/**
 * What one job cost this phone, from a few cheap samples: the first, the last and a running peak and count. Stays on this phone;
 * it is not a log event, so the crew's wire format and old logs are untouched. Only what was measured is kept.
 */
@Serializable
data class LoadTrack(
    val n: Int = 0, val first: Reading? = null, val last: Reading? = null, val peakRssKb: Long = 0, val charged: Boolean = false,
    val cpu: Int = 0, val gpu: Int = 0, val cloud: Int = 0, val tps: Double? = null,
) {
    /** One more sample. [tps] is the model's own figure for its last call, kept as it is. */
    fun sample(r: Reading, rssKb: Long?, runs: Runs?, tps: Double?) = copy(
        n = n + 1, first = first ?: r, last = r, peakRssKb = maxOf(peakRssKb, rssKb ?: 0), charged = charged || r.charging,
        cpu = cpu + if (runs == Runs.CPU) 1 else 0, gpu = gpu + if (runs == Runs.GPU) 1 else 0, cloud = cloud + if (runs == Runs.CLOUD) 1 else 0,
        tps = tps ?: this.tps,
    )
}

/** An argument that is itself a string resource. */
class Word(@StringRes val res: Int)

/** One value on the card: a sentence with arguments, or a length of time. */
sealed interface Val {
    data class Say(@StringRes val res: Int, val args: List<Any> = emptyList()) : Val
    data class Time(val ms: Long) : Val
}

/** One row of the summary. A row with several values (a model that ran in two places) joins them. */
data class LoadLine(@StringRes val label: Int, val values: List<Val>)

private fun heatOf(r: Reading): Val? = r.thermal?.let { t -> r.tempC?.let { Val.Say(R.string.heat_with_temp, listOf(Word(heatWord(t)), it.toInt())) } ?: Val.Say(heatWord(t)) }

/** The crew phones, other than this one, that built the job's versions. In the order they first built. */
fun builtElsewhere(log: List<LogEntry>, self: NodeId?): List<NodeId> = log.mapNotNull { (it.event as? JobEvent.Built)?.by }.distinct().filter { it != self }

/**
 * The summary lines for a finished job: what the job cost this phone. A line with nothing measured is left out.
 * [elsewhere] names the crew phones that built it, used only when this phone's own model did not run.
 */
fun loadLines(t: LoadTrack?, ms: Long?, elsewhere: List<String>): List<LoadLine> = buildList {
    val where = listOfNotNull(
        Val.Say(R.string.load_on_cpu).takeIf { t != null && t.cpu > 0 }, Val.Say(R.string.load_on_gpu).takeIf { t != null && t.gpu > 0 },
        Val.Say(R.string.load_on_cloud).takeIf { t != null && t.cloud > 0 },
    ).ifEmpty { elsewhere.map { Val.Say(R.string.load_on_crew, listOf(it)) } }
    if (where.isNotEmpty()) add(LoadLine(R.string.load_model, where))
    ms?.takeIf { it > 0 }?.let { add(LoadLine(R.string.load_time, listOf(Val.Time(it)))) }
    if (t == null) return@buildList
    t.first?.let(::heatOf)?.let { add(LoadLine(R.string.load_heat_start, listOf(it))) }
    if (t.n >= 2) t.last?.let(::heatOf)?.let { add(LoadLine(R.string.load_heat_end, listOf(it))) }
    val used = t.first?.pct?.let { a -> t.last?.pct?.let { b -> a - b } }
    when {
        t.charged -> add(LoadLine(R.string.load_battery, listOf(Val.Say(R.string.load_charging))))
        t.n >= 2 && used != null && used >= 0 -> add(LoadLine(R.string.load_battery, listOf(Val.Say(R.string.load_battery_used, listOf(used)))))
    }
    if (t.peakRssKb > 0) add(LoadLine(R.string.load_memory, listOf(Val.Say(R.string.in_mb, listOf(number((t.peakRssKb / 1024).toDouble()))))))
    t.tps?.let { add(LoadLine(R.string.load_speed, listOf(Val.Say(R.string.load_tps, listOf(number((it * 10).roundToInt() / 10.0)))))) }
}

@Composable
private fun text(v: Val): String = when (v) {
    is Val.Time -> lasted(v.ms)
    is Val.Say -> stringResource(v.res, *v.args.map { if (it is Word) stringResource(it.res) else it }.toTypedArray())
}

/** "Phone load" on the evidence card; nothing at all when nothing was measured. */
@Composable
fun PhoneLoad(job: JobUi, elsewhere: List<String>, modifier: Modifier) {
    val lines = loadLines(job.load, job.endedAt?.takeIf { job.startedAt > 0 }?.let { it - job.startedAt }, elsewhere)
    if (lines.isEmpty()) return
    Tile(modifier.fillMaxWidth(), Face.WORK) {
        Head(stringResource(R.string.load_title))
        Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
            lines.forEach { l ->
                Column(Modifier.semantics(mergeDescendants = true) {}) {
                    Say(stringResource(l.label), Type.label)
                    Say(l.values.map { text(it) }.joinToString(", "), Type.strong)
                }
            }
        }
    }
}
