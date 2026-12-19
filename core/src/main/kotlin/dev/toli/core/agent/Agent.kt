package dev.toli.core.agent

import dev.toli.core.job.AppBundle
import dev.toli.core.job.Check
import dev.toli.core.job.CheckResult
import dev.toli.core.job.Step
import dev.toli.core.job.UiId
import dev.toli.core.job.problem
import dev.toli.core.job.tokensIn
import dev.toli.core.model.ModelClient
import dev.toli.core.model.ModelDelta
import dev.toli.core.model.ModelError
import dev.toli.core.model.ModelMessage
import dev.toli.core.model.ModelRequest
import dev.toli.core.prove.choose
import dev.toli.core.prove.shortcomings
import kotlinx.coroutines.flow.flowOn
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs

/** The model answered, but not with something usable. The message is in plain words. */
class AgentFailure(message: String) : Exception(message)

const val NO_REVIEW = "The review of the check gave no usable answer."

class ChecksDraft(val ui: List<UiId>, val checks: List<Check>, val drop: Set<String>)
class AppDraft(val title: String, val plan: List<String>, val note: String, val bundle: AppBundle)

/**
 * Turns a model into checks, apps and fixes. One instance serves one task and shares no conversation with any other.
 * [onSpent] hears of every call, finished or not: calls, output tokens.
 */
class Agent(private val model: ModelClient, private val io: CoroutineContext, private val onSpent: (Int, Int) -> Unit) {

    suspend fun writeChecks(requests: List<String>, oldUi: List<UiId>, oldChecks: List<Check>): ChecksDraft {
        val told = requests.joinToString("\n") // A word from any request was told to the builder; "why" quotes only the newest.
        val request = if (oldChecks.isEmpty()) told else requests.last()
        val atLeast = if (oldChecks.isEmpty()) 4 else 1
        val question = ModelMessage("user", Prompts.checks(requests, oldUi, oldChecks))
        val first = ask(Prompts.CHECKS, listOf(question), json = true)
        var read = readChecks(first.text, oldUi)
        val problems = shortcomings(request, read.checks, atLeast, read.ui, told)
        if (problems.isNotEmpty()) {
            val again = listOf(question, ModelMessage("assistant", first.text), ModelMessage("user", Prompts.repairChecks(read.dropped + problems)))
            val second = readChecks(ask(Prompts.CHECKS, again, json = true).text, oldUi)
            if (shortcomings(request, second.checks, atLeast, second.ui, told).size <= problems.size && second.checks.isNotEmpty()) read = second
        }
        val checks = recompute(requests, read.ui, choose(request, read.checks, atLeast, if (oldChecks.isEmpty()) 8 else 5, read.ui, told))
        if (checks.isEmpty()) throw AgentFailure("The model could not write checks for this request. Say it again with more detail.")
        return ChecksDraft(read.ui, checks, read.drop)
    }

    /** Has every expected number worked out a second time, without showing the first answer. */
    private suspend fun recompute(requests: List<String>, ui: List<UiId>, checks: List<Check>): List<Check> {
        val purposes = ui.associate { it.id to it.purpose }
        val items = checks.flatMap { c -> c.steps.withIndex().filter { it.value is Step.ExpectNumber }.map { (i, s) -> Triple(c, i, purposes[(s as Step.ExpectNumber).target.substringBefore('#')].orEmpty()) } }
        if (items.isEmpty()) return checks
        // Two second opinions: one alone repeated a wrong first value or gave a sign the screen never shows (split-01, Codex at low effort).
        val asked = listOf(ModelMessage("user", Prompts.recompute(requests, items)))
        val opinions = List(2) { readAnswers(ask(Prompts.RECOMPUTE, asked, json = true).text) }
        val fixed = checks.associateBy { it.id }.toMutableMap<String, Check?>()
        items.forEachIndexed { i, (check, index, _) ->
            val now = fixed[check.id] ?: return@forEachIndexed
            val step = now.steps[index] as Step.ExpectNumber
            fixed[check.id] = when (val value = settle(step, opinions.mapNotNull { it[i + 1] })) {
                null -> null
                step.value -> now
                else -> now.copy(steps = now.steps.toMutableList().also { it[index] = step.copy(value = value) })
            }
        }
        return checks.mapNotNull { fixed[it.id] }
    }

    /**
     * Writes the first version, or changes [base]. [onReply] sees the reply grow.
     * Nothing here may ever see a check: the Lead builds from the request and the element list alone.
     */
    suspend fun build(requests: List<String>, lang: String, ui: List<UiId>, base: AppBundle?, rules: String = "", onReply: (ReplyReader) -> Unit): AppDraft =
        write(if (base == null) Prompts.BUILD else Prompts.CHANGE, Prompts.build(requests, lang, ui, base, rules), base, 0.2, onReply)

    suspend fun fix(
        requests: List<String>, lang: String, ui: List<UiId>, app: AppBundle,
        failed: List<Pair<Check, CheckResult>>, consoleErrors: List<String>, strategy: String, rules: String = "", missing: List<UiId> = emptyList(), onReply: (ReplyReader) -> Unit = {},
    ): AppDraft = write(Prompts.FIX, Prompts.fix(requests, lang, ui, app, failed, consoleErrors, strategy, rules, missing), app, 0.4, onReply)

    /** The verdict of the model on [check], which failed every fix as [result] says. Throws [AgentFailure] when the reply cannot be used. */
    suspend fun review(requests: List<String>, ui: List<UiId>, check: Check, result: CheckResult): ReadReview =
        readReview(ask(Prompts.REVIEW, listOf(ModelMessage("user", Prompts.review(requests, ui, check, result))), json = true).text, ui)
            ?: throw AgentFailure(NO_REVIEW)

    private suspend fun write(system: String, question: String, base: AppBundle?, temperature: Double, onReply: (ReplyReader) -> Unit): AppDraft {
        val user = ModelMessage("user", question)
        val reader = ReplyReader()
        val answer = ask(system, listOf(user), temperature) { reader.feed(it); onReply(reader) }
        reader.finish()
        if (answer.cutOff && !reader.ended) throw AgentFailure("The app is too long for this model.")
        if (reader.files.isEmpty()) throw AgentFailure("The model did not write any files.")
        var patched = applyReply(base, reader.files)
        if (patched.unmatched.isNotEmpty()) {
            val more = ReplyReader()
            ask(system, listOf(user, ModelMessage("assistant", answer.text), ModelMessage("user", Prompts.wholeFiles(patched.unmatched))), temperature) { more.feed(it); onReply(more) }
            patched = applyReply(patched.bundle, more.finish().files.filterKeys { it in patched.unmatched })
        }
        patched.bundle.problem()?.let { throw AgentFailure("The model's app cannot be used: $it.") }
        if (patched.bundle.hash == base?.hash) throw AgentFailure("The model changed nothing.")
        return AppDraft(reader.title, reader.plan.toList(), reader.note, patched.bundle)
    }

    class Answer(val text: String, val cutOff: Boolean)

    private suspend fun ask(system: String, messages: List<ModelMessage>, temperature: Double = 0.1, json: Boolean = false, onText: (String) -> Unit = {}) =
        ask(ModelRequest(system, messages, temperature, if (json) 6_000 else 16_000, json), onText)

    /**
     * One question. A JSON question to the model on the phone is asked once more after a failed call: LiteRT-LM 0.20.1 now and then
     * fails one call ("Cannot auto-resize tensor kv_cache_…", phone session 5 and LocalModelTest) and answers the next, and a JSON
     * answer is not shown as it grows. Cloud failures are left to the crew engine's retries.
     */
    suspend fun ask(request: ModelRequest, onText: (String) -> Unit = {}): Answer =
        try { answer(request, onText) } catch (e: ModelError) {
            if (!model.local || !request.json || !e.retryable) throw e
            answer(request, onText)
        }

    /** A plain-text answer that was cut off is continued, at most [MAX_CONTINUED] times. */
    private suspend fun answer(request: ModelRequest, onText: (String) -> Unit): Answer {
        val text = StringBuilder()
        var turn = request
        var cutOff = false
        for (attempt in 0..if (request.json) 0 else MAX_CONTINUED) {
            val part = StringBuilder()
            var end: ModelDelta.End? = null
            try {
                model.stream(turn).flowOn(io).collect {
                    when (it) {
                        is ModelDelta.Text -> { part.append(it.text); onText(it.text) }
                        is ModelDelta.End -> end = it
                    }
                }
            } finally {
                onSpent(1, end?.outputTokens ?: tokensIn(part.toString()))
            }
            text.append(part)
            cutOff = end?.cutOff == true
            if (!cutOff || part.isEmpty()) break
            turn = request.copy(messages = request.messages + ModelMessage("assistant", text.toString()) + ModelMessage("user", Prompts.CONTINUE))
        }
        return Answer(text.toString(), cutOff)
    }

    private companion object { const val MAX_CONTINUED = 2 }
}

internal class Recomputed(val calc: Double?, val value: Double?)

internal fun readAnswers(reply: String): Map<Int, Recomputed> = readNumbered(reply).mapValues { (_, o) -> Recomputed(o.first?.let(::expected), o.second?.let(::answerIn)) }

/** An answer may come as words, "Ben owes Asha 30": then the one number in it counts. Two different numbers say nothing. */
private fun answerIn(text: String): Double? =
    expected(text) ?: Regex("""\d+(?:\.\d+)?""").findAll(text.replace(Regex("""(?<=\d),(?=\d)"""), "")).map { it.value.toDouble() }.distinct().singleOrNull()

/**
 * The number to expect after the second opinions. The calculation counts, not the answer a model wrote beside it.
 * Any opinion that supports the first value keeps it. Otherwise all opinions must agree with each other to replace it, and
 * null means nobody knows the right value. Signs are ignored: a screen shows "owes 30", not -30.
 */
internal fun settle(step: Step.ExpectNumber, seconds: List<Recomputed>): Double? {
    val tolerance = maxOf(step.tolerance, 0.01)
    fun near(a: Double?, b: Double?) = a != null && b != null && abs(abs(a) - abs(b)) <= tolerance
    val said = seconds.filter { it.calc != null || it.value != null }
    if (said.isEmpty() || said.any { near(it.calc, step.value) || near(it.value, step.value) }) return step.value
    val values = said.map { if (it.calc != null && it.value != null && !near(it.calc, it.value)) null else it.calc ?: it.value }
    val first = values[0] ?: return null
    return if (values.all { near(it, first) }) if (step.value >= 0) abs(first) else first else null
}

internal fun settle(step: Step.ExpectNumber, second: Recomputed): Double? = settle(step, listOf(second))
