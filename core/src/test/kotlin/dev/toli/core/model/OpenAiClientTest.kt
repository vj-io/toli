package dev.toli.core.model

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

private const val KEY = "sk-test-SECRETKEY123"
private val REQ = ModelRequest("be brief", listOf(ModelMessage("user", "hi")))

private fun chunk(content: String?, finish: String? = null, usage: String? = null): String {
    val delta = if (content == null) "{}" else """{"content":${Json.encodeToString(kotlinx.serialization.serializer<String>(), content)}}"""
    val fin = if (finish == null) "null" else "\"$finish\""
    return """{"choices":[{"delta":$delta,"finish_reason":$fin}]${if (usage != null) ",\"usage\":$usage" else ""}}"""
}
private fun ev(json: String) = "data: $json\n\n"
private val STREAM = mapOf("Content-Type" to "text/event-stream")

private fun client(s: TestServer, json: Boolean = false, stallMs: Int = 5_000, tries: Int = 3) =
    OpenAiClient(s.url + "/v1/", "test-model", { KEY }, debugBuild = true, stallMs = stallMs, backoffMs = 10, maxTries = tries)

private suspend fun OpenAiClient.all(req: ModelRequest = REQ) = stream(req).toList()
private fun List<ModelDelta>.text() = filterIsInstance<ModelDelta.Text>().joinToString("") { it.text }
private fun List<ModelDelta>.end() = last() as ModelDelta.End
private fun errOf(block: suspend () -> Unit): ModelError = assertFailsWith { runBlocking { block() } }

class OpenAiClientTest {
    @Test fun `parses events split at any byte, comments, usage chunk and DONE`() {
        val wire = ": keep-alive\n\n" + ev(chunk("Hel")) + ev(chunk("lo é")) + ev(chunk(null, "stop")) +
            ev("""{"choices":[],"usage":{"prompt_tokens":12,"completion_tokens":3,"cost":0.00042}}""") + "data: [DONE]\n\n"
        val bytes = wire.toByteArray()
        // cut at every offset: the same text must come out whichever way TCP splits the stream
        for (cut in listOf(1, 2, 7, 20, 33, 60, bytes.size - 5)) {
            TestServer { Resp(headers = STREAM, pieces = listOf(bytes.copyOfRange(0, cut), bytes.copyOfRange(cut, bytes.size))) }.use { s ->
                val out = runBlocking { client(s).all() }
                assertEquals("Hello é", out.text(), "cut at $cut")
                assertEquals(ModelDelta.End(12, 3, 0.00042, false), out.end())
            }
        }
    }

    @Test fun `last event without final newline and without DONE is accepted`() {
        TestServer { Resp(headers = STREAM, pieces = listOf((ev(chunk("ok")) + "data: " + chunk(null, "stop")).toByteArray())) }.use { s ->
            val out = runBlocking { client(s).all() }
            assertEquals("ok", out.text())
            assertEquals(ModelDelta.End(null, null, null, false), out.end())
        }
    }

    @Test fun `stream cut before any finish marker is an error`() {
        TestServer { Resp(headers = STREAM, pieces = listOf(ev(chunk("par")).toByteArray())) }.use { s ->
            val e = errOf { client(s).all() }
            assertTrue(e.retryable)
            assertContains(e.message!!, "early")
        }
    }

    @Test fun `finish reason length sets cutOff`() {
        TestServer { Resp(headers = STREAM, pieces = listOf((ev(chunk("x", "length")) + "data: [DONE]\n\n").toByteArray())) }.use { s ->
            assertTrue(runBlocking { client(s).all() }.end().cutOff)
        }
    }

    @Test fun `endpoint that ignores stream and returns plain json`() {
        val body = """
            {
              "choices": [ { "message": { "role": "assistant", "content": "plain answer" }, "finish_reason": "stop" } ],
              "usage": { "prompt_tokens": 5, "completion_tokens": 2, "cost": 0.5 }
            }"""
        TestServer { Resp(200, body, mapOf("Content-Type" to "application/json")) }.use { s ->
            val out = runBlocking { client(s).all() }
            assertEquals("plain answer", out.text())
            assertEquals(ModelDelta.End(5, 2, 0.5, false), out.end())
        }
    }

    @Test fun `request carries key, model, stream usage and json mode`() {
        TestServer { Resp(headers = STREAM, pieces = listOf((ev(chunk("a", "stop")) + "data: [DONE]\n").toByteArray())) }.use { s ->
            runBlocking { client(s).all(REQ.copy(json = true, temperature = 0.3, maxTokens = 99)) }
            val r = s.requests.single()
            assertEquals("/v1/chat/completions", r.path)
            assertEquals("Bearer $KEY", r.headers["authorization"])
            val b = Json.parseToJsonElement(r.body).jsonObject
            assertEquals("\"test-model\"", b["model"].toString())
            assertEquals("true", b["stream"].toString())
            assertEquals("true", b["stream_options"]!!.jsonObject["include_usage"].toString())
            assertEquals("\"json_object\"", b["response_format"]!!.jsonObject["type"].toString())
            assertEquals("99", b["max_tokens"].toString())
            assertEquals("system", b["messages"]!!.toString().substringAfter("\"role\":\"").substringBefore("\""))
        }
    }

    private fun adaptCase(rejects: String, expectGone: String, expectNow: String? = null, req: ModelRequest = REQ) {
        var first = true
        TestServer { r ->
            val body = Json.parseToJsonElement(r.body).jsonObject
            if (rejects in body && first) { first = false; Resp(400, """{"error":{"message":"Unsupported parameter: '$rejects' ... use max_completion_tokens"}}""") }
            else Resp(headers = STREAM, pieces = listOf((ev(chunk("ok", "stop")) + "data: [DONE]\n").toByteArray()))
        }.use { s ->
            val c = client(s)
            assertEquals("ok", runBlocking { c.all(req) }.text())
            assertEquals(2, s.requests.size)
            val retry = Json.parseToJsonElement(s.requests[1].body).jsonObject
            assertFalse(expectGone in retry, "$expectGone must be gone from the retry")
            if (expectNow != null) assertTrue(expectNow in retry)
            // remembered: the next call on this client goes out right the first time
            runBlocking { c.all(req) }
            assertEquals(3, s.requests.size)
            assertFalse(expectGone in Json.parseToJsonElement(s.requests[2].body).jsonObject)
        }
    }

    @Test fun `400 naming response_format retries once without it and remembers`() = adaptCase("response_format", "response_format", req = REQ.copy(json = true))
    @Test fun `400 naming max_tokens switches to max_completion_tokens and remembers`() = adaptCase("max_tokens", "max_tokens", "max_completion_tokens")
    @Test fun `400 naming temperature drops temperature and remembers`() = adaptCase("temperature", "temperature")
    @Test fun `400 naming stream_options drops it`() = adaptCase("stream_options", "stream_options")

    @Test fun `400 that names nothing we sent is an error, not a loop`() {
        TestServer { Resp(400, """{"error":{"message":"context too long SECRETBODY"}}""") }.use { s ->
            val e = errOf { client(s).all() }
            assertFalse(e.retryable)
            assertContains(e.message!!, "400")
            assertFalse("SECRETBODY" in e.message!!)
            assertEquals(1, s.requests.size)
        }
    }

    @Test fun `error statuses become plain messages that never hold the key or the body`() {
        val cases = mapOf(401 to "key", 403 to "key", 402 to "credit", 404 to "not found")
        for ((code, word) in cases) {
            TestServer { Resp(code, """{"error":"SECRETBODY $KEY"}""") }.use { s ->
                val e = errOf { client(s).all() }
                assertTrue(word in e.message!!.lowercase(), "status $code: ${e.message}")
                assertFalse(e.retryable)
                assertFalse("SECRETBODY" in e.message!! || KEY in e.message!! || e.cause?.message?.contains(KEY) == true)
                assertEquals(1, s.requests.size, "status $code must not retry")
            }
        }
    }

    @Test fun `429 honours Retry-After then succeeds`() {
        var n = 0
        TestServer { if (n++ == 0) Resp(429, "{}", mapOf("Retry-After" to "1")) else Resp(headers = STREAM, pieces = listOf((ev(chunk("fine", "stop")) + "data: [DONE]\n").toByteArray())) }.use { s ->
            val t0 = System.nanoTime()
            assertEquals("fine", runBlocking { client(s).all() }.text())
            val ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)
            assertTrue(ms >= 1000, "waited only $ms ms")
            assertEquals(2, s.requests.size)
        }
    }

    @Test fun `429 gives up after 3 tries`() {
        TestServer { Resp(429, "{}", mapOf("Retry-After" to "0")) }.use { s ->
            val e = errOf { client(s).all() }
            assertTrue(e.retryable)
            assertContains(e.message!!, "Too many requests")
            assertEquals(3, s.requests.size)
        }
    }

    @Test fun `a used up limit is named, also when it comes inside the stream`() {
        val body = """{"error":{"message":"You exceeded your current quota $KEY","code":"insufficient_quota"}}"""
        TestServer { Resp(429, body, mapOf("Retry-After" to "0")) }.use { s ->
            val e = errOf { client(s).all() }
            assertContains(e.message!!, "used up"); assertFalse(e.retryable); assertFalse(KEY in e.message!!)
            assertEquals(3, s.requests.size, "some services call a short pause a quota, so it still tries again")
        }
        TestServer { Resp(headers = STREAM, pieces = listOf(ev("""{"error":{"message":"You've hit your usage limit."}}""").toByteArray())) }.use { s ->
            val e = errOf { client(s).all() }
            assertContains(e.message!!, "used up"); assertFalse(e.retryable)
        }
        TestServer { Resp(headers = STREAM, pieces = listOf(ev("""{"error":{"message":"Overloaded"}}""").toByteArray())) }.use { s ->
            val e = errOf { client(s).all() }
            assertContains(e.message!!, "reported an error"); assertTrue(e.retryable)
        }
    }

    @Test fun `5xx is retried and then succeeds`() {
        var n = 0
        TestServer { if (n++ < 2) Resp(503, "{}") else Resp(headers = STREAM, pieces = listOf((ev(chunk("back", "stop")) + "data: [DONE]\n").toByteArray())) }.use { s ->
            assertEquals("back", runBlocking { client(s).all() }.text())
            assertEquals(3, s.requests.size)
        }
    }

    @Test fun `5xx that never clears is a retryable trouble error after 3 tries`() {
        TestServer { Resp(500, "{}") }.use { s ->
            val e = errOf { client(s).all() }
            assertTrue(e.retryable); assertContains(e.message!!, "trouble"); assertEquals(3, s.requests.size)
        }
    }

    @Test fun `no network is its own message`() {
        val dead = TestServer { Resp() }.also { it.close() }
        val e = errOf { OpenAiClient(dead.url, "m", { KEY }, debugBuild = true, backoffMs = 1).all() }
        assertTrue(e.retryable); assertContains(e.message!!, "No network")
    }

    @Test fun `cancelling the collector closes the connection at once`() {
        TestServer { Resp(headers = STREAM, pieces = listOf(ev(chunk("first")).toByteArray()), hang = true) }.use { s ->
            val t0 = System.nanoTime()
            runBlocking { client(s).stream(REQ).first() } // first() cancels the rest; the stall timeout here is 5 s
            val ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)
            assertTrue(ms < 2000, "cancel took $ms ms: it waited for the read timeout instead of closing the socket")
            assertTrue(s.clientClosed.await(2, TimeUnit.SECONDS), "server never saw the socket close")
        }
    }

    @Test fun `45 second stall rule fires (shortened) as an error`() {
        TestServer { Resp(headers = STREAM, pieces = listOf(ev(chunk("a")).toByteArray()), hang = true) }.use { s ->
            val t0 = System.nanoTime()
            val e = errOf { client(s, stallMs = 300).all() }
            assertTrue(e.retryable); assertContains(e.message!!, "stopped sending")
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0) < 3000)
        }
    }

    @Test fun `keep-alive lines alone do not hold a job for ever`() {
        TestServer { Resp(headers = STREAM, pieces = List(50) { ": keep-alive\n\n".toByteArray() }, gapMs = 100, hang = true) }.use { s ->
            val t0 = System.nanoTime()
            val e = errOf { client(s, stallMs = 300).all() }
            assertTrue(e.retryable); assertContains(e.message!!, "stopped sending")
            val ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)
            assertTrue(ms in 600..4000, "gave up after $ms ms")
        }
    }

    @Test fun `a key with control or non-ASCII characters is refused before sending and never quoted`() {
        TestServer { Resp() }.use { s ->
            for (bad in listOf("abc\ndef", "abc\r\nX-Evil: 1", "k\u00e9y", "ab cd")) {
                val c = OpenAiClient(s.url, "m", { bad }, debugBuild = true)
                val e = errOf { c.all() }
                assertFalse(e.retryable); assertContains(e.message!!, "not allowed")
                assertFalse("abc" in e.message!! || "evil" in e.message!!.lowercase())
            }
            assertEquals(0, s.requests.size)
            // surrounding whitespace is trimmed, not rejected
            val ok = TestServer { Resp(headers = STREAM, pieces = listOf((ev(chunk("a", "stop")) + "data: [DONE]\n").toByteArray())) }
            ok.use { o -> runBlocking { OpenAiClient(o.url, "m", { "  tok  \n" }, debugBuild = true).all() }; assertEquals("Bearer tok", o.requests.single().headers["authorization"]) }
        }
    }

    @Test fun `address rules`() {
        fun make(u: String, debug: Boolean) = OpenAiClient(u, "m", { "" }, debugBuild = debug)
        make("https://api.example.com/v1", false)
        make("http://localhost:8080/v1", true)
        make("http://127.0.0.1:1/v1", true)
        for ((u, d) in listOf("http://api.example.com/v1" to true, "http://localhost:8080" to false, "http://127.0.0.1:1" to false,
            "http://localhost.evil.com/v1" to true, "ftp://x" to true, "" to true, "https://" to false, "http://127.0.0.1.evil.com" to true)) {
            assertFailsWith<ModelError>("$u debug=$d") { make(u, d) }
        }
    }

    @Test fun `listModels tolerates missing fields`() {
        val body = """{"data":[{"id":"a/b","pricing":{"prompt":"0.000001","completion":"0.000004"}},{"id":"c"},{"name":"no id"},{"id":""},7,{"id":"d","pricing":{"prompt":"free"}}]}"""
        TestServer { Resp(200, body) }.use { s ->
            val l = runBlocking { client(s).listModels() }
            assertEquals(listOf("a/b", "c", "d"), l.map { it.id })
            val p = assertNotNull(l[0].price)
            assertEquals(1.0, p.inPerMTok, 1e-9); assertEquals(4.0, p.outPerMTok, 1e-9)
            assertNull(l[1].price); assertNull(l[2].price)
            assertEquals("/v1/models", s.requests.single().path)
        }
        TestServer { Resp(200, "[{\"id\":\"x\"}]") }.use { s -> assertEquals(listOf("x"), runBlocking { client(s).listModels() }.map { it.id }) }
        TestServer { Resp(200, "{}") }.use { s -> assertEquals(emptyList(), runBlocking { client(s).listModels() }) }
        TestServer { Resp(401, "{}") }.use { s -> assertContains(errOf { client(s).listModels() }.message!!, "key") }
    }
}
