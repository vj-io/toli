package dev.toli.core.agent

import dev.toli.core.job.Check
import dev.toli.core.job.MAX_CHECKS
import dev.toli.core.job.MAX_UI
import dev.toli.core.job.UiId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Checks a person wrote by hand, read as strictly as a person needs: whatever [readChecks] would drop is a reason to refuse. */
sealed interface CheckEdit {
    data class Ok(val ui: List<UiId>, val checks: List<Check>) : CheckEdit
    data class Refused(val reasons: List<String>) : CheckEdit
}

fun readCheckEdit(text: String): CheckEdit {
    // Strict: a hand-written list is never read leniently, so nothing is guessed, cut off or dropped without a word.
    val root = try { Json.parseToJsonElement(text) } catch (e: Exception) { return CheckEdit.Refused(listOf("This is not JSON: ${e.message?.lineSequence()?.first()?.take(200)}")) }
    val titles = titles(root)
    fun label(i: Int) = titles.getOrNull(i)?.ifEmpty { null } ?: ("Check" + " ${i + 1}")
    val raw = checkList(root)
    // The log's own limits, not the model reply's: what checksJson wrote from any job must come back whole.
    if (raw.size > MAX_CHECKS) return CheckEdit.Refused(listOf("Check '${label(MAX_CHECKS)}' is number ${MAX_CHECKS + 1}, and 40 checks are the most."))
    val ids = (root as? JsonObject)?.entries?.firstOrNull { it.key.equals("ui", true) || it.key.equals("elements", true) || it.key.equals("ids", true) }?.value
    val uiCount = (ids as? JsonArray)?.size ?: (ids as? JsonObject)?.size ?: 0
    if (uiCount > MAX_UI) return CheckEdit.Refused(listOf("There are $uiCount ui ids, and 100 are the most."))
    val long = raw.mapIndexedNotNull { i, c -> steps(c)?.size?.takeIf { it > 40 }?.let { i to it } }
    if (long.isNotEmpty()) return CheckEdit.Refused(long.map { (i, n) -> "Check '${label(i)}' has $n steps, and 40 steps are the most." })
    val read = readChecks(text, maxChecks = MAX_CHECKS, maxUi = MAX_UI)
    if (read.dropped.isNotEmpty()) return CheckEdit.Refused(read.dropped.map { named(it, titles) })
    if (read.checks.isEmpty()) return CheckEdit.Refused(listOf("There are no checks."))
    return CheckEdit.Ok(read.ui, read.checks)
}

private fun steps(check: JsonElement) = (check as? JsonObject)?.entries?.firstOrNull { it.key.equals("steps", true) }?.value as? JsonArray

private fun checkList(root: JsonElement): List<JsonElement> =
    root as? JsonArray ?: (root as? JsonObject)?.entries?.firstOrNull { it.key.equals("checks", true) || it.key.equals("tests", true) }?.value as? JsonArray ?: emptyList()

private fun titles(root: JsonElement): List<String> {
    return checkList(root).map { c ->
        ((c as? JsonObject)?.entries?.firstOrNull { it.key.equals("title", true) || it.key.equals("name", true) }?.value as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
    }
}

/** "Check 1, step 2: "feet" is not in the ui list" said with the title the person gave the check. Other reasons stay as the reader wrote them. */
private fun named(reason: String, titles: List<String>): String {
    if (!reason.endsWith("is not in the ui list")) return reason
    val check = reason.substringAfter("Check ").substringBefore(",").toIntOrNull() ?: return reason
    val step = reason.substringAfter(", step ").substringBefore(":").toIntOrNull() ?: return reason
    val target = reason.substringAfter(": \"").substringBefore("\" is")
    val title = titles.getOrNull(check - 1)?.ifEmpty { null } ?: reason.substringBefore(",")
    return "Check '$title': step $step uses '$target', which is not in ui"
}

/**
 * [new] checks with the ids of [old] where nothing changed. A check equal to an old one in title, why and steps keeps its id and source;
 * every other check gets the next number after the highest in [old] and after [floor], the highest the job ever used. An id that went away is never used again.
 */
fun keepIds(old: List<Check>, new: List<Check>, floor: Int = 0): List<Check> {
    val free = old.toMutableList()
    var last = maxOf(floor, old.maxOfOrNull { it.id.removePrefix("c").toIntOrNull() ?: 0 } ?: 0)
    return new.map { n ->
        val same = free.firstOrNull { it.title == n.title && it.why == n.why && it.steps == n.steps }
        if (same != null) { free.remove(same); n.copy(id = same.id, source = same.source) } else n.copy(id = "c${++last}")
    }
}
