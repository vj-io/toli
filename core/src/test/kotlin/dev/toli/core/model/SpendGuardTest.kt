package dev.toli.core.model

import java.io.File
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** Plays a script. Throws after the script like the real client does when the connection drops. */
internal class Scripted(override val name: String = "m", private val script: List<ModelDelta>, private val failAfter: Boolean = false, private val hang: Boolean = false) : ModelClient {
    override val local = false
    var calls = 0
    override fun stream(req: ModelRequest): Flow<ModelDelta> = flow {
        calls++
        for (d in script) emit(d)
        if (hang) kotlinx.coroutines.awaitCancellation()
        if (failAfter) throw ModelError("The connection to the model service was lost.", retryable = true)
    }
}

private val REQ = ModelRequest("s".repeat(40), listOf(ModelMessage("user", "u".repeat(40))))
private fun end(i: Int? = 10, o: Int? = 20, c: Double? = null) = ModelDelta.End(i, o, c)

class SpendGuardTest {
    private fun file() = File.createTempFile("spend", ".json").also { it.delete(); it.deleteOnExit() }
    private fun run(g: SpendGuard) = runBlocking { g.stream(REQ).toList() }

    @Test fun `adds reported cost and keeps the total across restarts`() {
        val f = file()
        run(SpendGuard(Scripted(script = listOf(end(c = 1.25))), 50.0, f))
        run(SpendGuard(Scripted(script = listOf(end(c = 0.75))), 50.0, f))
        assertEquals(2.0, SpendGuard(Scripted(script = emptyList()), 50.0, f).status().usd, 1e-9)
    }

    @Test fun `endpoint cost beats the price table, table beats unknown`() {
        val f = file()
        val prices = { mapOf("m" to Price(2.0, 10.0)) }
        run(SpendGuard(Scripted(script = listOf(end(1_000_000, 100_000, c = 0.01))), 50.0, f, prices))
        assertEquals(0.01, SpendGuard(Scripted(script = emptyList()), 50.0, f).status().usd, 1e-9)
        run(SpendGuard(Scripted(script = listOf(end(1_000_000, 100_000))), 50.0, f, prices))
        assertEquals(0.01 + 2.0 + 1.0, SpendGuard(Scripted(script = emptyList()), 50.0, f).status().usd, 1e-9)
    }

    @Test fun `the cap still stops calls when neither cost nor price is known`() {
        val f = file()
        run(SpendGuard(Scripted(script = listOf(end(100_000, 20_000))), 1.0, f)) // 0.5 + 0.5 dollars at the assumed price
        assertEquals(1.0, SpendGuard(Scripted(script = emptyList()), 1.0, f).status().usd, 1e-9)
        assertFailsWith<ModelError> { run(SpendGuard(Scripted(script = listOf(end(1, 1))), 1.0, f)) }
    }

    @Test fun `no cost and no price is charged at the assumed price and marked as a guess`() {
        val f = file()
        val g = SpendGuard(Scripted(script = listOf(end(100, 50))), 50.0, f)
        run(g)
        val s = g.status()
        assertEquals(100 * 5e-6 + 50 * 25e-6, s.usd, 1e-12); assertEquals(150L, s.unknownTokens); assertFalse(s.costKnown)
    }

    @Test fun `negative or non-finite cost is ignored`() {
        val f = file()
        val prices = { mapOf("m" to Price(1.0, 1.0)) }
        for (bad in listOf(-1.0, Double.NaN, Double.POSITIVE_INFINITY)) run(SpendGuard(Scripted(script = listOf(end(1_000_000, 0, c = bad))), 50.0, f, prices))
        assertEquals(3.0, SpendGuard(Scripted(script = emptyList()), 50.0, f).status().usd, 1e-9)
    }

    @Test fun `warning fires exactly once when crossing 80 percent`() {
        val f = file(); val warns = mutableListOf<SpendStatus>()
        fun g(cap: Double, c: Double) = SpendGuard(Scripted(script = listOf(end(c = c))), cap, f, onWarn = { warns += it })
        run(g(10.0, 7.9)); assertEquals(0, warns.size)
        run(g(10.0, 0.2)); assertEquals(1, warns.size)       // 8.1
        assertEquals(8.1, warns[0].usd, 1e-9)
        run(g(10.0, 0.5)); assertEquals(1, warns.size)       // 8.6, still the same warning
        run(g(100.0, 0.0)); assertEquals(1, warns.size)      // new cap, 8.6 is under 80 of 100
        run(g(10.0, 0.0)); assertEquals(1, warns.size)       // back to the old cap: already warned
    }

    @Test fun `refuses new calls at 100 percent and never calls the model`() {
        val f = file()
        val inner = Scripted(script = listOf(end(c = 5.0)))
        val g = SpendGuard(inner, 10.0, f)
        run(g); run(g)                                        // exactly at the cap now
        assertEquals(2, inner.calls)
        val e = assertFailsWith<ModelError> { run(g) }
        assertFalse(e.retryable)
        assertTrue("limit" in e.message!!.lowercase())
        assertEquals(2, inner.calls)
        // just under the cap still goes through
        val f2 = file(); val i2 = Scripted(script = listOf(end(c = 9.99)))
        run(SpendGuard(i2, 10.0, f2)); run(SpendGuard(i2, 10.0, f2)) // second call starts under the cap
        assertEquals(2, i2.calls)
        assertFailsWith<ModelError> { run(SpendGuard(i2, 10.0, f2)) }
    }

    @Test fun `raising the cap lets calls through again`() {
        val f = file(); val inner = Scripted(script = listOf(end(c = 10.0)))
        run(SpendGuard(inner, 10.0, f))
        assertFailsWith<ModelError> { run(SpendGuard(inner, 10.0, f)) }
        run(SpendGuard(inner, 20.0, f))
        assertEquals(2, inner.calls)
    }

    @Test fun `a call cut off after text is charged an estimate, before any text it is not`() {
        val f = file()
        val prices = { mapOf("m" to Price(1_000_000.0, 1_000_000.0)) } // one dollar per token makes the estimate visible
        val text = ModelDelta.Text("x".repeat(400)) // 100 estimated output tokens, 20 input
        assertFailsWith<ModelError> { run(SpendGuard(Scripted(script = listOf(text), failAfter = true), 1e9, f, prices)) }
        assertEquals(120.0, SpendGuard(Scripted(script = emptyList()), 1e9, f).status().usd, 1e-6)
        assertFailsWith<ModelError> { run(SpendGuard(Scripted(script = emptyList(), failAfter = true), 1e9, f, prices)) }
        assertEquals(120.0, SpendGuard(Scripted(script = emptyList()), 1e9, f).status().usd, 1e-6)
    }

    @Test fun `cancelling before any text charges the input`() {
        val f = file()
        val prices = { mapOf("m" to Price(1_000_000.0, 0.0)) }
        val g = SpendGuard(Scripted(script = emptyList(), hang = true), 1e9, f, prices)
        runBlocking { withTimeoutOrNull(100) { g.stream(REQ).collect {} } } // a peer that cancels at once must not make calls free
        assertEquals(20.0, g.status().usd, 1e-6)
    }

    @Test fun `cancelling after text still charges`() {
        val f = file()
        val prices = { mapOf("m" to Price(1_000_000.0, 0.0)) }
        val g = SpendGuard(Scripted(script = listOf(ModelDelta.Text("abcd")), hang = true), 1e9, f, prices)
        runBlocking { g.stream(REQ).first() }                // first() cancels the rest
        assertEquals(20.0, g.status().usd, 1e-6)             // 80 input characters at 4 per token
    }

    @Test fun `an unreadable record counts as cap reached`() {
        val f = file(); f.writeText("{not json")
        val inner = Scripted(script = listOf(end(c = 1.0)))
        assertFailsWith<ModelError> { run(SpendGuard(inner, 10.0, f)) }
        assertEquals(0, inner.calls)
    }

    @Test fun `local models are not metered`() {
        val local = object : ModelClient { override val name = "l"; override val local = true
            override fun stream(req: ModelRequest) = flow<ModelDelta> { emit(end(c = 99.0)) } }
        val f = file()
        run(SpendGuard(local, 1.0, f)); run(SpendGuard(local, 1.0, f))
        assertFalse(f.exists())
    }

    @Test fun `two guards on one file never lose an update under threads`() {
        val f = file(); val n = 8; val per = 50
        val start = CountDownLatch(1)
        val ts = (1..n).map { thread { start.await(); val g = SpendGuard(Scripted(script = listOf(end(c = 0.01))), 1e9, f); repeat(per) { run(g) } } }
        start.countDown(); ts.forEach { it.join(20_000) }
        assertEquals(n * per * 0.01, SpendGuard(Scripted(script = emptyList()), 1e9, f).status().usd, 1e-6)
    }

    @Test fun `through the real client against a local server, usage cost is what is added`() {
        val body = "data: {\"choices\":[{\"delta\":{\"content\":\"hi\"},\"finish_reason\":\"stop\"}]}\n\n" +
            "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":3,\"completion_tokens\":1,\"cost\":0.0123}}\n\ndata: [DONE]\n\n"
        TestServer { Resp(200, body, mapOf("Content-Type" to "text/event-stream")) }.use { s ->
            val f = file()
            val g = SpendGuard(OpenAiClient(s.url, "m", { "k" }, debugBuild = true), 50.0, f)
            assertEquals("hi", run(g).filterIsInstance<ModelDelta.Text>().single().text)
            assertEquals(0.0123, g.status().usd, 1e-9)
        }
    }
}

class SpendGuardMissingUsageTest {
    private fun file() = File.createTempFile("spend", ".json").also { it.delete(); it.deleteOnExit() }
    private val req = ModelRequest("s".repeat(40), listOf(ModelMessage("user", "u".repeat(40))))

    @Test fun `End with no usage at all is still counted, priced from text length`() {
        val f = file()
        val prices = { mapOf("m" to Price(1_000_000.0, 1_000_000.0)) } // a dollar per token
        val g = SpendGuard(Scripted(script = listOf(ModelDelta.Text("x".repeat(400)), ModelDelta.End())), 1e9, f, prices)
        runBlocking { g.stream(req).toList() }
        assertEquals(120.0, g.status().usd, 1e-6) // 80 input characters and 400 output characters at 4 per token
    }

    @Test fun `End with no usage and no price is counted as unknown tokens`() {
        val f = file()
        val g = SpendGuard(Scripted(script = listOf(ModelDelta.Text("x".repeat(400)), ModelDelta.End())), 1e9, f)
        runBlocking { g.stream(req).toList() }
        assertFalse(g.status().costKnown); assertEquals(120L, g.status().unknownTokens)
    }
}
