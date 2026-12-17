package dev.toli.core.model

import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** One model offered by an endpoint. Prices are US dollars per million tokens when the endpoint lists them. */
data class ModelInfo(val id: String, val price: Price? = null)
data class Price(val inPerMTok: Double, val outPerMTok: Double)

const val LIMIT_REACHED = "The limit or credit of the model service is used up. Try again later or choose another model."
private val USED_UP = Regex("usage.?limit|quota|insufficient|credit|billing", RegexOption.IGNORE_CASE)
private fun usedUp(body: String) = USED_UP.containsMatchIn(body)
const val KEY_REFUSED = "The API key was refused. Check the key."

/** An endpoint on this same device or, over `adb reverse`, on the developer's computer. Costs nothing and may use plain http in a debug build. */
fun isLoopback(baseUrl: String) = runCatching { URI(baseUrl.trim()).host }.getOrNull() in setOf("localhost", "127.0.0.1")

/**
 * Any OpenAI-compatible `/chat/completions` endpoint. The key is read from [key] on every call and never logged or put in an error.
 * Parameters an endpoint rejects (response_format, temperature, stream_options, max_tokens vs max_completion_tokens) are dropped
 * after one 400 that names them, and the choice is remembered for this client.
 */
class OpenAiClient(
    baseUrl: String,
    private val model: String,
    private val key: () -> String,
    debugBuild: Boolean = false,
    private val stallMs: Int = 120_000,
    private val connectMs: Int = 15_000,
    private val maxTries: Int = 3,
    private val backoffMs: Long = 1_000,
) : ModelClient {
    private val base = baseUrl.trim().trimEnd('/')
    override val name get() = model
    override val local get() = false

    private val dropped = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var tokensField = "max_tokens"

    init {
        val u = runCatching { URI(base) }.getOrNull()
        val ok = u?.scheme == "https" && !u.host.isNullOrEmpty() || debugBuild && u?.scheme == "http" && isLoopback(base)
        if (!ok) throw ModelError("The model address must start with https://.", retryable = false)
    }

    override fun stream(req: ModelRequest): Flow<ModelDelta> = channelFlow {
        val active = AtomicReference<HttpURLConnection?>()
        val worker = launch(Dispatchers.IO) {
            // Once cancelled, the error from the socket we closed ourselves is not news.
            try { run(req, active) { send(it) } } catch (e: ModelError) { if (isActive) throw e }
        }
        // A blocked socket read ignores coroutine cancellation; closing the socket is what stops it.
        try { worker.join() } finally { active.get()?.disconnect() }
    }

    /** Models for a settings picker. Entries without an id are skipped. */
    suspend fun listModels(): List<ModelInfo> = withContext(Dispatchers.IO) {
        val active = AtomicReference<HttpURLConnection?>()
        val conn = try { open("/models", null, active) } catch (e: Rejected) {
            throw ModelError("The model service rejected the request (HTTP ${e.code}).", retryable = false)
        }
        val text = try { conn.readText() } catch (e: IOException) {
            throw ModelError("The connection to the model service was lost.", retryable = true)
        } finally { conn.disconnect() }
        val root = runCatching { Json.parseToJsonElement(text) }.getOrNull()
        val items = (root as? JsonArray) ?: (root as? JsonObject)?.get("data") as? JsonArray ?: JsonArray(emptyList())
        items.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val id = (o["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val p = o["pricing"] as? JsonObject
            val pin = (p?.get("prompt") as? JsonPrimitive)?.doubleOrNull
            val pout = (p?.get("completion") as? JsonPrimitive)?.doubleOrNull
            ModelInfo(id, if (pin != null && pout != null && pin >= 0 && pout >= 0) Price(pin * 1e6, pout * 1e6) else null)
        }
    }

    private fun body(req: ModelRequest): String = buildJsonObject {
        put("model", model)
        put("messages", buildJsonArray {
            if (req.system.isNotBlank()) add(buildJsonObject { put("role", "system"); put("content", req.system) })
            req.messages.forEach { m -> add(buildJsonObject { put("role", m.role); put("content", m.text) }) }
        })
        put("stream", true)
        if ("stream_options" !in dropped) putJsonObject("stream_options") { put("include_usage", true) }
        if ("temperature" !in dropped) put("temperature", req.temperature)
        put(tokensField, req.maxTokens)
        if (req.json && "response_format" !in dropped) putJsonObject("response_format") { put("type", "json_object") }
    }.toString()

    /** Reacts to a 400 whose body names a parameter we sent. Returns true when something changed and a retry makes sense. */
    private fun adapt(req: ModelRequest, errorBody: String): Boolean {
        val b = errorBody.lowercase()
        for (f in listOf("stream_options", "temperature", "response_format")) {
            val sent = when (f) { "response_format" -> req.json; else -> true }
            if (sent && f !in dropped && f in b) { dropped += f; return true }
        }
        if (tokensField in b) {
            tokensField = if (tokensField == "max_tokens") "max_completion_tokens" else "max_tokens"
            return true
        }
        return false
    }

    private suspend fun run(req: ModelRequest, active: AtomicReference<HttpURLConnection?>, emit: suspend (ModelDelta) -> Unit) {
        var adaptations = 0
        var conn: HttpURLConnection
        while (true) {
            try {
                conn = open("/chat/completions", { body(req) }, active)
                break
            } catch (e: Rejected) {
                if (adaptations++ < 4 && adapt(req, e.body)) continue
                throw ModelError("The model service rejected the request (HTTP ${e.code}).", retryable = false)
            }
        }
        val rd = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8))
        var finish: String? = null
        var done = false
        var inTok: Int? = null
        var outTok: Int? = null
        var cost: Double? = null
        var sawEvent = false
        val plain = StringBuilder()

        suspend fun chunk(json: String, isMessage: Boolean) {
            val o = try { Json.parseToJsonElement(json) as? JsonObject } catch (e: Exception) { null }
                ?: throw ModelError("The model service sent a reply that could not be read.", retryable = true)
            (o["error"] as? JsonObject)?.let { throw if (usedUp(it.toString())) ModelError(LIMIT_REACHED, retryable = false) else ModelError("The model service reported an error while answering.", retryable = true) }
            (o["usage"] as? JsonObject)?.let { u ->
                inTok = (u["prompt_tokens"] as? JsonPrimitive)?.intOrNull ?: inTok
                outTok = (u["completion_tokens"] as? JsonPrimitive)?.intOrNull ?: outTok
                cost = (u["cost"] as? JsonPrimitive)?.doubleOrNull ?: cost
            }
            val c = (o["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return
            val piece = ((c[if (isMessage) "message" else "delta"] as? JsonObject)?.get("content") as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
            if (!piece.isNullOrEmpty()) emit(ModelDelta.Text(piece))
            (c["finish_reason"] as? JsonPrimitive)?.contentOrNull?.let { finish = it }
        }

        // Keep-alive lines reset the socket's timeout, so a service that hangs behind them needs its own, longer limit.
        val quietMs = 2L * stallMs
        var heard = System.nanoTime()
        try {
            while (true) {
                val line = rd.readLine() ?: break
                if ((System.nanoTime() - heard) / 1_000_000 > quietMs) throw ModelError("The model service stopped sending data for ${quietMs / 1000} seconds.", retryable = true)
                when {
                    line.startsWith("data:") -> {
                        sawEvent = true
                        heard = System.nanoTime()
                        val p = line.substring(5).trim()
                        if (p == "[DONE]") { done = true; break }
                        if (p.isNotEmpty()) chunk(p, false)
                    }
                    line.startsWith(":") || line.isBlank() || line.startsWith("event:") || line.startsWith("id:") || line.startsWith("retry:") -> {}
                    else -> plain.append(line).append('\n')
                }
            }
            if (!sawEvent && plain.isNotBlank()) { chunk(plain.toString(), true); done = true }
        } catch (e: SocketTimeoutException) {
            throw ModelError("The model service stopped sending data for ${stallMs / 1000} seconds.", retryable = true)
        } catch (e: IOException) {
            throw ModelError("The connection to the model service was lost.", retryable = true)
        } finally {
            conn.disconnect()
        }
        if (!done && finish == null) throw ModelError("The model service ended the answer early.", retryable = true)
        emit(ModelDelta.End(inTok, outTok, cost?.takeIf { it.isFinite() && it >= 0 }, cutOff = finish == "length"))
    }

    private class Rejected(val code: Int, val body: String) : Exception()

    /** Opens a successful response, retrying 429 and 5xx up to [maxTries]. A 400 throws [Rejected] so the caller can adapt. */
    private suspend fun open(path: String, body: (() -> String)?, active: AtomicReference<HttpURLConnection?>): HttpURLConnection {
        var attempt = 0
        while (true) {
            attempt++
            val k = key().trim()
            // Header values with control or non-ASCII characters make the JDK throw an error that quotes the value.
            if (k.any { it.code !in 0x21..0x7e }) throw ModelError("The API key contains characters that are not allowed. Enter it again in Settings.", retryable = false)
            val conn = URL(base + path).openConnection() as HttpURLConnection
            active.set(conn)
            try {
                conn.connectTimeout = connectMs
                conn.readTimeout = stallMs
                conn.setRequestProperty("Accept", if (body == null) "application/json" else "text/event-stream, application/json")
                if (k.isNotEmpty()) conn.setRequestProperty("Authorization", "Bearer $k")
                if (body != null) {
                    conn.requestMethod = "POST"
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.outputStream.use { it.write(body().toByteArray()) }
                }
                val code = conn.responseCode
                if (code in 200..299) return conn
                val err = runCatching { conn.errorStream?.use { it.readUpTo(8192) } }.getOrNull().orEmpty()
                val retryAfter = conn.getHeaderField("Retry-After")?.trim()?.toLongOrNull()
                conn.disconnect()
                when (code) {
                    400 -> throw Rejected(code, err)
                    401, 403 -> throw ModelError(KEY_REFUSED, retryable = false)
                    402 -> throw ModelError(LIMIT_REACHED, retryable = false)
                    404 -> throw ModelError("Model not found. Check the model name in Settings.", retryable = false)
                    429, in 500..599 -> {
                        if (attempt >= maxTries) {
                            throw if (code == 429 && usedUp(err)) ModelError(LIMIT_REACHED, retryable = false)
                            else if (code == 429) ModelError("Too many requests. Try again in a moment.", retryable = true)
                            else ModelError("The model service is having trouble. Try again soon.", retryable = true)
                        }
                        val wait = (retryAfter?.coerceIn(0, 60)?.times(1000) ?: (backoffMs shl (attempt - 1))) + (0..250L).random()
                        delay(wait)
                    }
                    else -> throw ModelError("The model service rejected the request (HTTP $code).", retryable = false)
                }
            } catch (e: SocketTimeoutException) {
                conn.disconnect()
                throw ModelError("The model service did not answer in time.", retryable = true)
            } catch (e: IOException) {
                conn.disconnect()
                throw ModelError("No network connection to the model service.", retryable = true)
            }
        }
    }

    private fun HttpURLConnection.readText(): String = inputStream.readUpTo(4_000_000)

    /** InputStream.readNBytes exists only from Android 13 on. */
    private fun InputStream.readUpTo(limit: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < limit) {
            val n = read(buf, 0, minOf(buf.size, limit - out.size()))
            if (n < 0) break
            out.write(buf, 0, n)
        }
        return out.toByteArray().toString(Charsets.UTF_8)
    }
}
