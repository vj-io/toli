package dev.toli.core.job

import dev.toli.core.Hash
import dev.toli.core.NodeId
import dev.toli.core.ToliJson
import dev.toli.core.sha256
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

enum class TraceRole { LEAD, PROVER, LANE, PERSON }

/**
 * One agent step. [what] is an English sentence of Toli, said in the reader's language like any other; [detail] is free text
 * from the log (a request, a note, a reason) and stays as it is. [phone] is the device name when a proof of that phone is in the log
 * (the only event that carries one), else its name in the names given to [traceOf], else the start of its id.
 */
data class TraceStep(
    val atMs: Long, val phone: String, val role: TraceRole, val lane: Int, val what: String, val detail: String = "",
    val model: String = "", val ms: Long = 0, val version: Hash? = null, val n: Int? = null,
)

/** A job read as a list of steps. [brokenAt] is the first line (counted from 1, as in the file) whose chain link is wrong, null when the chain is intact. */
data class Trace(
    val job: String, val brokenAt: Int?, val steps: List<TraceStep>,
    val totalMs: Long, val modelMs: Long, val testMs: Long, val fixRounds: Int, val versions: Int, val proved: Int?, val of: Int?,
)

/** The trace of a decoded job: its log written out again line by line, as the store keeps it. */
fun JobView.trace(names: Map<NodeId, String> = emptyMap()): Trace = traceOf(log.map { ToliJson.encodeToString(LogEntry.serializer(), it) }, names)

/**
 * Reads log [lines] in order. A line this version cannot decode (an event type from a newer Toli) is kept as a step named after its type.
 * A line's hash is the hash of its text, so the chain is checked on the text and holds across such lines.
 */
fun traceOf(lines: List<String>, names: Map<NodeId, String> = emptyMap()): Trace {
    val objs = lines.map { runCatching { ToliJson.parseToJsonElement(it).jsonObject }.getOrDefault(JsonObject(emptyMap())) }
    val job = objs.firstOrNull()?.get("job")?.jsonPrimitive?.contentOrNull.orEmpty()
    var prev = sha256(job)
    var brokenAt: Int? = null
    objs.forEachIndexed { i, o ->
        if (brokenAt == null && (o["prev"]?.jsonPrimitive?.contentOrNull != prev || o["seq"]?.jsonPrimitive?.intOrNull != i)) brokenAt = i + 1
        prev = sha256(lines[i])
    }
    val entries = lines.map { runCatching { ToliJson.decodeFromString(LogEntry.serializer(), it) }.getOrNull() }
    val final = entries.filterNotNull().fold(JobView(job)) { v, e -> v + e }
    val number = final.history().reversed().associate { it.version to it.n } // the first row of a version: a restore points back at it
    val phones = HashMap<NodeId, String>().apply { final.proofs.forEach { put(it.by, it.device) } }
    val start = objs.firstOrNull()?.get("at")?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0

    var v = JobView(job)
    val steps = ArrayList<TraceStep>()
    objs.forEachIndexed { i, o ->
        val at = (o["at"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: start) - start
        fun phone(node: NodeId) = phones[node] ?: names[node] ?: node.take(6)
        val e = entries[i]
        if (e == null) {
            val type = (o["event"] as? JsonObject)?.get("t")?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            steps += TraceStep(at, phone(o["node"]?.jsonPrimitive?.contentOrNull.orEmpty()), TraceRole.LEAD, 0, "Event of an unknown type: $type")
            return@forEachIndexed
        }
        fun step(node: NodeId, role: TraceRole, what: String, detail: String = "", model: String = "", ms: Long = 0, version: Hash? = null, lane: Int = 0) =
            steps.add(TraceStep(at, phone(node), role, lane, what, detail, model, ms, version, version?.let(number::get)))
        when (val ev = e.event) {
            is JobEvent.Pinned -> {
                step(e.node, TraceRole.PERSON, when {
                    v.requests.isEmpty() -> "Request received"
                    v.stopped != null && ev.hash == v.requests.last().hash -> "Request tried again"
                    else -> "Follow-up request received"
                }, ev.request)
                if (ev.rules.isNotEmpty()) step(e.node, TraceRole.PERSON, "House rules sent with the request", ev.rules)
            }
            is JobEvent.ChecksReady -> step(ev.by, if (ev.by == e.node) TraceRole.LEAD else TraceRole.PROVER, "Wrote ${ev.checks.size} checks", ev.checks.joinToString("; ") { it.title }, ev.model, ev.ms)
            is JobEvent.Planned -> step(e.node, TraceRole.LEAD, "Planned the app", ev.title, ev.model, ev.ms)
            is JobEvent.Built ->
                if (ev.round == 0) step(ev.by, TraceRole.LEAD, when {
                    !v.built -> "Built the first version"
                    ev.note.startsWith(IDS_ADDED) -> "Repaired the first version" // only test ids were missing
                    else -> "Repaired the first version after a start-up error"
                }, ev.note, ev.model, ev.ms, ev.version)
                else step(ev.by, TraceRole.LANE, "Wrote a fix in lane ${ev.lane} of round ${ev.round}", ev.note, ev.model, ev.ms, ev.version, ev.lane)
            is JobEvent.Proved -> {
                val p = ev.proof
                step(p.by, TraceRole.PROVER, "Tested the app: ${p.results.count { it.pass }} of ${p.results.size} checks passed", p.consoleErrors.joinToString("; "), "", p.results.sumOf { it.ms }, p.version)
            }
            is JobEvent.RaceStarted -> step(e.node, TraceRole.LEAD, "Fix race ${ev.round} started, number of lanes: ${ev.lanes.size}", ev.lanes.joinToString("; ") { it.strategy }, version = ev.from)
            is JobEvent.FixKept -> step(ev.by, TraceRole.LEAD,
                if (ev.version == v.race?.from) "Fix race ${ev.round} kept the old version" else "Fix race ${ev.round} was won by lane ${ev.lane}", version = ev.version)
            is JobEvent.Disputed -> step(ev.by, TraceRole.PERSON, "Check ${ev.checkId} taken out", ev.reason)
            is JobEvent.LeadChanged -> step(ev.to, TraceRole.LEAD, "The Lead moved to another phone", ev.why)
            is JobEvent.Done -> step(e.node, TraceRole.LEAD, "Finished with every check passed", version = ev.version)
            is JobEvent.Stopped -> step(e.node, TraceRole.LEAD, "Stopped", ev.why)
            is JobEvent.Styled -> step(ev.by, TraceRole.PERSON, "The look of the app was changed")
            // An edit that brings back a version this job already has is a restore; the note is in the language of the phone that wrote it.
            is JobEvent.Edited ->
                if (ev.version in v.versions && ev.version in number) step(ev.by, TraceRole.PERSON, "Restored version ${number.getValue(ev.version)}", version = ev.version)
                else step(ev.by, TraceRole.PERSON, "The code was changed by hand", ev.note, version = ev.version)
            is JobEvent.ChecksSet -> step(ev.by, TraceRole.PERSON, "The checks were replaced by hand", ev.note)
            is JobEvent.Linked -> step(ev.by, TraceRole.PERSON, "Linked to GitHub", ev.repo)
            is JobEvent.Unlinked -> step(ev.by, TraceRole.PERSON, "Unlinked from GitHub")
            is JobEvent.Pushed -> step(e.node, TraceRole.LEAD, "On GitHub: version ${ev.n}", ev.commit, version = ev.version)
            is JobEvent.Published -> step(e.node, TraceRole.LEAD, "Published", ev.url)
            is JobEvent.CheckReviewed -> step(ev.by, TraceRole.LEAD, when {
                !ev.checkWrong -> "Check ${ev.old.id} reviewed and left as it was"
                ev.new == null -> "Check ${ev.old.id} reviewed: wrong, taken out"
                else -> "Check ${ev.old.id} reviewed: wrong, put right"
            }, ev.reason, ev.model)
        }
        v += e
    }

    val last = final.proofs.lastOrNull { it.version == final.current } ?: final.proofs.lastOrNull()
    val decoded = entries.filterNotNull()
    return Trace(
        job, brokenAt, steps,
        totalMs = (objs.lastOrNull()?.get("at")?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: start) - start,
        // The plan is timed from the start of the build it belongs to, so the build's time already holds it.
        modelMs = decoded.sumOf { e -> when (val ev = e.event) { is JobEvent.ChecksReady -> ev.ms; is JobEvent.Built -> ev.ms; else -> 0L } },
        testMs = decoded.sumOf { e -> (e.event as? JobEvent.Proved)?.proof?.results?.sumOf { it.ms } ?: 0L },
        fixRounds = decoded.count { it.event is JobEvent.RaceStarted },
        versions = number.size, proved = last?.results?.count { it.pass }, of = last?.results?.size,
    )
}
