package dev.toli.core.link

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionTest {
    private val request = CrewMsg.LogWant("job", 0)
    private fun think(id: String, size: Int = 0) = CrewMsg.Think(id, "x".repeat(size), emptyList(), 0.0, 1, false)

    @Test fun `friends connect, talk both ways and see each other`() = pair { a, b ->
        assertEquals(b.node, a.dial(b, PathKind.LAN))
        b.until(a) { it?.up == true }
        // The dialler knows which network it used, so both sides show its kind.
        assertEquals(PathKind.LAN, a.link(b)?.path)
        assertEquals(PathKind.LAN, b.link(a)?.path)
        assertEquals("Anand", b.link(a)?.name)
        val blob = bytes(1, MAX_BLOB)
        a.engine.send(b.node, request, blob)
        b.got.receive().let { assertEquals(a.node, it.from); assertEquals(request, it.msg); assertContentEquals(blob, it.blob) }
        b.engine.send(a.node, request, ByteArray(0))
        assertContentEquals(ByteArray(0), a.got.receive().blob)
        b.engine.send(a.node, request)
        assertNull(a.got.receive().blob)
        a.until(b) { it!!.rttMs != null && it.sentBytes > blob.size && it.receivedBytes > 0 && it.lastHeardAt > 0 }
        assertEquals(0, a.link(b)?.moves)
    }

    @Test fun `a wrong or unknown certificate is refused`() = pair { a, b ->
        val other = newIdentity("other")
        assertFailsWith<IOException> { a.dial(b, expect = other.certHash) }
        b.friends.remove(a.node)
        assertFailsWith<IOException> { a.dial(b) }
        assertTrue(a.engine.peers.value.isEmpty() && b.engine.peers.value.isEmpty())
        assertFailsWith<PeerGone> { a.engine.send(b.node, request) }
        assertFailsWith<IllegalArgumentException> { a.dial(a) }
    }

    @Test fun `too large a message is refused before it is queued`() = pair { a, b ->
        a.dial(b)
        assertFailsWith<IllegalArgumentException> { a.engine.send(b.node, request, ByteArray(MAX_BLOB + 1)) }
        assertFailsWith<IllegalArgumentException> { a.engine.send(b.node, think("1", MAX_JSON)) }
        a.engine.send(b.node, request)
        assertEquals(request, b.got.receive().msg)
    }

    @Test fun `5000 messages survive random cuts on two paths, once and in order`() = pair { a, b ->
        val total = 5_000
        val proxies = listOf(PathKind.LAN to Proxy(b.server.localPort), PathKind.WIFI_DIRECT to Proxy(b.server.localPort))
        val keepers = proxies.map { (kind, proxy) ->
            launch(Dispatchers.Default) {
                while (isActive) {
                    runCatching { a.dial(b, kind, proxy.port) }
                    delay(Random.nextLong(20, 60))
                }
            }
        }
        a.until(b) { it?.up == true }
        val cuts = AtomicInteger()
        val cutter = launch(Dispatchers.Default) {
            while (isActive) {
                delay(Random.nextLong(5, 60))
                if (Random.nextInt(4) == 0) proxies.forEach { it.second.cut() } else proxies.random().second.cut()
                cuts.incrementAndGet()
            }
        }
        // Both directions at once. Every tenth message is large.
        fun size(i: Int) = if (i % 10 == 0) 20_000 + i * 7 % 120_000 else i * 13 % 3_000
        fun both(from: Phone, to: Phone) = listOf(
            launch(Dispatchers.Default) {
                for (i in 0 until total) {
                    from.engine.send(to.node, note(i), bytes(i, size(i)))
                    if (i % 25 == 0) delay(5)
                    // On a slow machine, wait for the cuts to keep up.
                    if (i % 250 == 0) waitUntil(30_000) { a.link(b)!!.moves >= i / 250 }
                }
            },
            launch(Dispatchers.Default) {
                val small = ArrayList<Int>(); val large = ArrayList<Int>()
                repeat(total) {
                    val m = to.got.receive()
                    assertContentEquals(bytes(m.number, size(m.number)), m.blob)
                    (if (m.number % 10 == 0) large else small) += m.number
                }
                assertEquals((0 until total).filter { it % 10 != 0 }, small)
                assertEquals((0 until total).filter { it % 10 == 0 }, large)
            },
        )
        (both(a, b) + both(b, a)).joinAll()
        (keepers + cutter).forEach { it.cancelAndJoin() }
        delay(200)
        assertTrue(a.got.tryReceive().isFailure && b.got.tryReceive().isFailure, "nothing arrives twice")
        val moves = a.link(b)?.moves ?: 0
        println("cuts ${cuts.get()}, moves $moves")
        assertTrue(moves >= 19, "the paths were really cut: ${cuts.get()} cuts, $moves moves")
        proxies.forEach { it.second.close() }
    }

    @Test fun `small messages keep a bounded delay while a 10 MB blob is on its way`() = pair { a, b ->
        Proxy(b.server.localPort).use { proxy ->
            proxy.bytesPerSecond = 8_000_000
            a.dial(b, port = proxy.port)
            val blob = bytes(7, 10_000_000)
            a.engine.send(b.node, request, blob)
            delay(150)
            val sent = LongArray(200)
            val late = ArrayList<Long>()
            val reader = launch(Dispatchers.Default) {
                repeat(200) { val m = b.got.receive(); assertNull(m.blob, "the blob must still be on its way"); late += System.nanoTime() - sent[m.number] }
            }
            repeat(200) { sent[it] = System.nanoTime(); a.engine.send(b.node, note(it)); delay(3) }
            reader.join()
            assertContentEquals(blob, b.got.receive().blob)
            val ms = late.map { it / 1_000_000 }.sorted()
            speed(ms.last() < 150, "small behind blob at 8 MB/s: median ${ms[100]} ms, max ${ms.last()} ms")
        }
    }

    @Test fun `silence is noticed within the limit and nothing is lost`() = pair { a, b ->
        Proxy(b.server.localPort).use { proxy ->
            a.dial(b, port = proxy.port)
            a.until(b) { it?.rttMs != null }
            proxy.stalled = true
            val start = System.nanoTime()
            a.engine.send(b.node, note(1))
            a.until(b) { it?.path == null }
            val ms = (System.nanoTime() - start) / 1_000_000
            assertTrue(ms >= 1_000, "noticed after only $ms ms")
            speed(ms < 2_200, "silence noticed after $ms ms")
            a.engine.send(b.node, note(2))
            a.dial(b)
            assertEquals(listOf(1, 2), List(2) { b.got.receive().number })
            assertEquals(1, a.link(b)?.moves)
        }
    }

    @Test fun `with a second path a stalled request finishes before the first path is declared dead`() = pair(silenceMs = 6_000) { a, b ->
        Proxy(b.server.localPort).use { proxy ->
            a.dial(b, PathKind.WIFI_DIRECT, proxy.port)
            a.dial(b, PathKind.LAN)
            a.until(b) { it?.path == PathKind.WIFI_DIRECT }
            launch { val q = b.got.receive(); b.engine.send(a.node, CrewMsg.Thought((q.msg as CrewMsg.Think).id)) }
            proxy.stalled = true
            val start = System.nanoTime()
            a.engine.ask(b.node, think("1"))
            val ms = (System.nanoTime() - start) / 1_000_000
            println("request across a silent path change took $ms ms, with a silence limit of 6000 ms")
            assertTrue(ms < 5_500, "took $ms ms")
            assertEquals(PathKind.LAN, a.link(b)?.path)
        }
    }

    @Test fun `a better path takes over during a transfer`() = pair { a, b ->
        Proxy(b.server.localPort).use { proxy ->
            proxy.bytesPerSecond = 5_000_000
            a.dial(b, PathKind.LAN, proxy.port)
            val sender = launch(Dispatchers.Default) { repeat(6) { a.engine.send(b.node, note(it), bytes(it, 5_000_000)) } }
            delay(400)
            assertEquals(PathKind.LAN, a.link(b)?.path)
            a.dial(b, PathKind.WIFI_DIRECT)
            a.until(b) { it?.path == PathKind.WIFI_DIRECT }
            val start = System.nanoTime()
            repeat(6) { val m = b.got.receive(); assertEquals(it, m.number); assertContentEquals(bytes(it, 5_000_000), m.blob) }
            sender.join()
            val ms = (System.nanoTime() - start) / 1_000_000
            speed(ms < 4_000, "rest of 30 MB on the better path took $ms ms")
            assertEquals(1, a.link(b)?.moves)
            // A worse path does not take over.
            a.dial(b, PathKind.HOTSPOT)
            delay(200)
            assertEquals(PathKind.WIFI_DIRECT, a.link(b)?.path)
            a.engine.dropPath(b.node, PathKind.WIFI_DIRECT)
            a.until(b) { it?.path == PathKind.LAN }
            b.until(a) { it?.path == PathKind.LAN }
        }
    }

    @Test fun `a restarted peer gets a new session and old requests fail`() = pair { a, b ->
        val proxy = Proxy(b.server.localPort)
        a.dial(b, port = proxy.port)
        val asked = async { runCatching { a.engine.ask(b.node, think("1")) } }
        assertEquals(think("1"), b.got.receive().msg)
        // The process dies without a word: its sockets close and nothing answers there any more.
        proxy.close()
        a.until(b) { it != null && !it.up }
        assertTrue(asked.isActive, "a lost path alone must not fail the request")
        Phone("Bela", id = b.id, friends = b.friends).use { reborn ->
            a.dial(reborn)
            assertEquals(b.node, assertNotNull(asked.await().exceptionOrNull() as? PeerGone).node)
            a.engine.send(b.node, note(5))
            assertEquals(5, reborn.got.receive().number)
            reborn.engine.send(a.node, note(6))
            assertEquals(6, a.got.receive().number)
        }
    }

    @Test fun `a restarted peer that dials first also gets a new session`() = pair { a, b ->
        val proxy = Proxy(a.server.localPort)
        b.dial(a, port = proxy.port)
        a.until(b) { it?.up == true }
        val asked = async { runCatching { a.engine.ask(b.node, think("1")) } }
        b.got.receive()
        proxy.close()
        Phone("Bela", id = b.id, friends = b.friends).use { reborn ->
            reborn.dial(a)
            assertTrue(asked.await().exceptionOrNull() is PeerGone)
            reborn.engine.send(a.node, note(6))
            assertEquals(6, a.got.receive().number)
        }
    }

    @Test fun `a session without a path waits, then ends`() = pair { a, b ->
        val proxy = Proxy(b.server.localPort)
        a.dial(b, port = proxy.port)
        val asked = async { runCatching { a.engine.ask(b.node, think("1"), timeoutMs = 300_000) } }
        b.got.receive()
        proxy.close()
        a.until(b) { it != null && !it.up }
        a.skew.addAndGet(89_000_000_000)
        delay(400)
        assertTrue(asked.isActive && a.link(b) != null)
        a.skew.addAndGet(2_000_000_000)
        assertTrue(asked.await().exceptionOrNull() is PeerGone)
        assertNull(a.link(b))
        assertFailsWith<PeerGone> { a.engine.send(b.node, request) }
        // B still remembers the old session; the next dial must sort that out.
        a.dial(b)
        a.engine.send(b.node, note(9))
        assertEquals(9, b.got.receive().number)
    }

    @Test fun `requests time out and cancel, and the cancel never overtakes its request`() = pair { a, b ->
        a.dial(b)
        assertFailsWith<TimeoutException> { a.engine.ask(b.node, think("slow"), timeoutMs = 100) }
        assertEquals(listOf(think("slow"), CrewMsg.Cancel("slow")), List(2) { b.got.receive().msg })
        // Starts at once, so the request is in the queue when the cancel comes.
        val caller = launch(start = CoroutineStart.UNDISPATCHED) { a.engine.ask(b.node, think("big"), bytes(1, 3_000_000)) }
        caller.cancelAndJoin()
        assertEquals(listOf(think("big"), CrewMsg.Cancel("big")), List(2) { b.got.receive().msg })
        // A late answer is not lost: it goes to the inbox like any other message.
        b.engine.send(a.node, CrewMsg.Thought("slow", "late"))
        assertEquals(CrewMsg.Thought("slow", "late"), a.got.receive().msg)
    }

    @Test fun `only the asked phone can answer, and its answer skips the inbox`() = pair { a, b ->
        Phone("Chitra").use { c ->
            befriend(a, c)
            a.dial(b); a.dial(c)
            val asked = async { a.engine.ask(b.node, think("q")) }
            b.got.receive()
            c.engine.send(a.node, CrewMsg.Thought("q", "from the wrong phone"))
            assertEquals(c.node, a.got.receive().from)
            b.engine.send(a.node, CrewMsg.Thought("q", "right"))
            assertEquals(CrewMsg.Thought("q", "right"), asked.await().msg)
            assertTrue(a.got.tryReceive().isFailure)
        }
    }

    @Test fun `a slow collector stops neither heartbeats nor answers, and no message is lost`() = pair(collectB = false) { a, b ->
        a.dial(b)
        val total = 200
        val sender = launch(Dispatchers.Default) { repeat(total) { a.engine.send(b.node, note(it), bytes(it, 300_000)) } }
        val seen = ArrayList<Int>()
        val collector = b.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            b.engine.inbox.collect {
                if (seen.isEmpty()) {
                    // Asking from inside the collector must not deadlock.
                    b.engine.ask(a.node, think("inside"))
                    delay(3_500)
                }
                seen += it.number
            }
        }
        launch { val q = a.got.receive(); a.engine.send(b.node, CrewMsg.Thought((q.msg as CrewMsg.Think).id)) }
        delay(3_000)
        assertTrue(sender.isActive, "60 MB must not fit in the queues")
        assertEquals(0, a.link(b)?.moves)
        assertTrue(a.link(b)!!.up && b.link(a)!!.up)
        sender.join()
        waitUntil { seen.size == total }
        assertEquals((0 until total).toList(), seen)
        collector.cancel()
    }

    @Test fun `messages wait for the first collector`() = pair(collectB = false) { a, b ->
        a.dial(b)
        repeat(10) { a.engine.send(b.node, note(it)) }
        delay(200)
        b.scope.launch { b.engine.inbox.collect(b.got::send) }
        assertEquals((0 until 10).toList(), List(10) { b.got.receive().number })
    }

    @Test fun `both phones may dial at the same moment`() = repeat(15) {
        pair { a, b ->
            listOf(async(Dispatchers.IO) { a.dial(b) }, async(Dispatchers.IO) { b.dial(a) }).awaitAll()
            repeat(50) { a.engine.send(b.node, note(it)); b.engine.send(a.node, note(it)) }
            assertEquals((0 until 50).toList(), List(50) { b.got.receive().number })
            assertEquals((0 until 50).toList(), List(50) { a.got.receive().number })
        }
    }

    @Test fun `close delivers what was sent, tells the peer at once, and allows a new start`() = pair { a, b ->
        a.dial(b)
        val asked = async { runCatching { b.engine.ask(a.node, think("1")) } }
        a.got.receive()
        repeat(100) { a.engine.send(b.node, note(it)) }
        a.engine.close(b.node, "leaving")
        assertNull(a.link(b))
        assertFailsWith<PeerGone> { a.engine.send(b.node, request) }
        assertTrue(withTimeout(5_000) { asked.await() }.exceptionOrNull() is PeerGone)
        assertEquals((0 until 100).toList(), List(100) { b.got.receive().number })
        assertNull(b.link(a))
        b.dial(a)
        b.engine.send(a.node, note(1))
        assertEquals(1, a.got.receive().number)
    }

    @Test fun `repeated dials do not pile up paths`() = pair { a, b ->
        repeat(12) { a.dial(b, PathKind.LAN) }
        a.engine.send(b.node, note(1))
        assertEquals(1, b.got.receive().number)
        val before = linkThreads()
        assertTrue(before in 1..4 * 2 * 2, "$before threads for one pair of phones")
        a.engine.dropPath(b.node, PathKind.LAN)
        assertNotNull(withTimeoutOrNull(5_000) { a.until(b) { it?.path == null } })
    }

    @Test fun `cancelling accept closes the door but keeps the sessions`() = pair { a, b ->
        a.dial(b)
        b.accepting.cancelAndJoin()
        assertTrue(b.server.isClosed)
        a.engine.send(b.node, note(1))
        assertEquals(1, b.got.receive().number)
    }
}

/** Threads that are inside a path's read or write loop right now. */
fun linkThreads() = Thread.getAllStackTraces().values.count { stack -> stack.any { it.className.startsWith("dev.toli.core.link.Session") && it.methodName in setOf("read", "write") } }
