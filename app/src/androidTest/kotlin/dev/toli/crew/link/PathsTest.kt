package dev.toli.crew.link

import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket

@RunWith(AndroidJUnit4::class)
class PathsTest {
    private val band5 = Radio.Band5
    private val auto = Radio.Auto
    private val r2437 = Radio.Frequency(2437)
    private val r5180 = Radio.Frequency(5180)

    @Test fun theRouterAndThePhoneDecideTheChannel() {
        assertEquals("no router", listOf(band5, auto), radiosFor(null, fiveBeside24 = false))
        assertEquals("5 GHz router: share its channel", listOf(r5180, band5, auto), radiosFor(5180, fiveBeside24 = false))
        assertEquals("5 GHz router: share its channel", listOf(r5180, band5, auto), radiosFor(5180, fiveBeside24 = true))
        assertEquals("2.4 GHz router, 5 GHz measured better", listOf(band5, r2437, auto), radiosFor(2437, fiveBeside24 = true))
        assertEquals("2.4 GHz router, not measured or worse", listOf(r2437, auto), radiosFor(2437, fiveBeside24 = false))
    }

    @Test fun theCrewAgreesOnWhoComesNext() {
        val order = { self: String -> Connector.succession("a", listOf("a", "b", "c"), self) }
        assertEquals(listOf("a", "b", "c"), order("b"))
        assertEquals("every phone tries the same order", order("b"), order("c"))
        assertEquals("with two phones the other one waits for the anchor", listOf("a"), Connector.succession("a", listOf("a", "b"), "b"))
        assertEquals("an anchor with one friend keeps its own group", listOf("a"), Connector.succession("a", listOf("a", "b"), "a"))
        assertEquals("after a move the new anchor is first", listOf("c", "a", "b"), Connector.succession("c", listOf("a", "b", "c"), "b"))
    }

    @Test fun fiveGigahertzMustWinOnBothCounts() {
        val safe = Speed(echoUs = 7_000, mbps = 27.0)
        assertTrue(Speed(4_000, 220.0).beats(safe))
        assertFalse("fast but slow to answer", Speed(102_000, 60.0).beats(safe))
        assertFalse("quick but thin", Speed(4_000, 20.0).beats(safe))
    }

    @Test fun onlyTheWifiSubnetCountsAsLan() {
        fun same(a: String, b: String, prefix: Int) = LanPath.sameSubnet(InetAddress.getByName(a).address, InetAddress.getByName(b).address, prefix)
        assertTrue(same("172.20.10.2", "172.20.10.14", 28))
        assertFalse(same("172.20.10.2", "172.20.10.17", 28))
        assertFalse(same("172.20.10.2", "192.168.49.1", 28))
        assertFalse(same("172.20.10.2", "172.20.10.2", 0))
        val lan = LanPath(ApplicationProvider.getApplicationContext())
        assertTrue("control: this phone's own address", lan.isHere(InetAddress.getByName(lan.addresses().first())))
        assertFalse("a Wi-Fi Direct address", lan.isHere(InetAddress.getByName("192.168.49.1")))
    }

    @Test fun diallingFindsTheOneAddressThatAnswers() = runBlocking {
        val lan = LanPath(ApplicationProvider.getApplicationContext())
        val own = lan.addresses()
        assertTrue("the phone must be on Wi-Fi for this test", own.isNotEmpty())
        assertTrue("Wi-Fi Direct is not the LAN: $own", own.none { it.startsWith("192.168.49.") })
        ServerSocket(0).use { server ->
            // 192.0.2.1 is reserved for documents and never answers.
            val start = SystemClock.elapsedRealtime()
            lan.dial(listOf("192.0.2.1", own.first()), server.localPort, 3_000).let { assertNotNull(it); it!!.close() }
            val ms = SystemClock.elapsedRealtime() - start
            assertTrue("a dead address must not hold up a live one: $ms ms", ms < 1_000)
        }
        assertNull(lan.dial(listOf("192.0.2.1"), 47_999, 500))
        assertNull(lan.dial(emptyList(), 47_999, 500))
    }
}
