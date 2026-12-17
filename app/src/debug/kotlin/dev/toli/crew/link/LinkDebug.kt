package dev.toli.crew.link

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import android.widget.TextView
import dev.toli.core.link.DirectGroup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.thread
import kotlin.coroutines.resume

/**
 * Measurement commands for adb, debug build only. The DUMP permission keeps other apps out.
 *   adb shell am broadcast -n dev.toli.crew/.link.LinkDebugReceiver --es cmd host --es run r1 [--ei freq 2437]
 * Each command answers with one JSON line under the tag ToliLink.
 */
class LinkDebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Probe.start(context.applicationContext)
        Probe.run(intent)
    }
}

class LinkDebugActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(TextView(this).apply { text = "Toli link measurement"; textSize = 24f; setPadding(48, 200, 48, 48) })
        Probe.start(applicationContext)
        // Without a foreground service Android cuts the sockets as soon as another app comes to the front.
        LinkService.show(this, "a measurement", working = intent.getBooleanExtra("working", false))
        // Some phones (OnePlus) refuse `pm grant`, so the owner answers the normal dialog here.
        val need = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
        if (checkSelfPermission(need) != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf(need), 1)
    }
}

/** Plain sockets, so that the radio is measured without the engine. */
@SuppressLint("StaticFieldLeak") // application context only
private object Probe {
    private const val PORT = 47801
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var context: Context
    private lateinit var direct: WifiDirectPath
    private lateinit var lan: LanPath

    @Synchronized fun start(c: Context) {
        if (::context.isInitialized) return
        context = c
        direct = WifiDirectPath(c)
        lan = LanPath(c)
        thread(isDaemon = true) {
            val server = ServerSocket(PORT)
            while (true) { val s = server.accept(); thread(isDaemon = true) { runCatching { s.use(::serve) } } }
        }
    }

    private fun serve(s: Socket) {
        s.tcpNoDelay = true
        val i = DataInputStream(s.getInputStream())
        val o = DataOutputStream(s.getOutputStream())
        when (i.read()) {
            'E'.code -> { val b = ByteArray(64); while (true) { i.readFully(b); o.write(b) } }
            'T'.code -> { val b = ByteArray(1 shl 16); var n = 0L; while (true) { val r = i.read(b); if (r < 0) break; n += r }; o.writeLong(n) }
        }
    }

    fun run(intent: Intent) {
        val cmd = intent.getStringExtra("cmd") ?: "status"
        val run = intent.getStringExtra("run") ?: ""
        val freq = intent.getIntExtra("freq", 0)
        val group = DirectGroup(intent.getStringExtra("ssid") ?: "DIRECT-tp-Toliprobe", intent.getStringExtra("pass") ?: "probe-only-pass")
        scope.launch {
            val t0 = SystemClock.elapsedRealtime()
            val out = runCatching {
                buildJsonObject {
                    put("cmd", cmd); put("run", run)
                    when (cmd) {
                        "host" -> {
                            // --es freqs 5035,2437 forces the channels to try, the first of them may be one the phone refuses
                            val forced = intent.getStringExtra("freqs")?.split(',')?.map { Radio.Frequency(it.toInt()) }
                            val want = forced ?: if (freq > 0) listOf(Radio.Frequency(freq)) else radiosFor(lan.routerFrequency, lan.dualBand)
                            put("router", lan.routerFrequency); put("asked", want.first().toString())
                            direct(direct.host(group, want))
                            put("ms", SystemClock.elapsedRealtime() - t0)
                        }
                        "join" -> {
                            val s = direct.join(group, freq.takeIf { it > 0 })
                            put("ms", SystemClock.elapsedRealtime() - t0)
                            direct(s)
                            val socket = LanPath.connect(s.ownerAddress!!.hostAddress!!, PORT, 3_000, null)
                            put("socketMs", if (socket == null) -1 else SystemClock.elapsedRealtime() - t0)
                            socket?.close()
                        }
                        "leave" -> direct.leave()
                        "echo" -> echo(intent.getStringExtra("to"), intent.getIntExtra("n", 200))
                        "throughput" -> throughput(intent.getStringExtra("to"), intent.getIntExtra("mb", 20))
                        "load" -> load(intent.getStringExtra("to"), intent.getIntExtra("sec", 10))
                        "net" -> net()
                        "invite" -> put("result", invite(requireNotNull(intent.getStringExtra("peer")) { "exact peer name needed" }))
                        "discover" -> put("name", discover())
                    }
                    if (cmd == "status" || cmd == "leave") {
                        direct.state()?.let { direct(it) } ?: put("group", null as String?)
                        put("router", lan.routerFrequency); put("lan", lan.addresses().joinToString()); put("vpn", lan.vpn); put("dualBand", lan.dualBand)
                    }
                }
            }.getOrElse { e -> buildJsonObject { put("cmd", cmd); put("run", run); put("ms", SystemClock.elapsedRealtime() - t0); put("error", "${e.javaClass.simpleName}: ${e.message}") } }
            Log.i("ToliLink", out.toString())
        }
    }

    private fun JsonObjectBuilder.direct(s: DirectState) {
        put("group", s.ssid); put("owner", s.isOwner); put("mhz", s.frequency); put("ownerIp", s.ownerAddress?.hostAddress); put("clients", s.clients)
    }

    /** [to] is an address on the normal network, or null for the Wi-Fi Direct owner. */
    private suspend fun open(to: String?): Socket =
        (if (to != null) lan.dial(listOf(to), PORT) else LanPath.connect(direct.state()?.ownerAddress?.hostAddress ?: error("no group"), PORT, 3_000, null))
            ?: error("no answer")

    private suspend fun JsonObjectBuilder.echo(to: String?, n: Int) = open(to).use { s ->
        val i = DataInputStream(s.getInputStream()); val o = s.getOutputStream(); val b = ByteArray(64)
        o.write('E'.code)
        val us = LongArray(n) { val t = System.nanoTime(); o.write(b); i.readFully(b); (System.nanoTime() - t) / 1000 }.sorted()
        put("path", if (to == null) "direct" else "lan"); put("n", n)
        put("minUs", us.first()); put("medianUs", us[n / 2]); put("p95Us", us[n * 95 / 100]); put("maxUs", us.last())
    }

    private suspend fun JsonObjectBuilder.throughput(to: String?, mb: Int) = open(to).use { s ->
        val o = s.getOutputStream(); val b = ByteArray(1 shl 16); val total = mb * 1_000_000L; var left = total
        val t = System.nanoTime()
        o.write('T'.code)
        while (left > 0) { val k = minOf(left, b.size.toLong()).toInt(); o.write(b, 0, k); left -= k }
        s.shutdownOutput()
        val got = DataInputStream(s.getInputStream()).readLong()
        val sec = (System.nanoTime() - t) / 1e9
        put("path", if (to == null) "direct" else "lan"); put("bytes", got); put("sec", sec); put("mbps", got * 8 / 1e6 / sec)
    }

    /** Sends as fast as it can for [sec] seconds, so that other things can be measured meanwhile. */
    private suspend fun JsonObjectBuilder.load(to: String?, sec: Int) = open(to).use { s ->
        val o = s.getOutputStream(); val b = ByteArray(1 shl 16); val t = System.nanoTime()
        o.write('T'.code)
        while (System.nanoTime() - t < sec * 1_000_000_000L) o.write(b)
        s.shutdownOutput()
        val got = DataInputStream(s.getInputStream()).readLong(); val took = (System.nanoTime() - t) / 1e9
        put("path", if (to == null) "direct" else "lan"); put("bytes", got); put("sec", took); put("mbps", got * 8 / 1e6 / took)
    }

    /** Internet through the normal Wi-Fi network object, so a group cannot answer for it. */
    private fun JsonObjectBuilder.net() {
        val n = lan.network
        put("wifi", n != null); put("lan", lan.addresses().joinToString()); put("router", lan.routerFrequency)
        if (n != null) {
            val t = SystemClock.elapsedRealtime()
            val c = n.openConnection(URL("https://www.gstatic.com/generate_204")) as HttpsURLConnection
            c.connectTimeout = 5_000; c.readTimeout = 5_000
            put("http", c.responseCode); put("httpMs", SystemClock.elapsedRealtime() - t)
            c.disconnect()
        }
    }

    /** Makes this phone visible to [invite] on the other phone and returns the name it shows there. */
    @SuppressLint("MissingPermission")
    private suspend fun discover(): String? {
        val m = context.getSystemService(WifiP2pManager::class.java)
        val ch = m.initialize(context, Looper.getMainLooper(), null)
        m.discoverPeers(ch, null)
        return suspendCancellableCoroutine { k -> m.requestDeviceInfo(ch) { k.resume(it?.deviceName) } }
    }

    /** Positive control for the dialog watch: an ordinary invitation without credentials, which must raise a dialog on the peer. */
    @SuppressLint("MissingPermission")
    private suspend fun invite(peer: String): String {
        val m = context.getSystemService(WifiP2pManager::class.java)
        val ch = m.initialize(context, Looper.getMainLooper(), null)
        m.discoverPeers(ch, null)
        val device = withTimeoutOrNull(20_000) {
            while (true) {
                val found = suspendCancellableCoroutine { k -> m.requestPeers(ch) { k.resume(it.deviceList.toList()) } }
                found.firstOrNull { it.deviceName == peer }?.let { return@withTimeoutOrNull it }
                delay(500)
            }
            @Suppress("UNREACHABLE_CODE") null
        } ?: return "peer not found"
        val code = suspendCancellableCoroutine { k ->
            m.connect(ch, WifiP2pConfig().apply { deviceAddress = device.deviceAddress }, object : WifiP2pManager.ActionListener {
                override fun onSuccess() = k.resume(0)
                override fun onFailure(reason: Int) = k.resume(100 + reason)
            })
        }
        delay(8_000)
        m.cancelConnect(ch, null); m.stopPeerDiscovery(ch, null); m.removeGroup(ch, null)
        ch.close()
        return "invited ${device.deviceName}, code $code"
    }
}
