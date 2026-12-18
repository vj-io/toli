package dev.toli.core.agent

import dev.toli.core.job.Check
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
    val root = findJson(text) ?: return CheckEdit.Refused(listOf("This is not JSON: ${whyNotJson(text)}"))
    val read = readChecks(text)
    if (read.dropped.isNotEmpty()) return CheckEdit.Refused(read.dropped.map { named(it, titles(root)) })
    if (read.checks.isEmpty()) return CheckEdit.Refused(listOf("There are no checks."))
    return CheckEdit.Ok(read.ui, read.checks)
}

private fun whyNotJson(text: String) =
    runCatching { Json.parseToJsonElement(text) }.exceptionOrNull()?.message?.lineSequence()?.first()?.take(200) ?: "it is not a list of checks"

private fun titles(root: JsonElement): List<String> {
    val list = root as? JsonArray ?: (root as? JsonObject)?.entries?.firstOrNull { it.key.equals("checks", true) || it.key.equals("tests", true) }?.value as? JsonArray
    return list.orEmpty().map { c ->
        ((c as? JsonObject)?.entries?.firstOrNull { it.key.equals("title", true) || it.key.equals("name", true) }?.value as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
    }
}
private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()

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
 * every other check gets the next number after the highest in [old]. An id that went away is never used again.
 */
fun keepIds(old: List<Check>, new: List<Check>): List<Check> {
    val free = old.toMutableList()
    var last = old.maxOfOrNull { it.id.removePrefix("c").toIntOrNull() ?: 0 } ?: 0
    return new.map { n ->
        val same = free.firstOrNull { it.title == n.title && it.why == n.why && it.steps == n.steps }
        if (same != null) { free.remove(same); n.copy(id = same.id, source = same.source) } else n.copy(id = "c${++last}")
    }
}
