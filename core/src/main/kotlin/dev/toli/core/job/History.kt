package dev.toli.core.job

import dev.toli.core.Hash
import dev.toli.core.NodeId
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral

/** One main version of a job. [passed] of [of] checks held in the newest proof of that version, null when it was never tested. [model] is empty for a hand edit. */
data class VersionRow(val n: Int, val version: Hash, val note: String, val by: NodeId, val model: String, val at: Long, val passed: Int?, val of: Int?, val from: String = "")

/**
 * Round-0 builds, self-repair, kept fixes and edits (a restore is an edit) in log order. A race candidate that lost never shows.
 * A kept fix's `at` is when the candidate was built. A restore row shows the newest proof of that version, which can be older than the restore.
 */
fun JobView.history(): List<VersionRow> {
    val builds = HashMap<Hash, LogEntry>()
    val rows = ArrayList<Triple<Hash, LogEntry, String>>() // version, entry that has the facts, note
    for (e in log) when (val ev = e.event) {
        is JobEvent.Built -> { builds[ev.version] = e; if (ev.round == 0) rows += Triple(ev.version, e, ev.note) }
        is JobEvent.FixKept -> builds[ev.version]?.let { rows += Triple(ev.version, it, (it.event as JobEvent.Built).note) }
        is JobEvent.Edited -> rows += Triple(ev.version, e, ev.note)
        else -> {}
    }
    return rows.mapIndexed { i, (version, e, note) ->
        val proof = proofs.lastOrNull { it.version == version }
        val built = e.event as? JobEvent.Built
        VersionRow(
            i + 1, version, note, built?.by ?: (e.event as JobEvent.Edited).by, built?.model.orEmpty(), e.at,
            proof?.results?.count { it.pass }, proof?.results?.size, (e.event as? JobEvent.Edited)?.from.orEmpty(),
        )
    }
}

/** [kind] is ' ' for a line in both texts, '-' for one only in the old text, '+' for one only in the new text. */
data class DiffLine(val kind: Char, val text: String)

/**
 * Lines that differ between two texts. The lines both texts start and end with are set aside first, so a small edit in a big file is cheap.
 * If the lines left are still too many to compare ([maxCells] pairs), they are shown as all removed, then all added.
 */
fun lineDiff(old: String, new: String, maxCells: Long = 4_000_000): List<DiffLine> {
    val a = old.split('\n')
    val b = new.split('\n')
    var head = 0
    while (head < a.size && head < b.size && a[head] == b[head]) head++
    var tail = 0
    while (tail < a.size - head && tail < b.size - head && a[a.size - 1 - tail] == b[b.size - 1 - tail]) tail++
    val x = a.subList(head, a.size - tail)
    val y = b.subList(head, b.size - tail)
    val out = ArrayList<DiffLine>()
    a.subList(0, head).mapTo(out) { DiffLine(' ', it) }
    if (x.size.toLong() * y.size > maxCells) {
        // ponytail: O(n*m) LCS on the middle only, and past maxCells (4M pairs) no LCS at all: all '-' then all '+'. Myers if edits in big files need real diffs
        x.mapTo(out) { DiffLine('-', it) }
        y.mapTo(out) { DiffLine('+', it) }
    } else {
        // lcs[i][j]: length of the longest common run of x[i..] and y[j..]
        val w = y.size + 1
        val lcs = IntArray((x.size + 1) * w)
        for (i in x.size - 1 downTo 0) for (j in y.size - 1 downTo 0)
            lcs[i * w + j] = if (x[i] == y[j]) lcs[(i + 1) * w + j + 1] + 1 else maxOf(lcs[(i + 1) * w + j], lcs[i * w + j + 1])
        var i = 0
        var j = 0
        while (i < x.size && j < y.size) when {
            x[i] == y[j] -> { out += DiffLine(' ', x[i]); i++; j++ }
            lcs[(i + 1) * w + j] >= lcs[i * w + j + 1] -> out += DiffLine('-', x[i++])
            else -> out += DiffLine('+', y[j++])
        }
        while (i < x.size) out += DiffLine('-', x[i++])
        while (j < y.size) out += DiffLine('+', y[j++])
    }
    a.subList(a.size - tail, a.size).mapTo(out) { DiffLine(' ', it) }
    return out
}

private val pretty = Json { prettyPrint = true }

/** The checks as the tester writes them, so that [dev.toli.core.agent.readChecks] reads them back. Check `id` and `source` are not written and [dev.toli.core.agent.readChecks] numbers the ids again (c1, c2, ...), so a caller that saves checks back must put them on again. */
@OptIn(ExperimentalSerializationApi::class)
fun checksJson(ui: List<UiId>, checks: List<Check>): String {
    fun obj(vararg f: Pair<String, JsonElement>) = JsonObject(mapOf(*f))
    fun s(text: String) = JsonPrimitive(text)
    // A plain number: the reader does not take "1.2E7".
    fun num(v: Double) = JsonUnquotedLiteral(v.toBigDecimal().stripTrailingZeros().toPlainString())
    fun step(st: Step): JsonObject = when (st) {
        is Step.Tap -> obj("t" to s("tap"), "target" to s(st.target))
        is Step.Type -> obj("t" to s("type"), "target" to s(st.target), "text" to s(st.text))
        is Step.Select -> obj("t" to s("select"), "target" to s(st.target), "value" to s(st.value))
        is Step.Wait -> obj("t" to s("wait"), "ms" to JsonPrimitive(st.ms))
        Step.Reload -> obj("t" to s("reload"))
        is Step.ExpectText -> obj("t" to s("expectText"), "target" to s(st.target), "contains" to s(st.contains))
        is Step.ExpectNumber -> obj("t" to s("expectNumber"), "target" to s(st.target), "value" to num(st.value), "tolerance" to num(st.tolerance))
        is Step.ExpectVisible -> obj("t" to s("expectVisible"), "target" to s(st.target))
        is Step.ExpectHidden -> obj("t" to s("expectHidden"), "target" to s(st.target))
        is Step.ExpectCount -> obj("t" to s("expectCount"), "target" to s(st.target), "count" to JsonPrimitive(st.count))
    }
    val root = obj(
        "ui" to JsonArray(ui.map { obj("id" to s(it.id), "kind" to s(it.kind), "purpose" to s(it.purpose)) }),
        "checks" to JsonArray(checks.map { c -> obj("title" to s(c.title), "why" to s(c.why), "steps" to JsonArray(c.steps.map(::step))) }),
    )
    return pretty.encodeToString(JsonElement.serializer(), root)
}
