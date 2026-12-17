package dev.toli.crew.link

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.toli.core.link.CrewMsg
import dev.toli.core.link.DirectGroup
import dev.toli.core.link.LinkEngine
import dev.toli.core.link.Member
import dev.toli.core.link.PathKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.Socket

/** One real phone: it raises its real Wi-Fi Direct group, and a second engine in the same process plays the other phone. */
@RunWith(AndroidJUnit4::class)
class ConnectorTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val files = listOf("a", "b").map { File(context.cacheDir, "connector-$it.bin") }
    private val store = LinkStore(context, "Host", files[0])
    private val engine = LinkEngine(store.identity, store)
    private val connector = Connector(context, engine, store)
    private val otherStore = LinkStore(context, "Guest", files[1])
    private val other = LinkEngine(otherStore.identity, otherStore)

    @After fun clean() = runBlocking { connector.leave(); engine.stop(); other.stop(); files.forEach { it.delete() } }

    private suspend fun until(what: String, test: () -> Boolean) = withTimeout(10_000) { while (!test()) kotlinx.coroutines.delay(50) }.also { assertTrue(what, test()) }

    @Test fun aGuestPairsAndTheInvitationIsReplaced() = runBlocking {
        val invite = connector.host()
        assertNotNull(Invite.parse(invite.payload()))
        assertNotNull("the group is up", invite.ticket.direct)
        kotlinx.coroutines.delay(1_500) // the loops have looked at addresses and channel by now
        assertEquals("the code on the screen stays good", invite.ticket.token, connector.invite.value?.ticket?.token)
        val yes = launch(Dispatchers.Default) { engine.pairRequests.first().answer(true) }
        other.connected(Socket(invite.ticket.addrs.first(), invite.ticket.port), PathKind.LAN, invite.ticket.cert, invite.ticket)
        yes.join()
        until("the guest is in the crew") { connector.members().any { it.node == other.self } }
        until("the next phone gets a new ticket") { connector.invite.value?.ticket?.token != invite.ticket.token }
        val guest = connector.members().first { it.node == other.self }
        assertNotNull("the Lead names the group the guest would raise", guest.direct)
        assertNotEquals(store.group(engine.self), guest.direct)
        assertEquals("and the crew is saved", connector.members().map { it.node }, store.crew?.members?.map { it.node })
        connector.closePairing()
        assertNull(connector.invite.value)
        connector.leave()
        assertTrue("leaving forgets the guest, so it needs a new code", store.all().isEmpty())
    }

    @Test fun aRosterIsCheckedBeforeItIsUsed() = runBlocking {
        connector.host()
        val cert = otherStore.identity.certHash
        val good = Member(other.self, "Guest", cert, listOf("10.0.0.9"), 47_800, DirectGroup("DIRECT-zz-Toli", "a-long-passphrase"))
        val bad = good.copy(node = "0123456789abcdef", certHash = "cd".repeat(32))
        val me = connector.members().single()
        connector.use(CrewMsg.Roster(1, engine.self, listOf(me, good, bad), emptyMap()))
        assertEquals(listOf(engine.self, other.self), connector.members().map { it.node })
        assertTrue("phones of the crew trust each other without a new code", store.all().any { it.certHash == cert })
        assertFalse(store.all().any { it.certHash == bad.certHash })
        connector.use(CrewMsg.Roster(2, engine.self, listOf(good), emptyMap()))
        assertEquals("a roster without this phone changes nothing", 2, connector.members().size)
    }

    @Test fun badInvitationsAreRefusedInPlainWords() = runBlocking {
        fun why(payload: String) = runBlocking { runCatching { connector.join(payload) { _, _ -> } }.exceptionOrNull()?.message }
        assertEquals("This is not a Toli invitation.", why("https://example.com"))
        val own = connector.host().payload()
        assertEquals("This is this phone's own invitation.", why(own))
        assertNotNull("the crew survives both", connector.invite.value)
    }

    @Test fun leavingEndsEverything() = runBlocking {
        val invite = connector.host()
        connector.leave()
        assertNull(connector.invite.value); assertNull(store.crew); assertTrue(connector.members().isEmpty())
        assertTrue("the port is closed", runCatching { Socket(invite.ticket.addrs.first(), invite.ticket.port).close() }.isFailure)
        assertFalse(connector.resume())
    }
}
