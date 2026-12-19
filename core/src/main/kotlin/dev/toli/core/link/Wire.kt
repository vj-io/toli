package dev.toli.core.link

import dev.toli.core.Hash
import dev.toli.core.sha256
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.ProtocolException
import java.net.Socket
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedTrustManager

/** Largest frame, length field included. It equals the largest TLS record, so one write is one record. */
internal const val MAX_FRAME = 16_384
/** The first byte of every hello. Phones whose numbers differ do not link. 6 since a proof can carry the accessibility measurement and how many deliberate breakages its checks caught (5 drops them and would hash the line differently); 5 since a check review can add elements (4 drops them and would hash it differently); 4 since check reviews joined the log; 3 since GitHub events did; 2 since Toli 0.2.0, whose log has events 0.1.0 does not know. */
internal const val PROTOCOL = 6
private const val MAX_NAME = 40

/** What a frame holds. On the wire: length of the rest (4 bytes), kind (1 byte), body. */
internal object Frame {
    const val HELLO: Byte = 1
    const val JOIN: Byte = 2
    const val JOINED: Byte = 3
    const val DATA: Byte = 4
    const val ACK: Byte = 5
    const val PING: Byte = 6
    const val PONG: Byte = 7
    const val BYE: Byte = 8
}

internal inline fun ByteBuffer.frame(kind: Byte, body: ByteBuffer.() -> Unit) {
    val at = position()
    putInt(0).put(kind).body()
    putInt(at, position() - at - 4)
}

/** Text from or for another phone: no control characters, and short. */
internal fun tidy(name: String) = name.filterNot { it.isISOControl() }.take(MAX_NAME)
internal fun ByteBuffer.putText(text: String) { put(tidy(text).encodeToByteArray()) }
internal fun ByteBuffer.restAsText() = tidy(String(array(), position(), remaining()))

/** One authenticated TLS connection. [peer] is the hash of the certificate whose key the other side proved to hold. */
internal class Wire(val raw: Socket, private val tls: SSLSocket) {
    private val input = DataInputStream(BufferedInputStream(tls.inputStream, 2 * MAX_FRAME))
    private val output = tls.outputStream
    val peer: Hash = sha256(tls.session.peerCertificates[0].encoded)

    /** Reads one frame's body into [b] and returns its kind. */
    fun read(b: ByteBuffer): Byte {
        val length = input.readInt()
        if (length !in 1..MAX_FRAME - 4) throw ProtocolException("Frame length $length")
        val kind = input.readByte()
        input.readFully(b.array(), 0, length - 1)
        b.clear().limit(length - 1)
        return kind
    }

    /** Writes what [b] holds and empties it. */
    fun write(b: ByteBuffer) {
        output.write(b.array(), 0, b.position())
        b.clear()
    }

    fun send(kind: Byte, body: ByteBuffer.() -> Unit) = write(ByteBuffer.allocate(MAX_FRAME).apply { frame(kind, body) })

    /** Closes the TCP socket first: closing TLS first could wait for a write that is stuck on a silent path. */
    fun close() = raw.close()
    fun free() { raw.close(); runCatching { tls.close() } }
}

/** The other phone answered a hello in another version of Toli, or closed instead of answering it. A JOIN that ends so keeps no friend. */
internal class HelloRefused(why: String = "The other phone runs another version of Toli", cause: Throwable? = null) : IOException(why, cause)

/** Why no path of a join came up, for the screen. A refused hello names the cause, so it stands alone: a later path only hides it. */
fun whyNotJoined(errors: List<Throwable>): String {
    val why = (errors.firstOrNull { it is HelloRefused }?.let(::listOf) ?: errors).map { it.message ?: it.javaClass.simpleName }.distinct()
    return why.mapIndexed { i, s -> if (i < why.lastIndex) s.removeSuffix(".") else s }.joinToString(". ") // one stop between two reasons
}

/** First frame on every path, from both sides. Tells which session the path belongs to and where each lane stands. */
internal class Hello(
    val kind: PathKind,
    /** The sender's half of the session. 0: the sender has no session that fits. */
    val epoch: Long,
    /** The half the sender knows from the other side. 0: none yet. */
    val seen: Long,
    val got: LongArray,
    val name: String,
) {
    fun put(b: ByteBuffer) {
        b.put(PROTOCOL.toByte()).put(kind.ordinal.toByte()).putLong(epoch).putLong(seen)
        got.forEach(b::putLong)
        b.putText(name)
    }

    companion object {
        fun from(b: ByteBuffer): Hello {
            if (b.get().toInt() != PROTOCOL) throw HelloRefused()
            val kind = PathKind.entries.getOrNull(b.get().toInt()) ?: throw ProtocolException("Path kind")
            return Hello(kind, b.getLong(), b.getLong(), longArrayOf(b.getLong(), b.getLong()), b.restAsText())
        }
    }
}

/** Mutual TLS 1.3 where the certificate's hash is the only thing that counts. */
internal class Tls(me: Identity) {
    private val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
        val store = KeyStore.getInstance("PKCS12")
        store.load(null)
        store.setKeyEntry("me", me.key, CharArray(0), arrayOf(me.cert))
        init(store, CharArray(0))
    }.keyManagers
    private val server = context(null)

    private fun context(pin: Hash?) = SSLContext.getInstance("TLSv1.3").apply { init(keys, arrayOf(Pinned(pin)), null) }

    /**
     * Handshake on a connected socket. With [pin] as the dialler, which accepts that certificate only. Without it as
     * the server, which accepts any certificate: the caller decides by [Wire.peer] how far the other side may go.
     */
    fun open(raw: Socket, pin: Hash?): Wire {
        raw.tcpNoDelay = true
        // A new context for each dial, so that no dial resumes a session and skips the certificate.
        val factory = (if (pin == null) server else context(pin)).socketFactory
        val tls = factory.createSocket(raw, raw.inetAddress.hostAddress, raw.port, true) as SSLSocket
        tls.useClientMode = pin != null
        if (pin == null) tls.needClientAuth = true
        tls.enabledProtocols = arrayOf("TLSv1.3")
        try {
            tls.startHandshake()
            return Wire(raw, tls).also { if (pin != null && it.peer != pin) throw SSLPeerUnverifiedException("Not the expected phone") }
        } catch (e: Exception) {
            raw.close()
            runCatching { tls.close() } // frees native memory on Android
            throw e
        }
    }

    private class Pinned(private val pin: Hash?) : X509ExtendedTrustManager() {
        private fun check(chain: Array<X509Certificate>) {
            if (pin != null && sha256(chain[0].encoded) != pin) throw CertificateException("Not the expected phone")
        }
        override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = check(chain)
        override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) = check(chain)
        override fun checkClientTrusted(chain: Array<X509Certificate>, type: String, socket: Socket) = check(chain)
        override fun checkServerTrusted(chain: Array<X509Certificate>, type: String, socket: Socket) = check(chain)
        override fun checkClientTrusted(chain: Array<X509Certificate>, type: String, engine: SSLEngine) = check(chain)
        override fun checkServerTrusted(chain: Array<X509Certificate>, type: String, engine: SSLEngine) = check(chain)
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }
}
