package dev.toli.crew.link

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.InterfaceAddress
import java.net.NetworkInterface
import java.net.Socket

/** The ordinary network: this phone's Wi-Fi, or the hotspot it runs itself. */
class LanPath(context: Context) {
    private val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    @Suppress("DEPRECATION") // The callback API gives the same answer later and needs a registration per caller.
    private fun wifi(): Pair<Network, NetworkCapabilities>? = cm.allNetworks.firstNotNullOfOrNull { n ->
        cm.getNetworkCapabilities(n)
            ?.takeIf { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) }
            ?.let { n to it }
    }

    val network: Network? get() = wifi()?.first

    /** The channel of the router link in MHz, so that a Wi-Fi Direct group can use the same one. Null when not connected. */
    val routerFrequency: Int?
        get() = (wifi()?.second?.transportInfo as? WifiInfo)?.frequency?.takeIf { it > 0 }

    /** A VPN may swallow traffic to nearby phones. */
    @Suppress("DEPRECATION")
    val vpn: Boolean
        get() = cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }

    /**
     * IPv4 addresses another phone on the same Wi-Fi or on this phone's hotspot can dial. USB tethering, mobile data
     * and Wi-Fi Direct interfaces are left out. Interface names, because a hotspot has no Network object.
     */
    fun addresses(): List<String> = own().mapNotNull { it.address.hostAddress }

    private fun own(): List<InterfaceAddress> = runCatching { NetworkInterface.getNetworkInterfaces().toList() }.getOrDefault(emptyList())
        .filter { runCatching { it.isUp }.getOrDefault(false) && WIFI_NAME.containsMatchIn(it.name) }
        .flatMap { it.interfaceAddresses }
        .filter { it.address is Inet4Address && !it.address.isLinkLocalAddress }

    /** True when [addr] is in the subnet of this phone's Wi-Fi or hotspot. An address inside a Wi-Fi Direct group is not. */
    fun isHere(addr: InetAddress): Boolean = own().any { sameSubnet(addr.address, it.address.address, it.networkPrefixLength.toInt()) }

    /** Dials all [addrs] at once and returns the first socket that connects, or null. Does not wait for the others. */
    suspend fun dial(addrs: List<String>, port: Int, limitMs: Int = 3_000): Socket? = coroutineScope {
        val won = Channel<Socket>(1, onUndeliveredElement = Socket::close)
        val net = network
        val tries = launch { addrs.forEach { a -> launch { connect(a, port, limitMs, net)?.let { if (won.trySend(it).isFailure) it.close() } } } }
        tries.invokeOnCompletion { won.close() }
        won.receiveCatching().getOrNull().also { won.cancel(); tries.cancel() }
    }

    companion object {
        internal fun sameSubnet(a: ByteArray, b: ByteArray, prefix: Int): Boolean =
            a.size == b.size && prefix > 0 && (0 until prefix).all { i -> (a[i / 8].toInt() xor b[i / 8].toInt()) shr (7 - i % 8) and 1 == 0 }

        private val WIFI_NAME = Regex("^(wlan|swlan|ap|softap)\\d")

        /** Connects one socket, through [net] when given because mobile data may be the default network. Null when nobody answers. */
        suspend fun connect(addr: String, port: Int, limitMs: Int, net: Network?): Socket? = coroutineScope {
            val s = Socket()
            // A blocking connect ignores cancellation, but closing its socket ends it.
            val guard = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { if (!s.isConnected) s.close() } }
            try {
                withContext(Dispatchers.IO) {
                    net?.bindSocket(s)
                    s.tcpNoDelay = true
                    s.connect(InetSocketAddress(addr, port), limitMs)
                }
                s
            } catch (e: IOException) {
                s.close()
                null
            } finally {
                guard.cancel()
                if (!isActive) s.close()
            }
        }
    }
}
