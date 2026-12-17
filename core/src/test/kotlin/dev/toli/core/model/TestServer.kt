package dev.toli.core.model

import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

class Req(val method: String, val path: String, val headers: Map<String, String>, val body: String)

/** [pieces] are written one by one with [gapMs] between them, so a test can cut or split the bytes anywhere. [hang] keeps the socket open until the client closes it. */
class Resp(
    val status: Int = 200,
    val headers: Map<String, String> = emptyMap(),
    val pieces: List<ByteArray> = emptyList(),
    val gapMs: Long = 10,
    val hang: Boolean = false,
) {
    constructor(status: Int, body: String, headers: Map<String, String> = emptyMap()) : this(status, headers, listOf(body.toByteArray()))
}

/** A bare socket server, so tests control exactly which bytes arrive and when. Not a mock of the client: the real HttpURLConnection talks to it. */
class TestServer(private val handler: (Req) -> Resp) : AutoCloseable {
    private val ss = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
    val port get() = ss.localPort
    val url get() = "http://127.0.0.1:$port"
    val requests = CopyOnWriteArrayList<Req>()
    val clientClosed = CountDownLatch(1)

    init {
        thread(isDaemon = true) {
            while (!ss.isClosed) {
                val s = try { ss.accept() } catch (e: Exception) { break }
                thread(isDaemon = true) { try { serve(s) } catch (_: Exception) {} finally { runCatching { s.close() } } }
            }
        }
    }

    private fun serve(s: Socket) {
        val inp = s.getInputStream()
        fun line(): String? {
            val b = ByteArrayOutputStream()
            while (true) { val c = inp.read(); if (c < 0) return null; if (c == '\n'.code) break; if (c != '\r'.code) b.write(c) }
            return b.toString(Charsets.UTF_8)
        }
        val first = line() ?: return
        val (method, path) = first.split(' ')
        val h = HashMap<String, String>()
        while (true) { val l = line() ?: return; if (l.isEmpty()) break; h[l.substringBefore(':').lowercase()] = l.substringAfter(':').trim() }
        val body = h["content-length"]?.toInt()?.let { n -> String(inp.readNBytes(n), Charsets.UTF_8) } ?: ""
        val req = Req(method, path, h, body)
        requests += req
        val r = handler(req)
        val out = s.getOutputStream()
        out.write(("HTTP/1.1 ${r.status} X\r\n" + r.headers.entries.joinToString("") { "${it.key}: ${it.value}\r\n" } + "Connection: close\r\n\r\n").toByteArray())
        out.flush()
        for (p in r.pieces) { out.write(p); out.flush(); if (r.gapMs > 0) Thread.sleep(r.gapMs) }
        if (r.hang) { while (inp.read() >= 0) { }; clientClosed.countDown() }
    }

    override fun close() = ss.close()
}
