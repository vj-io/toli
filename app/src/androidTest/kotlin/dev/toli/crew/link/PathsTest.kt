package dev.toli.crew.link

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class PathsTest {
    private val band5 = Radio.Band5
    private val auto = Radio.Auto
    private val r2437 = Radio.Frequency(2437)
    private val r5180 = Radio.Frequency(5180)

    @Test fun theRouterAndThePhoneDecideTheChannel() {
        assertEquals("no router", listOf(band5, auto), radiosFor(null, dualBand = false))
        assertEquals("5 GHz router: share its channel", listOf(r5180, band5, auto), radiosFor(5180, dualBand = false))
        assertEquals("5 GHz router: share its channel", listOf(r5180, band5, auto), radiosFor(5180, dualBand = true))
        assertEquals("2.4 GHz router, two radios", listOf(band5, r2437, auto), radiosFor(2437, dualBand = true))
        assertEquals("2.4 GHz router, one radio", listOf(r2437, auto), radiosFor(2437, dualBand = false))
    }

    @Test fun theCrewAgreesOnWhoComesNext() {
        val order = { self: String -> Connector.succession("a", listOf("a", "b", "c"), self) }
        assertEquals(listOf("a", "b", "c"), order("b"))
        assertEquals("every phone tries the same order", order("b"), order("c"))
        assertEquals("with two phones the other one waits for the anchor", listOf("a"), Connector.succession("a", listOf("a", "b"), "b"))
        assertEquals("an anchor with one friend keeps its own group", listOf("a"), Connector.succession("a", listOf("a", "b"), "a"))
        assertEquals("after a move the new anchor is first", listOf("c", "a", "b"), Connector.succession("c", listOf("a", "b", "c"), "b"))
    }

    @Test fun theDoorTellsDirectFromLan() {
        val direct = AtomicBoolean(false)
        val door = Door(0) { direct.get() }
        fun arrives(at: ServerSocket): Boolean {
            Socket(InetAddress.getLoopbackAddress(), door.port).use { out ->
                at.accept().use { it.getOutputStream().write(7) }
                return out.getInputStream().read() == 7
            }
        }
        assertTrue(arrives(door.lan))
        direct.set(true)
        assertTrue(arrives(door.direct))
        door.close()
    }

    @Test fun closingTheDoorWakesWhoeverWaits() {
        val door = Door(0)
        val woke = AtomicBoolean(false)
        val t = thread { try { door.lan.accept() } catch (_: SocketException) { woke.set(true) } }
        Thread.sleep(100)
        door.close()
        t.join(2_000)
        assertTrue(woke.get())
        assertThrows(SocketException::class.java) { door.lan.accept() }
    }

    @Test fun aTakenPortIsReplaced() {
        val first = Door(0)
        val second = Door(first.port)
        assertFalse(first.port == second.port)
        first.close(); second.close()
    }

    @Test fun diallingFindsTheOneAddressThatAnswers() = runBlocking {
        val lan = LanPath(ApplicationProvider.getApplicationContext())
        val own = lan.addresses()
        assertTrue("the phone must be on Wi-Fi for this test", own.isNotEmpty())
        assertTrue("Wi-Fi Direct is not the LAN: $own", own.none { it.startsWith("192.168.49.") })
        ServerSocket(0).use { server ->
            // 192.0.2.1 is reserved for documents and never answers.
            lan.dial(listOf("192.0.2.1", own.first()), server.localPort, 1_500).let { assertNotNull(it); it!!.close() }
        }
        assertNull(lan.dial(listOf("192.0.2.1"), 47_999, 500))
        assertNull(lan.dial(emptyList(), 47_999, 500))
    }
}
