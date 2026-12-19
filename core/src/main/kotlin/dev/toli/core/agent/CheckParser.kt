package dev.toli.core.agent

import dev.toli.core.job.Check
import dev.toli.core.job.Step
import dev.toli.core.job.UiId
import dev.toli.core.job.addable
import dev.toli.core.job.target
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@OptIn(ExperimentalSerializationApi::class)
private val lenient = Json { isLenient = true; allowTrailingComma = true; allowComments = true }

/** The largest JSON object or array in a model's reply, whatever is written around it. A reply that was cut off is closed after its last complete part. */
fun findJson(text: String): JsonElement? {
    var best: JsonElement? = null
    var bestLength = 0
    var at = 0
    var tries = 0
    while (at < text.length && tries < 50) {
        if (text[at] != '{' && text[at] != '[') { at++; continue }
        tries++
        val candidate = balanced(text, at)
        val parsed = candidate?.let { c ->
            val straight = c.replace('“', '"').replace('”', '"')
            sequenceOf(if ('"' in c) c else straight.replace('\'', '"'), straight).firstNotNullOfOrNull { runCatching { lenient.parseToJsonElement(it) }.getOrNull() }
        }
        if (parsed != null && candidate.length > bestLength) { best = parsed; bestLength = candidate.length }
        at += if (parsed != null) candidate.length.coerceAtLeast(1) else 1
    }
    return best
}

private fun balanced(text: String, start: Int): String? {
    val open = ArrayDeque<Char>()
    var inString = false
    var escaped = false
    var lastClose = -1
    var closers = ""
    for (i in start until text.length) {
        val c = text[i]
        when {
            escaped -> escaped = false
            inString -> if (c == '\\') escaped = true else if (c == '"') inString = false
            c == '"' -> inString = true
            c == '{' -> open.addLast('}')
            c == '[' -> open.addLast(']')
            c == '}' || c == ']' -> {
                if (open.removeLastOrNull() != c) return null
                if (open.isEmpty()) return text.substring(start, i + 1)
                lastClose = i
                closers = open.reversed().joinToString("")
            }
        }
    }
    return if (lastClose < 0) null else text.substring(start, lastClose + 1) + closers
}

/** Checks as read from a reply. [dropped] lists what was thrown away and why. [drop] lists old checks the model wants gone. */
data class ReadChecks(val ui: List<UiId>, val checks: List<Check>, val drop: Set<String>, val dropped: List<String>)

/** Never throws. [known] are ids the app already has. Check ids are numbered here; what the model calls them does not matter. */
fun readChecks(reply: String, known: List<UiId> = emptyList(), maxChecks: Int = 20, maxUi: Int = 60): ReadChecks {
    val root = findJson(reply) ?: return ReadChecks(known, emptyList(), emptySet(), listOf("The reply is not a JSON object."))
    val obj = root as? JsonObject
    val dropped = ArrayList<String>()
    val rawChecks = (root as? JsonArray) ?: obj.field("checks", "tests") as? JsonArray ?: JsonArray(emptyList())

    val ui = LinkedHashMap<String, UiId>()
    known.forEach { ui[loose(it.id)] = it }
    val listed = when (val raw = obj.field("ui", "elements", "ids")) {
        is JsonArray -> raw.mapNotNull { item ->
            if (item is JsonObject) item.text("id", "testid", "name")?.let { UiId(kebab(it), item.text("kind", "type") ?: "element", item.text("purpose", "description").orEmpty().take(300)) }
            else item.plain()?.let { UiId(kebab(it), "element", "") }
        }
        is JsonObject -> raw.map { (id, purpose) -> UiId(kebab(id), "element", purpose.plain().orEmpty().take(300)) }
        else -> emptyList()
    }
    listed.filter { it.id.isNotEmpty() && it.id.length <= 60 }.take(maxUi).forEach { ui.putIfAbsent(loose(it.id), it) }
    if (ui.isEmpty()) guessUi(rawChecks).forEach { ui.putIfAbsent(loose(it.id), it) }

    val checks = rawChecks.take(maxChecks).mapIndexedNotNull { i, raw ->
        val name = "Check ${i + 1}"
        if (raw !is JsonObject) { dropped += "$name is not an object."; return@mapIndexedNotNull null }
        val steps = ArrayList<Step>()
        var broken: String? = null
        for ((n, rawStep) in (raw.field("steps") as? JsonArray).orEmpty().take(40).withIndex()) {
            val read = readStep(rawStep) { target -> resolve(target, ui) }
            if (read.step != null) steps += read.step
            else {
                dropped += "$name, step ${n + 1}: ${read.problem}"
                // Without one of its actions the rest of a check means something else.
                if (read.isAction) { broken = "$name was dropped: one of its actions is not usable."; break }
            }
        }
        val title = raw.text("title", "name").orEmpty().trim().take(160)
        broken = broken ?: if (steps.none { it.expects }) "$name has no expectation." else null
        if (broken != null) { dropped += broken; null }
        else Check("c${i + 1}", title.ifEmpty { name }, raw.text("why", "quote", "reason").orEmpty().trim().take(300), steps)
    }
    val drop = (obj.field("drop") as? JsonArray).orEmpty().mapNotNullTo(HashSet()) { it.plain() }
    // What the steps do with an element says its kind better than a small model does: it called a field that is typed into "text".
    val steps = checks.flatMap { it.steps }
    val typed = steps.mapNotNullTo(HashSet()) { (it as? Step.Type)?.target?.substringBefore('#') }
    val chosen = steps.mapNotNullTo(HashSet()) { (it as? Step.Select)?.target?.substringBefore('#') }
    val kinds = ui.values.map { u -> when { u.id in typed && u.kind !in setOf("input", "number", "date") -> u.copy(kind = "input"); u.id in chosen -> u.copy(kind = "select"); else -> u } }
    return ReadChecks(kinds, checks, drop, dropped)
}

val Step.expects: Boolean get() = this is Step.ExpectText || this is Step.ExpectNumber || this is Step.ExpectVisible || this is Step.ExpectHidden || this is Step.ExpectCount

private class ReadStep(val step: Step?, val problem: String = "", val isAction: Boolean = false)

private val kinds = setOf("tap", "type", "select", "wait", "reload", "expecttext", "expectnumber", "expectvisible", "expecthidden", "expectcount")
private val synonyms = mapOf("click" to "tap", "press" to "tap", "fill" to "type", "enter" to "type", "input" to "type", "choose" to "select", "refresh" to "reload")

private fun readStep(raw: JsonElement, resolve: (String) -> String?): ReadStep {
    val o = raw as? JsonObject ?: return if (raw.plain()?.let(::kindOf) == "reload") ReadStep(Step.Reload) else ReadStep(null, "not an object")
    // {"t":"tap","target":"x"}, {"action":"tap",...} or {"tap":"x"}
    val tagged = listOf("t", "action", "type", "step", "op", "kind").firstOrNull { o[it].plain()?.let(::kindOf) != null }
    val short = if (tagged == null) o.keys.firstOrNull { kindOf(it) != null } else null
    val kind = (tagged?.let { o[it].plain() } ?: short)?.let(::kindOf) ?: return ReadStep(null, "unknown step ${raw.toString().take(80)}", isAction = true)
    val action = !kind.startsWith("expect") && kind != "wait"

    if (kind == "reload") return ReadStep(Step.Reload)
    fun number(vararg names: String) = o.field(*names).plain()?.let(::expected)
    if (kind == "wait") return ReadStep(Step.Wait((number("ms", "time", "wait") ?: 300.0).toInt().coerceIn(0, 5_000)))

    val asked = (o.text("target", "id", "testid", "data-testid", "element", "selector") ?: short?.let { o[it].plain() })
        ?: return ReadStep(null, "$kind has no target", action)
    val target = resolve(asked) ?: return ReadStep(null, "\"${asked.take(60)}\" is not in the ui list", action)
    fun words(vararg names: String) = o.field(*names).plain()?.take(500)
    val step = when (kind) {
        "tap" -> Step.Tap(target)
        "type" -> words("text", "value")?.let { Step.Type(target, it) }
        "select" -> words("value", "option", "text")?.let { Step.Select(target, it) }
        "expecttext" -> words("contains", "text", "value")?.takeIf { it.isNotBlank() }?.let { Step.ExpectText(target, it) }
        "expectnumber" -> number("value", "number", "equals", "expected")
            ?.let { Step.ExpectNumber(target, it, (number("tolerance") ?: 0.01).coerceIn(0.0, 1.0)) }
        "expectvisible" -> Step.ExpectVisible(target)
        "expecthidden" -> Step.ExpectHidden(target)
        else -> number("count", "value")?.takeIf { it in 0.0..500.0 }?.let { Step.ExpectCount(target, it.toInt()) }
    }
    return if (step != null) ReadStep(step) else ReadStep(null, "$kind for \"$target\" has no usable value", action)
}

/**
 * An expected number as a model writes it: "1530", "240/16*102", "₹ 1,530", "900/3 = 300", "५००". Anything else (a percent sign, words, units)
 * gives null and the step is dropped: guessing there turned "900/3 = 300" into 0.27 and "200+18%" into 218.
 */
internal fun expected(raw: String): Double? {
    val text = raw.map { if (it in '०'..'९') '0' + (it - '०') else it }.joinToString("").replace('×', '*').replace(Regex("""(?<=\d)\s*x\s*(?=\d)"""), "*")
        .replace(Regex("""(?<=\d),(?=\d{2,3}\b)"""), "").trim().removePrefix("₹").replace(Regex("""^(?i)(rs\.?|inr)\s*"""), "").trim()
    return calculate(text) ?: text.split('=').takeIf { it.size == 2 }?.firstNotNullOfOrNull { calculate(it.trim()) }
}

private fun kindOf(word: String): String? = word.lowercase().filter { it.isLetter() }.let { synonyms[it] ?: it }.takeIf { it in kinds }

/** The listed id that [asked] means, with its "#2" kept. Forgives case, separators and selector syntax. */
private fun resolve(asked: String, ui: Map<String, UiId>): String? {
    val text = Regex("""testid\s*=\s*["']?([^"'\]]+)""").find(asked)?.groupValues?.get(1) ?: asked.trim().removePrefix("#")
    val nth = text.substringAfter('#', "").trim()
    if (nth.isNotEmpty() && (nth.toIntOrNull() ?: 0) < 1) return null
    val id = ui[loose(text.substringBefore('#'))]?.id ?: return null
    return if (nth.isEmpty()) id else "$id#${nth.toInt()}"
}

private fun loose(id: String) = id.lowercase().filter { it.isLetterOrDigit() }
private fun kebab(id: String) = id.trim().removePrefix("#").replace(Regex("([a-z0-9])([A-Z])"), "$1-$2").lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

/** When the model forgot the list altogether, its steps still say which elements there must be. */
private fun guessUi(checks: List<JsonElement>): List<UiId> = checks.filterIsInstance<JsonObject>()
    .flatMap { (it.field("steps") as? JsonArray).orEmpty() }.filterIsInstance<JsonObject>()
    .mapNotNull { o ->
        val id = kebab(o.text("target", "id", "testid").orEmpty().removePrefix("#").substringBefore('#')).ifEmpty { return@mapNotNull null }
        val kind = when (listOf("t", "action", "type").firstNotNullOfOrNull { o[it].plain()?.let(::kindOf) }) { "tap" -> "button"; "type" -> "input"; "select" -> "select"; else -> "text" }
        UiId(id, kind, "")
    }.sortedBy { it.kind == "text" }.distinctBy { it.id }

private fun JsonObject?.field(vararg names: String): JsonElement? = this?.let { o -> names.firstNotNullOfOrNull { n -> o.entries.firstOrNull { it.key.equals(n, ignoreCase = true) }?.value } }
private fun JsonObject.text(vararg names: String): String? = field(*names).plain()
private fun JsonElement?.plain(): String? = (this as? JsonPrimitive)?.contentOrNull
private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()

/** The verdict of a review. [steps] are the corrected steps of a wrong check, null when it is to be taken out. [ui] are elements the steps add. */
class ReadReview(val checkWrong: Boolean, val steps: List<Step>?, val reason: String, val ui: List<UiId> = emptyList())

/**
 * Never throws; null when the reply cannot be used. Corrected steps are read as strictly as a check written by hand: a step that names an element
 * outside [ui] and the reply's own "ui", or cannot be read, makes the whole reply unusable rather than a weaker check. So does an added element
 * that is not [addable] or that no step uses.
 */
fun readReview(reply: String, ui: List<UiId>): ReadReview? {
    val o = findJson(reply) as? JsonObject ?: return null
    val reason = o.text("reason", "why").orEmpty().trim().take(500).ifEmpty { return null }
    return when (o.text("verdict")?.trim()?.lowercase()) {
        "app" -> ReadReview(false, null, reason)
        "check" -> {
            if (o.text("drop") == "true") return ReadReview(true, null, reason)
            val check = o.field("check") as? JsonObject ?: return null
            val added = when (val raw = o.field("ui")) {
                null, JsonNull -> emptyList()
                is JsonArray -> raw.map { item -> (item as? JsonObject)?.let { UiId(it.text("id") ?: return null, it.text("kind") ?: return null, it.text("purpose")?.trim() ?: return null) } ?: return null }
                else -> return null
            }
            if (!addable(added, ui)) return null
            val read = readChecks(JsonObject(mapOf("checks" to JsonArray(listOf(check)))).toString(), ui + added)
            if (read.dropped.isNotEmpty()) return null
            val steps = read.checks.singleOrNull()?.steps ?: return null
            if (added.any { a -> steps.none { it.target()?.substringBefore('#') == a.id } }) return null
            ReadReview(true, steps, reason, added)
        }
        else -> null
    }
}

/** {"answers":[{"n":1,"calc":"...","value":...}]} as number to (calc, value). */
internal fun readNumbered(reply: String): Map<Int, Pair<String?, String?>> {
    val root = findJson(reply)
    val list = root as? JsonArray ?: (root as? JsonObject).field("answers", "results", "items") as? JsonArray
    return list.orEmpty().filterIsInstance<JsonObject>().withIndex()
        .associate { (i, o) -> (o.text("n", "item", "id")?.toIntOrNull() ?: (i + 1)) to (o.text("calc", "work") to o.text("value", "answer")) }
}
