package dev.toli.crew.link

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import dev.toli.core.link.DirectGroup
import dev.toli.core.link.Member
import dev.toli.core.link.PairTicket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Base64

@RunWith(AndroidJUnit4::class)
class InviteTest {
    private val cert = "ab".repeat(32)
    private val ticket = PairTicket(
        name = "Galaxy A17", cert = cert, token = "A".repeat(22), port = 47800,
        addrs = listOf("172.20.10.2"), direct = DirectGroup("DIRECT-ab-Toli-x1", "a-long-passphrase"),
    )

    private fun parsed(t: PairTicket, f: Int = 2437) = Invite.parse(Invite(t, f).payload())

    @Test fun aGoodInvitationSurvivesTheTrip() {
        assertEquals(Invite(ticket, 5180), parsed(ticket, 5180))
        assertEquals(Invite(ticket.copy(direct = null), 0), parsed(ticket.copy(direct = null), 0))
        assertEquals(Invite(ticket.copy(addrs = emptyList())), Invite.parse("  " + Invite(ticket.copy(addrs = emptyList())).payload() + "\n"))
    }

    @Test fun anythingUnusableIsRefused() {
        val bad = mapOf(
            "version" to ticket.copy(v = 2),
            "short cert" to ticket.copy(cert = cert.drop(1)),
            "upper case cert" to ticket.copy(cert = cert.uppercase()),
            "token" to ticket.copy(token = "A".repeat(21)),
            "token characters" to ticket.copy(token = "A".repeat(21) + "="),
            "system port" to ticket.copy(port = 443),
            "port" to ticket.copy(port = 70_000),
            "host name" to ticket.copy(addrs = listOf("example.com")),
            "public address" to ticket.copy(addrs = listOf("8.8.8.8")),
            "loopback" to ticket.copy(addrs = listOf("127.0.0.1")),
            "172.32 is public" to ticket.copy(addrs = listOf("172.32.0.1")),
            "octet" to ticket.copy(addrs = listOf("10.0.0.256")),
            "five parts" to ticket.copy(addrs = listOf("10.0.0.1.2")),
            "many addresses" to ticket.copy(addrs = List(9) { "10.0.0.$it" }),
            "no way in" to ticket.copy(addrs = emptyList(), direct = null),
            "group name" to ticket.copy(direct = DirectGroup("HomeWifi", "a-long-passphrase")),
            "long group name" to ticket.copy(direct = DirectGroup("DIRECT-ab-" + "x".repeat(23), "a-long-passphrase")),
            "short passphrase" to ticket.copy(direct = DirectGroup("DIRECT-ab-Toli", "1234567")),
            "passphrase characters" to ticket.copy(direct = DirectGroup("DIRECT-ab-Toli", "passphrase\u0000x")),
        )
        assertNotNull("control: the base ticket must pass", parsed(ticket))
        bad.forEach { (what, t) -> assertNull(what, parsed(t)) }
        assertNull("frequency", parsed(ticket, 99))
        listOf("", "toli://join", Invite.PREFIX, Invite.PREFIX + "%%%", Invite.PREFIX + "bm90IGpzb24", "https://example.com/?d=x", Invite(ticket).payload().replace("toli", "http"))
            .forEach { assertNull(it, Invite.parse(it)) }
        val huge = Invite.PREFIX + Base64.getUrlEncoder().encodeToString(ByteArray(5_000))
        assertNull("size", Invite.parse(huge))
    }

    @Test fun namesAreCleaned() {
        assertEquals("Evil name", parsed(ticket.copy(name = "Evil\n‮ name\u0007"))!!.ticket.name)
        assertEquals(40, parsed(ticket.copy(name = "x".repeat(90)))!!.ticket.name.length)
        assertEquals("Phone", parsed(ticket.copy(name = "\n"))!!.ticket.name)
    }

    @Test fun rosterEntriesAreChecked() {
        val m = Member(cert.take(16), "A", cert, listOf("10.0.0.2"), 47800, ticket.direct)
        assertEquals(m, m.checked())
        assertNull("node must belong to the certificate", m.copy(node = "0".repeat(16)).checked())
        assertNull(m.copy(addrs = listOf("1.1.1.1")).checked())
        assertNull(m.copy(direct = DirectGroup("x", "y")).checked())
    }

    @Test fun theScannerReadsAnInvitationFromACameraPlane() {
        val text = Invite(ticket, 2437).payload()
        val side = 480; val stride = 512
        val code = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, side, side)
        val luma = ByteArray(stride * side) { i -> val x = i % stride; if (x < side && code[x, i / stride]) 20 else 230.toByte() }
        assertEquals(text, decodeQr(luma, stride, side, side))
        assertNull(decodeQr(ByteArray(stride * side) { 120 }, stride, side, side))
    }
}
