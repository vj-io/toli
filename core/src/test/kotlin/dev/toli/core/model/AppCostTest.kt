package dev.toli.core.model

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

private val ASK = ModelRequest("s".repeat(40), listOf(ModelMessage("user", "u".repeat(40)))) // 80 characters: 20 tokens by the text rule
private fun ModelClient.ask() = runBlocking { stream(ASK).toList() }
private fun end(i: Int? = 100, o: Int? = 20, c: Double? = 0.5) = ModelDelta.End(i, o, c)

private object OnThePhone : ModelClient {
    override val name = "gemma"
    override val local = true
    override fun stream(req: ModelRequest): Flow<ModelDelta> = flow { emit(ModelDelta.End(5, 5, null)) }
}

class AppCostTest {
    private fun file() = File.createTempFile("costs", ".json").also { it.delete(); it.deleteOnExit() }

    @Test fun `reported cost and tokens add up per app, in rupees only when every call had a cost`() {
        val spend = JobSpend(file())
        var job: String? = "a"
        val m = spend.meter(Scripted(script = listOf(ModelDelta.Text("hi"), end())), { job })
        m.ask(); m.ask()
        job = "b"; m.ask()
        assertEquals(AppCost(200, 40, 1.0, 0), spend.costs.value["a"])
        assertEquals(1.0 * USD_TO_INR, spend.costs.value.getValue("a").inr!!, 1e-9)
        spend.meter(Scripted(script = listOf(end(10, 5, null))), { "b" }).ask()
        assertEquals(AppCost(110, 25, 0.5, 1), spend.costs.value["b"])
        assertNull(spend.costs.value.getValue("b").inr, "one call without a cost: tokens, not rupees")
    }

    @Test fun `an endpoint that sends no usage is counted in tokens from the text`() {
        val spend = JobSpend(file())
        spend.meter(Scripted(script = listOf(ModelDelta.Text("x".repeat(80)), ModelDelta.End())), { "a" }).ask()
        assertEquals(AppCost(20, 20, 0.0, 1), spend.costs.value["a"])
    }

    @Test fun `a stopped call still counts, the model on the phone and calls for no app do not`() {
        val spend = JobSpend(file())
        runBlocking { spend.meter(Scripted(script = listOf(ModelDelta.Text("x".repeat(40))), hang = true), { "a" }).stream(ASK).take(1).toList() }
        assertEquals(AppCost(20, 10, 0.0, 1), spend.costs.value["a"])
        spend.meter(OnThePhone, { "a" }).ask()
        spend.meter(Scripted(script = listOf(end())), { null }).ask()
        assertEquals(mapOf("a" to AppCost(20, 10, 0.0, 1)), spend.costs.value)
    }

    @Test fun `the totals survive a restart, a damaged file starts from nothing`() {
        val f = file()
        JobSpend(f).meter(Scripted(script = listOf(end())), { "a" }).ask()
        assertEquals(AppCost(100, 20, 0.5, 0), JobSpend(f).costs.value["a"])
        f.writeText("{not json")
        assertEquals(emptyMap(), JobSpend(f).costs.value)
    }

    /** In the shape OpenRouter documents for a streamed answer with usage accounting: a comment line, chunks, then usage with cost. Not captured from the contest gateway. */
    @Test fun `the cost a gateway reports reaches the app`() {
        val ev = { json: String -> "data: $json\n\n" }
        val wire = ": OPENROUTER PROCESSING\n\n" +
            ev("""{"id":"gen-1","object":"chat.completion.chunk","model":"z-ai/glm-5.3-flash","choices":[{"index":0,"delta":{"role":"assistant","content":"Bengaluru"},"finish_reason":null}]}""") +
            ev("""{"id":"gen-1","object":"chat.completion.chunk","model":"z-ai/glm-5.3-flash","choices":[{"index":0,"delta":{"role":"assistant","content":""},"finish_reason":"stop"}],"usage":{"prompt_tokens":23,"completion_tokens":4,"total_tokens":27,"cost":0.0000017,"prompt_tokens_details":{"cached_tokens":0}}}""") +
            "data: [DONE]\n\n"
        TestServer { Resp(headers = mapOf("Content-Type" to "text/event-stream"), pieces = listOf(wire.toByteArray())) }.use { s ->
            val spend = JobSpend(file())
            spend.meter(OpenAiClient(s.url + "/v1", "z-ai/glm-5.3-flash", { "k" }, debugBuild = true), { "a" }).ask()
            assertEquals(AppCost(23, 4, 0.0000017, 0), spend.costs.value["a"])
        }
    }

    @Test fun `spent so far is what the guards wrote`() {
        val f = file()
        assertEquals(SpendStatus(0.0, 10.0, 0), spendIn(f, 10.0))
        runBlocking { SpendGuard(Scripted(script = listOf(end(c = 1.25))), 10.0, f).stream(ASK).toList() }
        runBlocking { SpendGuard(Scripted(script = listOf(end(1_000, 1_000, null))), 10.0, f).stream(ASK).toList() }
        val s = spendIn(f, 10.0)
        assertEquals(1.25 + ASSUMED_PRICE.inPerMTok / 1_000 + ASSUMED_PRICE.outPerMTok / 1_000, s.usd, 1e-9)
        assertEquals(10.0 to 2_000L, s.capUsd to s.unknownTokens)
        f.writeText("{not json")
        assertEquals(10.0, spendIn(f, 10.0).usd, "a damaged record counts as the cap reached, as in the guard")
    }

    @Test fun `spend priced from the service's list counts as estimated`() {
        val f = file()
        runBlocking { SpendGuard(Scripted(script = listOf(end(c = 1.25))), 10.0, f).stream(ASK).toList() }
        assertEquals(false, spendIn(f, 10.0).estimated)
        runBlocking { SpendGuard(Scripted(script = listOf(end(1_000, 1_000, null))), 10.0, f, { mapOf("m" to Price(1.0, 2.0)) }).stream(ASK).toList() }
        val s = spendIn(f, 10.0)
        assertEquals(1.25 + 0.001 + 0.002, s.usd, 1e-9)
        assertEquals(0L to true, s.unknownTokens to s.estimated)
    }

    /** Runs only when TOLI_STANDIN_URL names a stand-in server, for example http://127.0.0.1:8792/v1. They send no usage. */
    @Test fun `a stand-in server that sends no usage is counted in tokens`() {
        val url = System.getenv("TOLI_STANDIN_URL") ?: return
        val spend = JobSpend(file())
        val out = spend.meter(OpenAiClient(url, "scripted", { "" }, debugBuild = true, stallMs = 60_000), { "a" }).ask()
        val text = out.filterIsInstance<ModelDelta.Text>().sumOf { it.text.length }
        val cost = spend.costs.value.getValue("a")
        println("STANDIN $url: ${text} characters, $cost")
        assertEquals(AppCost(20, (text / 4).toLong(), 0.0, 1), cost)
        assertTrue(text > 0)
        assertNull(cost.inr)
    }
}
