package dev.toli.core.link

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HostileTest {
    /** A friend's phone that speaks the protocol by hand: handshake and hello are right, the rest is up to the test. */
    private class Raw(me: Phone, to: Phone) : AutoCloseable {
        val raw = Socket(LOCAL, to.server.localPort)
        val wire = Tls(me.id).open(raw, to.id.certHash)
        private val b: ByteBuffer = ByteBuffer.allocate(MAX_FRAME)

        fun hello() = apply {
            wire.send(Frame.HELLO) { Hello(PathKind.LAN, 77, 0, longArrayOf(0, 0), "raw").put(this) }
            assertEquals(Frame.HELLO, wire.read(b))
        }

        fun send(kind: Byte, body: ByteBuffer.() -> Unit) = wire.send(kind, body)
        fun bytes(vararg parts: Int) { val x = ByteBuffer.allocate(parts.size * 4); parts.forEach(x::putInt); wire.write(x) }
        fun data(lane: Int, at: Long, body: ByteBuffer.() -> Unit) = send(Frame.DATA) { put(lane.toByte()); putLong(at); body() }

        /** True when the other side closes the connection within 10 seconds. The silence limit in these tests is 30 seconds. */
        fun refused(): Boolean {
            val end = System.nanoTime() + 10_000_000_000
            raw.soTimeout = 10_000
            return try { while (System.nanoTime() < end) wire.read(b); false }
            catch (_: java.net.SocketTimeoutException) { false } catch (_: IOException) { true }
        }

        override fun close() = raw.close()
    }

    /** A hello in another version: the first byte is not [PROTOCOL], the rest is right. 1 is the hello of Toli 0.1.0. */
    private fun ByteBuffer.otherHello(version: Int = 1) {
        put(version.toByte()); put(PathKind.LAN.ordinal.toByte()); putLong(77); putLong(0); putLong(0); putLong(0); putText("raw")
    }

    /** An owner that speaks the protocol by hand: it says yes to a JOIN, reads the hello, does [then] and closes like the engine. */
    private fun rawOwner(id: Identity, then: Wire.() -> Unit): ServerSocket = ServerSocket(0, 50, LOCAL).also { server ->
        thread(isDaemon = true) {
            runCatching {
                val w = Tls(id).open(server.accept(), null)
                val b = ByteBuffer.allocate(MAX_FRAME)
                if (w.read(b) == Frame.JOIN) { w.send(Frame.JOINED) { put(1) }; w.read(b) }
                w.then()
                w.free()
            }
        }
    }

    /** A joiner that dials [owner] by hand with [ticket], expects [answer], then sends [hello] (none: closes instead) and waits for the end. */
    private fun rawJoin(
        joiner: Phone, owner: Phone, ticket: PairTicket = owner.ticket().also(owner.engine::offer), answer: Int = 1, hello: (ByteBuffer.() -> Unit)?,
    ) = Raw(joiner, owner).use {
        it.send(Frame.JOIN) { put(pairProof(ticket.token, owner.id.certHash, joiner.id.certHash)); putText(joiner.id.name) }
        val b = ByteBuffer.allocate(MAX_FRAME)
        assertEquals(Frame.JOINED, it.wire.read(b))
        assertEquals(answer, b.get().toInt())
        if (answer == 1 && hello != null) { it.send(Frame.HELLO, hello); assertTrue(it.refused()) }
    }

    @Test fun `an owner answers a hello of another version in its own, then closes`() = pair(silenceMs = 30_000) { a, b ->
        Raw(a, b).use {
            it.send(Frame.HELLO) { otherHello() }
            val reply = ByteBuffer.allocate(MAX_FRAME)
            assertEquals(Frame.HELLO, it.wire.read(reply))
            assertEquals(PROTOCOL, reply.get().toInt())
            reply.get() // path kind
            assertEquals(0L, reply.getLong(), "the answer names no session")
            assertTrue(it.refused())
        }
        assertNull(b.link(a))
    }

    @Test fun `a joiner says when the owner runs another version or closes after its hello`() {
        Phone("New").use { joiner ->
            val owner = newIdentity("Owner")
            fun join(then: Wire.() -> Unit) = rawOwner(owner, then).use { s ->
                val ticket = PairTicket(name = "Owner", cert = owner.certHash, token = newToken(), port = s.localPort)
                assertFailsWith<IOException> { runBlocking { withTimeout(30_000) { joiner.engine.connected(Socket(LOCAL, s.localPort), PathKind.LAN, owner.certHash, ticket) } } }
            }
            // A pin, green on 2f4e4c2 too: the joiner had this check before owners answered in their own version.
            assertContains(join { send(Frame.HELLO) { otherHello(PROTOCOL + 1) } }.message.orEmpty(), "another version of Toli")
            assertEquals(
                "The other phone refused the connection. If it has another version of Toli, install the same version on both phones.",
                join {}.message,
            )
        }
    }

    @Test fun `a join whose hello fails leaves the owner no stray friend`() {
        Phone("Owner").use { owner ->
            Phone("Old").use { old ->
                owner.scope.launch(start = CoroutineStart.UNDISPATCHED) { owner.engine.pairRequests.collect { it.answer(true) } }
                rawJoin(old, owner) { otherHello() }
                runBlocking { waitUntil { owner.friends.all().isEmpty() } } // another version; the close can come first
                rawJoin(old, owner, hello = null)
                runBlocking { waitUntil { owner.friends.all().isEmpty() } } // closed without a hello
                // A hello that fails for another reason keeps the friend: another path of the same JOIN may carry the link.
                rawJoin(old, owner) { Hello(PathKind.LAN, 0, 0, longArrayOf(0, 0), "raw").put(this) }
                assertEquals(listOf(old.node), owner.friends.all().map { it.node }, "a hello without a session")
                // A phone that was a friend before stays one when a new JOIN or a quiet return fails.
                befriend(owner, old)
                rawJoin(old, owner) { otherHello() }
                Raw(old, owner).use { it.send(Frame.HELLO) { otherHello() }; assertTrue(it.refused()) }
                assertEquals(listOf(old.node), owner.friends.all().map { it.node })
            }
        }
    }

    @Test fun `a second path of a failed JOIN never removes a friend from before`() {
        Phone("Owner").use { owner ->
            Phone("Old").use { old ->
                owner.scope.launch(start = CoroutineStart.UNDISPATCHED) { owner.engine.pairRequests.collect { it.answer(true) } }
                befriend(owner, old)
                val ticket = owner.ticket().also(owner.engine::offer)
                rawJoin(old, owner, ticket) { otherHello() } // the first path: another version
                rawJoin(old, owner, ticket) { otherHello() } // the second path of the same JOIN, after the first failed
                assertEquals(listOf(old.node), owner.friends.all().map { it.node })
                // Without a friend from before, the first path takes its friend back and the second path is told no.
                owner.friends.remove(old.node)
                val next = owner.ticket().also(owner.engine::offer)
                rawJoin(old, owner, next) { otherHello() }
                runBlocking { waitUntil { owner.friends.all().isEmpty() } } // the close can come before the friend is gone
                rawJoin(old, owner, next, answer = 0, hello = null)
                assertEquals(emptyList(), owner.friends.all())
            }
        }
    }

    @Test fun `a join whose hello fails leaves the joiner no stray friend`() {
        Phone("New").use { joiner ->
            val owner = newIdentity("Owner")
            fun dial(ticket: Boolean, then: Wire.() -> Unit) = rawOwner(owner, then).use { s ->
                val t = PairTicket(name = "Owner", cert = owner.certHash, token = newToken(), port = s.localPort).takeIf { ticket }
                assertFailsWith<IOException> { runBlocking { withTimeout(30_000) { joiner.engine.connected(Socket(LOCAL, s.localPort), PathKind.LAN, owner.certHash, t) } } }
            }
            dial(ticket = true) { send(Frame.HELLO) { otherHello(PROTOCOL + 1) } }
            assertEquals(emptyList(), joiner.friends.all(), "another version")
            dial(ticket = true) {}
            assertEquals(emptyList(), joiner.friends.all(), "closed after the hello")
            // A hello that fails for another reason keeps the friend: another path of the same JOIN may carry the link.
            val known = Friend(owner.node, "Owner", owner.certHash)
            dial(ticket = true) { send(Frame.PING) {} }
            assertEquals(listOf(known), joiner.friends.all(), "no hello in the answer")
            // An owner that was a friend before stays one when a new JOIN or a quiet return fails.
            dial(ticket = true) { send(Frame.HELLO) { otherHello(PROTOCOL + 1) } }
            dial(ticket = true) {}
            dial(ticket = false) { send(Frame.HELLO) { otherHello(PROTOCOL + 1) } }
            dial(ticket = false) {}
            assertEquals(listOf(known), joiner.friends.all())
        }
    }

    @Test fun `bad frames close the path and nothing else`() = pair(silenceMs = 30_000) { a, b ->
        Phone("Chitra").use { c ->
            befriend(b, c)
            c.dial(b)
            val bad = mapOf<String, Raw.() -> Unit>(
                "length 0" to { bytes(0) },
                "negative length" to { bytes(-5) },
                "huge length" to { bytes(Int.MAX_VALUE, 0) },
                "one byte over the cap" to { bytes(MAX_FRAME - 3, 0) },
                "unknown kind" to { send(99) {} },
                "short ack" to { send(Frame.ACK) { putInt(1) } },
                "ack for bytes never sent" to { send(Frame.ACK) { repeat(4) { putLong(1_000) } } },
                "unknown lane" to { data(2, 0) { put(1) } },
                "negative lane" to { data(-1, 0) { put(1) } },
                "gap" to { data(0, 5) { put(1) } },
                "negative position" to { data(0, Long.MIN_VALUE) { put(1) } },
                "garbage" to { wire.write(ByteBuffer.wrap(Random(1).nextBytes(8_000)).position(8_000) as ByteBuffer) },
                "truncated" to { bytes(500, 1, 2); raw.shutdownOutput() },
                "huge text length" to { data(0, 0) { put(0); putInt(MAX_JSON + 1); putInt(-1) } },
                "negative text length" to { data(0, 0) { put(0); putInt(-1); putInt(-1) } },
                "huge blob length" to { data(1, 0) { put(0); putInt(2); putInt(MAX_BLOB + 1) } },
            )
            for ((name, act) in bad) {
                Raw(a, b).use { it.hello().act(); assertTrue(it.refused(), "$name must close the path") }
                b.until(a) { it == null || !it.up }
                b.engine.close(a.node, "next case")
            }
            // Positive control: the same hand-made phone is welcome when it behaves.
            Raw(a, b).use { raw ->
                raw.hello()
                val text = """{"t":"cancel","re":"4"}""".encodeToByteArray()
                raw.data(0, 0) { put(0); putInt(text.size); putInt(-1); put(text) }
                // Unknown message types come from newer versions and are skipped.
                val odd = """{"t":"fromTheFuture"}""".encodeToByteArray()
                raw.data(0, 9L + text.size) { put(0); putInt(odd.size); putInt(-1); put(odd); put(0); putInt(text.size); putInt(-1); put(text) }
                assertEquals(listOf(4, 4), List(2) { b.got.receive().number })
                assertTrue(b.link(a)!!.up)
            }
            c.engine.send(b.node, note(3))
            assertEquals(3, b.got.receive().number)
            assertEquals(0, c.link(b)?.moves)
        }
    }

    @Test fun `a sender that ignores the credit limit is cut off`() = pair(silenceMs = 30_000, collectB = false) { a, b ->
        Raw(a, b).use { raw ->
            raw.hello()
            var at = 0L
            assertFailsWith<IOException> {
                repeat(2_000) {
                    raw.data(0, at) {
                        val text = """{"t":"cancel","re":"${"x".repeat(15_000)}"}""".encodeToByteArray()
                        put(0); putInt(text.size); putInt(-1); put(text); at += 9 + text.size
                    }
                }
            }
            assertTrue(at >= CREDIT, "cut off after $at bytes, before the limit")
        }
    }

    @Test fun `a stranger gets no further than pairing`() = pair(silenceMs = 30_000) { a, b ->
        b.friends.remove(a.node)
        Raw(a, b).use {
            it.send(Frame.HELLO) { Hello(PathKind.LAN, 77, 0, longArrayOf(0, 0), "raw").put(this) }
            assertTrue(it.refused())
        }
        Raw(a, b).use { it.data(0, 0) { put(0) }; assertTrue(it.refused()) }
        assertNull(b.link(a))
    }

    @Test fun `a hello must name a session and speak this version`() = pair(silenceMs = 30_000) { a, b ->
        Raw(a, b).use {
            it.send(Frame.HELLO) { Hello(PathKind.LAN, 0, 0, longArrayOf(0, 0), "raw").put(this) }
            assertTrue(it.refused())
        }
        Raw(a, b).use { it.send(Frame.HELLO) { put(99); put(ByteArray(40)) }; assertTrue(it.refused()) }
        // The hello of Toli 0.1.0: right in every other way.
        Raw(a, b).use { it.send(Frame.HELLO) { put(1); put(PathKind.LAN.ordinal.toByte()); putLong(77); putLong(0); putLong(0); putLong(0); putText("raw") }; assertTrue(it.refused()) }
        Raw(a, b).use { it.send(Frame.HELLO) { put(PROTOCOL.toByte()) }; assertTrue(it.refused()) }
        assertNull(b.link(a))
    }

    @Test fun `dialling a phone that never answers ends by itself or when cancelled`() = pair(silenceMs = 30_000) { a, b ->
        ServerSocket(0, 50, LOCAL).use { mute ->
            val socket = Socket(LOCAL, mute.localPort)
            val dial = launch(Dispatchers.Default) { a.engine.connected(socket, PathKind.LAN, b.id.certHash) }
            delay(200)
            assertTrue(dial.isActive)
            withTimeout(4_000) { dial.cancelAndJoin() } // less than the handshake limit
            assertTrue(socket.isClosed)
            assertFailsWith<SocketTimeoutException> { withTimeout(30_000) { a.dial(b, port = mute.localPort) } }
        }
    }

    @Test fun `garbage instead of TLS does no harm`() = pair(silenceMs = 30_000) { a, b ->
        repeat(20) { i -> Socket(LOCAL, b.server.localPort).use { runCatching { it.getOutputStream().write(Random(i).nextBytes(5_000)) } } }
        a.dial(b)
        a.engine.send(b.node, note(1))
        assertEquals(1, b.got.receive().number)
    }

    @Test fun `a flood of strangers does not use up threads or lock friends out`() = pair(silenceMs = 30_000) { a, b ->
        var most = 0
        val watch = launch(Dispatchers.Default) { while (isActive) { most = maxOf(most, handshakeThreads()); delay(1) } }
        val silent = List(300) { Socket(LOCAL, b.server.localPort).also { if (it.localPort % 20 == 0) delay(5) } }
        waitUntil { most >= 10 } // the strangers are really inside
        val stranger = Tls(newIdentity("stranger"))
        repeat(60) { runCatching { stranger.open(Socket(LOCAL, b.server.localPort), b.id.certHash) } }
        watch.cancelAndJoin()
        println("flood: at most $most threads")
        assertTrue(most <= 17, "$most threads in handshakes") // 16, and the test's own
        a.dial(b)
        a.engine.send(b.node, note(1))
        assertEquals(1, b.got.receive().number)
        silent.forEach { it.close() }
    }
}

/** Threads that are inside a TLS handshake right now. */
fun handshakeThreads() = Thread.getAllStackTraces().values.count { stack -> stack.any { it.className == Tls::class.java.name && it.methodName == "open" } }
