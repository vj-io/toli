package dev.toli.core.model

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Money spent so far. [unknownTokens] counts tokens of calls whose cost had to be guessed with [ASSUMED_PRICE], so [usd] is then an estimate. */
data class SpendStatus(val usd: Double, val capUsd: Double, val unknownTokens: Long) {
    val costKnown get() = unknownTokens == 0L
}

/** For a model with no known price. Set high on purpose: a cap that counts nothing would never stop anything. */
val ASSUMED_PRICE = Price(inPerMTok = 5.0, outPerMTok = 25.0)

@Serializable private data class Ledger(val usd: Double = 0.0, val unknownTokens: Long = 0, val warnedAtCap: Double = 0.0)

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

    fun status(): SpendStatus = synchronized(lockFor(file)) { read().let { SpendStatus(it.usd, capUsd, it.unknownTokens) } }

    override fun stream(req: ModelRequest): Flow<ModelDelta> = flow {
        if (inner.local) { emitAll(inner.stream(req)); return@flow }
        val s = status()
        if (s.usd >= capUsd) {
            throw ModelError("Spend limit reached: \$${"%.2f".format(s.usd)} of \$${"%.2f".format(capUsd)} used. To go on, raise the limit under Cloud model in Choose a model.", retryable = false)
        }
        var sawChars = 0
        var ended = false
        var cancelled = false
        val estIn = (req.system.length + req.messages.sumOf { it.text.length }) / 4
        try {
            emitAll(inner.stream(req).onEach {
                when (it) {
                    is ModelDelta.Text -> sawChars += it.text.length
                    // An endpoint that sends no usage (some drop stream_options) must still be counted, from text length.
                    is ModelDelta.End -> { ended = true; charge(it.inputTokens ?: estIn, it.outputTokens ?: (sawChars / 4), it.costUsd) }
                }
            })
        } catch (e: CancellationException) {
            cancelled = true
            throw e
        } finally {
            if (!ended && (sawChars > 0 || cancelled)) charge(estIn, sawChars / 4, null)
        }
    }

    private fun Price.of(inTok: Int, outTok: Int) = inTok * inPerMTok / 1e6 + outTok * outPerMTok / 1e6

    private fun charge(inTok: Int, outTok: Int, cost: Double?) {
        var warn: SpendStatus? = null
        synchronized(lockFor(file)) {
            val l = read()
            val known = cost?.takeIf { it.isFinite() && it >= 0 } ?: prices()[name]?.of(inTok, outTok)
            var n = if (known != null) l.copy(usd = l.usd + known)
            else l.copy(usd = l.usd + ASSUMED_PRICE.of(inTok, outTok), unknownTokens = l.unknownTokens + inTok + outTok)
            if (n.usd >= 0.8 * capUsd && n.warnedAtCap != capUsd) {
                n = n.copy(warnedAtCap = capUsd)
                warn = SpendStatus(n.usd, capUsd, n.unknownTokens)
            }
            write(n)
        }
        warn?.let(onWarn)
    }

    /** No file means nothing spent yet. A file that cannot be read counts as the cap being reached, so a damaged record never reopens the budget. */
    private fun read(): Ledger =
        if (!file.exists()) Ledger() else runCatching { Json.decodeFromString<Ledger>(file.readText()) }.getOrElse { Ledger(usd = capUsd) }

    private fun write(l: Ledger) {
        file.absoluteFile.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(Json.encodeToString(Ledger.serializer(), l))
        check(tmp.renameTo(file)) { "cannot save spend total" } // rename over an existing file is atomic on Android and Linux
    }

    private companion object {
        val locks = ConcurrentHashMap<String, Any>()
        fun lockFor(f: File): Any = locks.computeIfAbsent(f.canonicalPath) { Any() }
    }
}
