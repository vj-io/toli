package dev.toli.core.model

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Money spent so far. [unknownTokens] counts tokens of calls whose cost had to be guessed with [ASSUMED_PRICE]; [listed] says some
 * calls were priced from the service's price list. Either way [usd] is then an estimate.
 */
data class SpendStatus(val usd: Double, val capUsd: Double, val unknownTokens: Long, val listed: Boolean = false) {
    val costKnown get() = unknownTokens == 0L
    val estimated get() = listed || !costKnown
}

/** For a model with no known price. Set high on purpose: a cap that counts nothing would never stop anything. */
val ASSUMED_PRICE = Price(inPerMTok = 5.0, outPerMTok = 25.0)

@Serializable private data class Ledger(val usd: Double = 0.0, val unknownTokens: Long = 0, val warnedAtCap: Double = 0.0, val listed: Boolean = false)

/**
 * Wraps a client and keeps a running total in [file]. Several guards on one file share the total.
 * Cost per call comes from the endpoint's own `usage.cost`, else tokens times the [prices] entry for the model name, else tokens
 * times [ASSUMED_PRICE]. Missing token counts, and a call cut off before the final usage chunk, are filled in from text length
 * (4 characters per token is an assumption, not a measurement); a call that failed is charged only if some text had already arrived, a cancelled call always,
 * because the question was most likely sent and its input is billed. Calls that run at the same time can overshoot the
 * cap by their own cost, because the cap is checked when a call starts. Local models cost nothing and pass straight through.
 */
class SpendGuard(
    private val inner: ModelClient,
    private val capUsd: Double,
    private val file: File,
    private val prices: () -> Map<String, Price> = { emptyMap() },
    private val onWarn: (SpendStatus) -> Unit = {},
) : ModelClient {
    override val name get() = inner.name
    override val local get() = inner.local

    fun status(): SpendStatus = spendIn(file, capUsd)

    override fun stream(req: ModelRequest): Flow<ModelDelta> = flow {
        if (inner.local) { emitAll(inner.stream(req)); return@flow }
        val s = status()
        if (s.usd >= capUsd) {
            throw ModelError("Spend limit reached: \$${"%.2f".format(s.usd)} of \$${"%.2f".format(capUsd)} used. To go on, raise the limit under Cloud model in Choose a model.", retryable = false)
        }
        emitAll(counted(req, inner.stream(req), ::charge))
    }

    private fun Price.of(inTok: Int, outTok: Int) = inTok * inPerMTok / 1e6 + outTok * outPerMTok / 1e6

    private fun charge(inTok: Int, outTok: Int, cost: Double?) {
        var warn: SpendStatus? = null
        synchronized(lockFor(file)) {
            val l = readLedger(file, capUsd)
            val reported = cost?.takeIf { it.isFinite() && it >= 0 }
            val known = reported ?: prices()[name]?.of(inTok, outTok)
            var n = if (known != null) l.copy(usd = l.usd + known, listed = l.listed || reported == null)
            else l.copy(usd = l.usd + ASSUMED_PRICE.of(inTok, outTok), unknownTokens = l.unknownTokens + inTok + outTok)
            if (n.usd >= 0.8 * capUsd && n.warnedAtCap != capUsd) {
                n = n.copy(warnedAtCap = capUsd)
                warn = SpendStatus(n.usd, capUsd, n.unknownTokens, n.listed)
            }
            write(n)
        }
        warn?.let(onWarn)
    }

    private fun write(l: Ledger) = writeAtomically(file, Json.encodeToString(Ledger.serializer(), l))
}

private val locks = ConcurrentHashMap<String, Any>()
private fun lockFor(f: File): Any = locks.computeIfAbsent(f.canonicalPath) { Any() }

/** No file means nothing spent yet. A file that cannot be read counts as the cap being reached, so a damaged record never reopens the budget. */
private fun readLedger(file: File, capUsd: Double): Ledger =
    if (!file.exists()) Ledger() else runCatching { Json.decodeFromString<Ledger>(file.readText()) }.getOrElse { Ledger(usd = capUsd) }

private fun writeAtomically(file: File, text: String) {
    file.absoluteFile.parentFile?.mkdirs()
    val tmp = File(file.path + ".tmp")
    tmp.writeText(text)
    check(tmp.renameTo(file)) { "cannot save spend total" } // rename over an existing file is atomic on Android and Linux
}

/**
 * [calls] with the tokens and cost of the call handed to [onCall] once: the endpoint's numbers, missing token counts filled in from text
 * length (4 characters per token is an assumption, not a measurement). A call that failed counts only if some text had arrived, a
 * cancelled call always, because the question was most likely sent and its input is billed.
 */
private fun counted(req: ModelRequest, calls: Flow<ModelDelta>, onCall: (inTok: Int, outTok: Int, cost: Double?) -> Unit): Flow<ModelDelta> = flow {
    var sawChars = 0
    var ended = false
    var cancelled = false
    val estIn = (req.system.length + req.messages.sumOf { it.text.length }) / 4
    try {
        emitAll(calls.onEach {
            when (it) {
                is ModelDelta.Text -> sawChars += it.text.length
                // An endpoint that sends no usage (some drop stream_options) must still be counted, from text length.
                is ModelDelta.End -> { ended = true; onCall(it.inputTokens ?: estIn, it.outputTokens ?: (sawChars / 4), it.costUsd) }
            }
        })
    } catch (e: CancellationException) {
        cancelled = true
        throw e
    } finally {
        if (!ended && (sawChars > 0 || cancelled)) onCall(estIn, sawChars / 4, null)
    }
}

/**
 * Rupees for one US dollar: the RBI reference rate (published by FBIL) for 17 Dec 2026, 92.1442, as listed in the archive at
 * https://www.msei.in/markets/Currency/Historical-Data/RBIReferenceRateArchives.aspx (read 18 Dec 2026). Update it with its date.
 */
const val USD_TO_INR = 92.14

/** What [file] holds, as a guard with [capUsd] sees it. */
fun spendIn(file: File, capUsd: Double): SpendStatus = synchronized(lockFor(file)) { readLedger(file, capUsd).let { SpendStatus(it.usd, capUsd, it.unknownTokens, it.listed) } }

/** Model work for one app on this phone. [usd] adds up only what endpoints reported as `usage.cost`; [unpriced] counts the calls without it. */
@Serializable data class AppCost(val inTokens: Long = 0, val outTokens: Long = 0, val usd: Double = 0.0, val unpriced: Int = 0) {
    /** Rupees, only when every call reported its cost. */
    val inr: Double? get() = if (unpriced == 0) usd * USD_TO_INR else null
}

/**
 * Per-job totals of cloud calls, in [file] on this phone only. Job logs are shared with phones that run 0.2.0, which drop fields they
 * do not know and so would hash such an entry differently from the phone that wrote it.
 */
class JobSpend(private val file: File) {
    private val now = MutableStateFlow(runCatching { Json.decodeFromString<Map<String, AppCost>>(file.readText()) }.getOrDefault(emptyMap()))
    val costs: StateFlow<Map<String, AppCost>> = now

    /** [inner] with each cloud call counted for the job that [job] names when the call starts; null counts nothing. */
    fun meter(inner: ModelClient, job: () -> String?): ModelClient = object : ModelClient {
        override val name get() = inner.name
        override val local get() = inner.local
        override fun nameFor(req: ModelRequest) = inner.nameFor(req)
        override fun stream(req: ModelRequest): Flow<ModelDelta> = flow {
            val id = job()
            emitAll(if (id == null || inner.local) inner.stream(req) else counted(req, inner.stream(req)) { i, o, usd -> add(id, i, o, usd) })
        }
    }

    private fun add(job: String, inTok: Int, outTok: Int, usd: Double?) = synchronized(lockFor(file)) {
        val was = now.value[job] ?: AppCost()
        val all = now.value + (job to AppCost(was.inTokens + inTok, was.outTokens + outTok, was.usd + (usd ?: 0.0), was.unpriced + if (usd == null) 1 else 0))
        runCatching { writeAtomically(file, Json.encodeToString(all)) } // a full disk loses a figure, never the call
        now.value = all
    }
}
