package dev.toli.crew.link

import android.Manifest
import android.annotation.SuppressLint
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
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import dev.toli.core.link.CrewMsg
import dev.toli.core.link.DirectGroup
import dev.toli.core.link.LinkBench
import dev.toli.core.link.LinkEngine
import dev.toli.core.link.PathKind
import dev.toli.core.sha256
import dev.toli.crew.Device
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.coroutines.resume

/**
 * Measurement commands for adb, debug build only. The DUMP permission keeps other apps out.
 *   adb shell am broadcast -n dev.toli.crew/.link.LinkDebugReceiver --es cmd host --es run r1
 *
 * With the engine: host, join (--es payload), stream (--ei sec, --es cut GROUP|WIFI_DIRECT|LAN, one or more with commas, --ei every ms), echo (--ei n), throughput (--ei mb), drop (--es path LAN),
 * status, resume, leave. The host answers yes to every pairing request, so use it only on your own phones.
 * Radio only, over plain sockets: radio-host, radio-join, radio-echo, radio-throughput, radio-load, radio-leave, radio-status, net, invite, discover.
 * Each command answers with one JSON line under the tag ToliLink. Every path change is logged as {"ev":"peer"}.
 */
class LinkDebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Probe.start(context.applicationContext)
        if (intent.getStringExtra("cmd") in CrewProbe.commands) CrewProbe.run(context.applicationContext, intent) else Probe.run(intent)
    }
}

/** With --ez scan true it shows the scanner and logs the length of what it reads, never the text. */
class LinkDebugActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (intent.getBooleanExtra("scan", false)) setContent { QrScanner(Modifier.fillMaxSize()) { Log.i("ToliLink", "scanned ${it.length} characters, invitation: ${Invite.parse(it) != null}") } }
        else setContentView(TextView(this).apply { text = "Toli link measurement"; textSize = 24f; setPadding(48, 200, 48, 48) })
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

    suspend fun dropGroup() = direct.leave()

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
        val cmd = intent.getStringExtra("cmd") ?: "radio-status"
        val run = intent.getStringExtra("run") ?: ""
        val freq = intent.getIntExtra("freq", 0)
        val group = DirectGroup(intent.getStringExtra("ssid") ?: "DIRECT-tp-Toliprobe", intent.getStringExtra("pass") ?: "probe-only-pass")
        scope.launch {
            val t0 = SystemClock.elapsedRealtime()
            val out = runCatching {
                buildJsonObject {
                    put("cmd", cmd); put("run", run)
                    when (cmd) {
                        "radio-host" -> {
                            // --es freqs 5035,2437 forces the channels to try, the first of them may be one the phone refuses
                            val forced = intent.getStringExtra("freqs")?.split(',')?.map { Radio.Frequency(it.toInt()) }
                            val want = forced ?: if (freq > 0) listOf(Radio.Frequency(freq)) else radiosFor(lan.routerFrequency, false)
                            put("router", lan.routerFrequency); put("asked", want.first().toString())
                            direct(direct.host(group, want))
                            put("ms", SystemClock.elapsedRealtime() - t0)
                        }
                        "radio-join" -> {
                            val s = direct.join(group, freq.takeIf { it > 0 })
                            put("ms", SystemClock.elapsedRealtime() - t0)
                            direct(s)
                            val socket = LanPath.connect(s.ownerAddress!!.hostAddress!!, PORT, 3_000, null)
                            put("socketMs", if (socket == null) -1 else SystemClock.elapsedRealtime() - t0)
                            socket?.close()
                        }
                        "radio-leave" -> direct.leave()
                        "radio-echo" -> echo(intent.getStringExtra("to"), intent.getIntExtra("n", 200), intent.getIntExtra("pause", 0).toLong())
                        "radio-throughput" -> throughput(intent.getStringExtra("to"), intent.getIntExtra("mb", 20))
                        "radio-load" -> load(intent.getStringExtra("to"), intent.getIntExtra("sec", 10))
                        "net" -> net()
                        "invite" -> put("result", invite(requireNotNull(intent.getStringExtra("peer")) { "exact peer name needed" }))
                        "discover" -> put("name", discover())
                    }
                    if (cmd == "radio-status" || cmd == "radio-leave") {
                        direct.state()?.let { direct(it) } ?: put("group", null as String?)
                        put("router", lan.routerFrequency); put("lan", lan.addresses().joinToString()); put("vpn", lan.vpn)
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

    /** With [pause] ms between round trips the radio and the processor may go to rest, as they do under the engine. */
    private suspend fun JsonObjectBuilder.echo(to: String?, n: Int, pause: Long) = open(to).use { s ->
        val i = DataInputStream(s.getInputStream()); val o = s.getOutputStream(); val b = ByteArray(64)
        o.write('E'.code)
        val us = LongArray(n) { if (pause > 0) Thread.sleep(pause); val t = System.nanoTime(); o.write(b); i.readFully(b); (System.nanoTime() - t) / 1000 }.sorted()
        put("path", if (to == null) "direct" else "lan"); put("n", n); put("pause", pause)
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

/** The real engine and connector, with their own saved identity so that the app's pairings are not touched. */
@SuppressLint("StaticFieldLeak") // application context only
private object CrewProbe {
    val commands = setOf("host", "join", "stream", "echo", "throughput", "drop", "status", "resume", "leave")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started: Graph? = null

    private class Graph(c: Context) {
        val store = LinkStore(c, Device(c).name, File(c.noBackupFilesDir, "link-debug.bin"))
        val engine = LinkEngine(store.identity, store)
        val connector = Connector(c, engine, store)
        val bench = LinkBench(engine)
    }

    private fun log(o: JsonObjectBuilder.() -> Unit) { Log.i("ToliLink", buildJsonObject { put("at", SystemClock.elapsedRealtime()); o() }.toString()) }

    @Synchronized private fun graph(c: Context) = started ?: Graph(c).also { g ->
        started = g
        scope.launch { g.engine.pairRequests.collect { log { put("ev", "pair"); put("code", it.code) }; it.answer(true) } }
        scope.launch {
            var last = emptyMap<String, Any?>()
            g.engine.peers.collect { all ->
                val now = all.mapValues { it.value.path to it.value.moves }
                if (now != last) { last = now; log { put("ev", "peer"); put("paths", all.values.joinToString { "${it.node.take(4)} ${it.path} moves ${it.moves}" }) } }
            }
        }
        scope.launch { g.connector.status.map { it.line }.distinctUntilChanged().collect { log { put("ev", "status"); put("line", it.replace(Regex("(for|Joining|join) .*"), "$1 ...")) } } }
        scope.launch {
            // The receiving end of "stream": numbered small messages "i/of" (of is 0 until the last one) and 5 MB blobs.
            var next = 0; var startAt = 0L; var lastAt = 0L; var wrong = 0; var blobs = 0; var badBlobs = 0
            val events = ArrayList<String>() // "gap from+length" for every pause over 100 ms and "blob at", in ms since the first message
            g.engine.inbox.collect { m ->
                val now = SystemClock.elapsedRealtime()
                when (val msg = m.msg) {
                    is CrewMsg.BlobHere -> { events += "blob ${now - startAt}"; if (msg.re == "$blobs" && m.blob?.let(::sha256) == msg.hash) blobs++ else badBlobs++ }
                    is CrewMsg.Cancel -> {
                        val (n, of) = msg.re.split('/').map(String::toInt)
                        if (n == 0) { next = 0; wrong = 0; startAt = now; lastAt = now; blobs = 0; badBlobs = 0; events.clear() }
                        if (n != next) wrong++
                        if (now - lastAt > 100) events += "gap ${lastAt - startAt}+${now - lastAt}"
                        next = n + 1; lastAt = now
                        if (n == of - 1) log { put("ev", "received"); put("small", of); put("lostOrDoubled", wrong); put("blobs", blobs); put("badBlobs", badBlobs); put("events", events.joinToString()) }
                    }
                    else -> {}
                }
            }
        }
    }

    /** Small messages every 20 ms for [sec] seconds. Every [every] ms it starts a blob of 5 MB, and 100 ms later it ends the next path in [cuts] on this phone. */
    private suspend fun stream(g: Graph, peer: String, sec: Int, cuts: List<String>, every: Long) = coroutineScope {
        val start = SystemClock.elapsedRealtime()
        val small = async {
            var i = 0
            while (SystemClock.elapsedRealtime() < start + sec * 1_000L) { g.engine.send(peer, CrewMsg.Cancel("${i++}/0")); delay(20) }
            g.engine.send(peer, CrewMsg.Cancel("$i/${i + 1}"))
            i + 1
        }
        cuts.forEachIndexed { n, cut ->
            val b = Random.nextBytes(5_000_000); val hash = sha256(b)
            delay(start + (n + 1) * every - SystemClock.elapsedRealtime())
            g.engine.send(peer, CrewMsg.BlobHere("$n", hash, true), b)
            delay(100)
            log { put("ev", "cut"); put("what", cut); put("after", SystemClock.elapsedRealtime() - start); put("active", g.engine.peers.value[peer]?.path?.name) }
            when (cut) { "NONE" -> {}; "GROUP" -> Probe.dropGroup(); else -> g.engine.dropPath(peer, PathKind.valueOf(cut)) }
        }
        small.await()
    }

    fun run(c: Context, intent: Intent) {
        val cmd = intent.getStringExtra("cmd")!!; val run = intent.getStringExtra("run") ?: ""
        val g = graph(c)
        scope.launch {
            val t0 = SystemClock.elapsedRealtime()
            try {
                val peer = g.engine.peers.value.values.firstOrNull { it.up }?.node
                val out: JsonObjectBuilder.() -> Unit = when (cmd) {
                    "host" -> g.connector.host().let { { put("payload", it.payload()); put("mhz", it.frequency) } }
                    "join" -> g.connector.join(intent.getStringExtra("payload").orEmpty()) { _, code -> log { put("ev", "code"); put("code", code) } }.let { { put("node", it) } }
                    "resume" -> g.connector.resume().let { { put("resumed", it) } }
                    "leave" -> g.connector.leave().let { {} }
                    "drop" -> g.engine.dropPath(peer!!, PathKind.valueOf(intent.getStringExtra("path")!!)).let { {} }
                    "echo" -> g.bench.echo(peer!!, intent.getIntExtra("n", 200)).let { { put("minUs", it.minUs); put("medianUs", it.medianUs); put("p95Us", it.p95Us); put("maxUs", it.maxUs) } }
                    "throughput" -> g.bench.throughput(peer!!, intent.getIntExtra("mb", 10)).let { { put("mbps", it) } }
                    "stream" -> stream(g, peer!!, intent.getIntExtra("sec", 10), intent.getStringExtra("cut")?.split(',').orEmpty(), intent.getIntExtra("every", 2_000).toLong())
                        .let { { put("sent", it) } }
                    else -> ({
                        put("line", g.connector.status.value.line.replace(Regex("(for|Joining) .*"), "$1 ...")); put("group", g.connector.status.value.direct?.frequency); put("fiveBeside24", g.store.fiveBeside24)
                        put("peerAddrs", g.connector.members().filter { it.node != g.engine.self }.joinToString { it.addrs.toString() })
                        g.engine.peers.value.values.firstOrNull()?.let { p -> put("path", p.path?.name); put("rttMs", p.rttMs); put("moves", p.moves) }
                    })
                }
                log { put("cmd", cmd); put("run", run); put("ms", SystemClock.elapsedRealtime() - t0); out() }
            } catch (e: Exception) {
                log { put("cmd", cmd); put("run", run); put("ms", SystemClock.elapsedRealtime() - t0); put("error", "${e.javaClass.simpleName}: ${e.message}") }
            }
        }
    }
}
