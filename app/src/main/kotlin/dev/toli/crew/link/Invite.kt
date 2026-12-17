package dev.toli.crew.link

import dev.toli.core.ToliJson
import dev.toli.core.link.DirectGroup
import dev.toli.core.link.Member
import dev.toli.core.link.PairTicket
import kotlinx.serialization.Serializable
import java.util.Base64

/** What the QR code says: the engine's ticket and the channel of the Wi-Fi Direct group, so that the joiner scans one channel first. */
@Serializable
data class Invite(val ticket: PairTicket, val frequency: Int = 0) {
    fun payload(): String =
        PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(ToliJson.encodeToString(serializer(), this).encodeToByteArray())

    companion object {
        const val PREFIX = "toli://join?d="
        private const val MAX_CHARS = 2_000

        /** Null when [text] is not a usable Toli invitation. The text comes from any QR code or link, so nothing in it is trusted. */
        fun parse(text: String): Invite? {
            val t = text.trim()
            if (t.length > MAX_CHARS || !t.startsWith(PREFIX)) return null
            val invite = runCatching {
                ToliJson.decodeFromString(serializer(), Base64.getUrlDecoder().decode(t.removePrefix(PREFIX)).decodeToString(throwOnInvalidSequence = true))
            }.getOrNull() ?: return null
            return invite.copy(ticket = invite.ticket.copy(name = cleanName(invite.ticket.name))).takeIf { it.valid() }
        }
    }

    private fun valid() = ticket.v == 1 && HASH.matches(ticket.cert) && TOKEN.matches(ticket.token) && ticket.port in PORTS &&
        ticket.addrs.size <= MAX_ADDRS && ticket.addrs.all(::isNearbyAddress) && (ticket.direct?.let(::isUsable) ?: true) &&
        (ticket.addrs.isNotEmpty() || ticket.direct != null) && (frequency == 0 || frequency in 2_400..7_200)
}

/** A roster entry from another phone, or null when any part of it is unusable. */
internal fun Member.checked(): Member? = takeIf {
    HASH.matches(certHash) && node == certHash.take(16) && (port == 0 || port in PORTS) &&
        addrs.size <= MAX_ADDRS && addrs.all(::isNearbyAddress) && (direct?.let(::isUsable) ?: true)
}?.copy(name = cleanName(name))

private val HASH = Regex("[0-9a-f]{64}")
private val TOKEN = Regex("[A-Za-z0-9_-]{22}")
private val SSID = Regex("DIRECT-[a-zA-Z0-9]{2}[\\x20-\\x7E]*")
private val PASS = Regex("[\\x20-\\x7E]{8,63}")
private val PORTS = 1_024..65_535
private const val MAX_ADDRS = 8

private fun isUsable(g: DirectGroup) = g.ssid.length <= 32 && SSID.matches(g.ssid) && PASS.matches(g.pass)

/** Only literal private IPv4 addresses, so that an invitation cannot make the phone look up a name or call a server. */
private fun isNearbyAddress(a: String): Boolean {
    val p = a.split('.').map { part -> part.takeIf { it.length in 1..3 && it.all(Char::isDigit) }?.toInt() ?: return false }
    if (p.size != 4 || p.any { it > 255 }) return false
    return p[0] == 10 || (p[0] == 172 && p[1] in 16..31) || (p[0] == 192 && p[1] == 168)
}

private fun cleanName(name: String) = name.filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }.trim().take(40).ifEmpty { "Phone" }
