package dev.toli.crew.link

import android.annotation.SuppressLint
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import dev.toli.core.Hash
import dev.toli.core.sha256
import java.net.Inet4Address
import java.security.SecureRandom

/**
 * Finds paired phones on the same Wi-Fi after their address changed. The service carries a salted tag instead of a name,
 * so only a phone that already knows the certificate hash can tell whose it is.
 */
class LanFinder(context: Context, private val lan: LanPath) {
    private val nsd = context.applicationContext.getSystemService(NsdManager::class.java)
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null

    /** [friends] is asked at each find. [found] gets the friend's certificate hash, address and port, on any thread. */
    @Synchronized
    fun start(self: Hash, port: Int, friends: () -> List<Hash>, found: (Hash, String, Int) -> Unit) {
        stop()
        val salt = ByteArray(4).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        val mine = NsdServiceInfo().apply {
            serviceName = "toli-$salt"
            serviceType = TYPE
            this.port = port
            setAttribute("s", salt)
            setAttribute("t", tag(salt, self))
        }
        registration = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) {}
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) {}
        }.also { nsd.registerService(mine, NsdManager.PROTOCOL_DNS_SD, it) }
        discovery = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                if (!info.serviceName.startsWith("toli-$salt")) resolve(info, friends, found, tries = 5)
            }
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) {}
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
        }.also { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, it) }
    }

    @Synchronized
    fun stop() {
        registration?.let { runCatching { nsd.unregisterService(it) } }
        discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        registration = null
        discovery = null
    }

    @Suppress("DEPRECATION") // The replacement needs API 34.
    private fun resolve(info: NsdServiceInfo, friends: () -> List<Hash>, found: (Hash, String, Int) -> Unit, tries: Int) {
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onServiceResolved(r: NsdServiceInfo) {
                val salt = r.attributes["s"]?.decodeToString() ?: return
                val tag = r.attributes["t"]?.decodeToString() ?: return
                // Phones also answer inside the Wi-Fi Direct group. Such an address is not a second path.
                val all = if (Build.VERSION.SDK_INT >= 34) r.hostAddresses else listOfNotNull(r.host)
                val addr = all.firstOrNull { it is Inet4Address && lan.isHere(it) }?.hostAddress ?: return
                friends().firstOrNull { tag(salt, it) == tag }?.let { found(it, addr, r.port) }
            }
            // Only one resolve may run at a time on older phones.
            override fun onResolveFailed(i: NsdServiceInfo, code: Int) {
                if (tries > 1) android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ resolve(info, friends, found, tries - 1) }, 500)
            }
        })
    }

    companion object {
        private const val TYPE = "_toli._tcp"
        internal fun tag(salt: String, cert: Hash) = sha256("$salt:$cert").take(12)
    }
}
