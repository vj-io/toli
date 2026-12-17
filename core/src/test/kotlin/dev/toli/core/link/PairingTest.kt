package dev.toli.core.link

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PairingTest {
    /** A host whose owner answers every request with [say] (null: does not answer), and a joiner. */
    private fun strangers(say: Boolean?, answerMs: Long = 60_000, test: suspend CoroutineScope.(host: Phone, joiner: Phone, asked: List<PairRequest>) -> Unit) {
        Phone("Host", answerMs = answerMs).use { host ->
            Phone("Joiner").use { joiner ->
                val asked = CopyOnWriteArrayList<PairRequest>()
                host.scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    host.engine.pairRequests.collect { asked += it; say?.let(it.answer) }
                }
                runBlocking { withTimeout(60_000) { test(host, joiner, asked) } }
            }
        }
    }

    @Test fun `yes makes friends on both sides and the link works`() = strangers(say = true) { host, joiner, asked ->
        val ticket = host.ticket()
        host.engine.offer(ticket)
        assertEquals(host.node, joiner.dial(host, ticket = ticket))
        val request = asked.single()
        assertEquals(Friend(joiner.node, "Joiner", joiner.id.certHash), request.friend)
        assertTrue(Regex("[0-9]{4}").matches(request.code), request.code)
        assertEquals(request.code, joiner.engine.pairCode(ticket))
        assertEquals(listOf(joiner.id.certHash), host.friends.all().map { it.certHash })
        assertEquals(listOf(Friend(host.node, "Host", host.id.certHash)), joiner.friends.all())
        joiner.engine.send(host.node, note(1))
        assertEquals(1, host.got.receive().number)
        // From now on the stored friend is enough.
        joiner.engine.close(host.node, "test")
        host.until(joiner) { it == null }
        joiner.dial(host)
        joiner.engine.send(host.node, note(2))
        assertEquals(2, host.got.receive().number)
    }

    @Test fun `no stores nothing and burns the ticket`() = strangers(say = false) { host, joiner, asked ->
        val ticket = host.ticket()
        host.engine.offer(ticket)
        assertFailsWith<IOException> { joiner.dial(host, ticket = ticket) }
        assertFailsWith<IOException> { joiner.dial(host, ticket = ticket) }
        assertEquals(1, asked.size)
        assertTrue(host.friends.all().isEmpty() && joiner.friends.all().isEmpty())
        assertTrue(host.engine.peers.value.isEmpty() && joiner.engine.peers.value.isEmpty())
    }

    @Test fun `an owner who does not answer means no`() = strangers(say = null, answerMs = 300) { host, joiner, asked ->
        val ticket = host.ticket()
        host.engine.offer(ticket)
        assertFailsWith<IOException> { joiner.dial(host, ticket = ticket) }
        assertEquals(1, asked.size)
        asked.single().answer(true) // too late
        assertTrue(host.friends.all().isEmpty())
    }

    @Test fun `a ticket works for one phone only`() = strangers(say = true) { host, joiner, asked ->
        val ticket = host.ticket()
        host.engine.offer(ticket)
        joiner.dial(host, ticket = ticket)
        Phone("Third").use { third ->
            assertFailsWith<IOException> { third.dial(host, ticket = ticket) }
            assertNull(host.link(third))
        }
        assertEquals(1, asked.size)
        // The same phone cannot use it to come back after the owner removed it.
        joiner.engine.close(host.node, "test")
        host.friends.remove(joiner.node)
        assertFailsWith<IOException> { joiner.dial(host, ticket = ticket) }
        assertTrue(host.friends.all().isEmpty())
    }

    @Test fun `one joiner may bring two paths with one ticket and the owner is asked once`() = strangers(say = true) { host, joiner, asked ->
        val ticket = host.ticket()
        host.engine.offer(ticket)
        listOf(PathKind.LAN, PathKind.WIFI_DIRECT).map { async { joiner.dial(host, it, ticket = ticket) } }.awaitAll()
        assertEquals(1, asked.size)
        joiner.until(host) { it?.path == PathKind.WIFI_DIRECT }
        joiner.engine.dropPath(host.node, PathKind.WIFI_DIRECT)
        joiner.until(host) { it?.path == PathKind.LAN }
    }

    @Test fun `a wrong proof gets no answer and five of them withdraw the ticket`() = strangers(say = true) { host, joiner, asked ->
        val ticket = host.ticket()
        host.engine.offer(ticket)
        repeat(4) { assertFailsWith<IOException> { joiner.dial(host, ticket = ticket.copy(token = newToken())) } }
        Phone("Fifth try is right").use { it.dial(host, ticket = ticket) }
        val next = host.ticket()
        host.engine.offer(next)
        repeat(5) { assertFailsWith<IOException> { joiner.dial(host, ticket = next.copy(token = newToken())) } }
        assertFailsWith<IOException> { joiner.dial(host, ticket = next) }
        assertEquals(1, asked.size)
    }

    @Test fun `no ticket on offer means no pairing`() = strangers(say = true) { host, joiner, asked ->
        assertFailsWith<IOException> { joiner.dial(host, ticket = host.ticket()) }
        val ticket = host.ticket()
        host.engine.offer(ticket)
        host.engine.offer(null)
        assertFailsWith<IOException> { joiner.dial(host, ticket = ticket) }
        assertEquals(0, asked.size)
    }

    @Test fun `the host in the QR code must be the host that answers`() = strangers(say = true) { host, joiner, asked ->
        Phone("Impostor").use { impostor ->
            val ticket = host.ticket()
            impostor.engine.offer(ticket)
            assertFailsWith<IOException> { joiner.dial(impostor, expect = host.id.certHash, ticket = ticket) }
            assertTrue(joiner.friends.all().isEmpty())
            assertEquals(0, asked.size)
        }
    }

    @Test fun `proof and code depend on the token and both certificates`() {
        val (h, j) = newIdentity("h").certHash to newIdentity("j").certHash
        val token = newToken()
        val base = pairProof(token, h, j).toList()
        assertEquals(base, pairProof(token, h, j).toList())
        assertNotEquals(base, pairProof(newToken(), h, j).toList())
        assertNotEquals(base, pairProof(token, j, j).toList())
        assertNotEquals(base, pairProof(token, h, h).toList())
        val codes = (1..50).map { pairDigits(newToken(), h, j) }
        assertTrue(codes.all { it.length == 4 } && codes.toSet().size > 40)
    }
}
