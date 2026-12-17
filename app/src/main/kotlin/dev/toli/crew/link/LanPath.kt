package dev.toli.crew.link

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.InetSocketAddress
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

    /** True when this phone says that it runs 2.4 and 5 GHz at the same time. Phones before Android 14 cannot say. */
    val dualBand: Boolean = Build.VERSION.SDK_INT >= 34 &&
        context.applicationContext.getSystemService(WifiManager::class.java).isDualBandSimultaneousSupported

    /** A VPN may swallow traffic to nearby phones. */
    @Suppress("DEPRECATION")
    val vpn: Boolean
        get() = cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }

    /**
     * IPv4 addresses another phone on the same Wi-Fi or on this phone's hotspot can dial. USB tethering, mobile data
     * and Wi-Fi Direct interfaces are left out. Interface names, because a hotspot has no Network object.
     */
    fun addresses(): List<String> = runCatching { NetworkInterface.getNetworkInterfaces().toList() }.getOrDefault(emptyList())
        .filter { it.isUp && WIFI_NAME.containsMatchIn(it.name) }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
        .mapNotNull { it.hostAddress }

    /** Dials all [addrs] at once and returns the first socket that connects, or null. */
    suspend fun dial(addrs: List<String>, port: Int, limitMs: Int = 3_000): Socket? = coroutineScope {
        val won = Channel<Socket>(1)
        val net = network
        val tries = addrs.map { addr -> launch(Dispatchers.IO) { connect(addr, port, limitMs, net)?.let { if (!won.trySend(it).isSuccess) it.close() } } }
        val all = async { tries.forEach { it.join() } }
        all.invokeOnCompletion { won.close() }
        val first = withTimeoutOrNull(limitMs + 500L) { won.receiveCatching().getOrNull() }
        tries.forEach { it.cancel() }
        all.cancel()
        first
    }

    companion object {
        private val WIFI_NAME = Regex("^(wlan|swlan|ap|softap)\\d")

        /** Connects one socket, through [net] when given because mobile data may be the default network. */
        suspend fun connect(addr: String, port: Int, limitMs: Int, net: Network?): Socket? {
            val s = Socket()
            return try {
                runInterruptible(Dispatchers.IO) {
                    net?.bindSocket(s)
                    s.tcpNoDelay = true
                    s.connect(InetSocketAddress(addr, port), limitMs)
                }
                s
            } catch (e: CancellationException) {
                s.close(); throw e
            } catch (e: Exception) {
                s.close(); null
            }
        }
    }
}
