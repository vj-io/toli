package dev.toli.crew.link

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.WifiP2pManager.ActionListener
import android.os.Looper
import dev.toli.core.link.DirectGroup
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress

/** The Wi-Fi Direct group this phone is in right now. */
data class DirectState(
    val ssid: String,
    val isOwner: Boolean,
    val frequency: Int,
    val ownerAddress: InetAddress?,
    val clients: Int,
)

class DirectFailed(message: String) : Exception(message)

sealed interface Radio {
    data class Frequency(val mhz: Int) : Radio
    data object Band5 : Radio
    data object Auto : Radio
}

/**
 * Where to raise a group, best first. This is the one place to change when a phone behaves differently.
 *
 * On a 5 GHz router the group asks for the router's channel, so that one radio serves both. That case comes from published
 * measurements and was not measured by us. On a 2.4 GHz router it depends on the phone that hosts: one of our test phones was
 * faster on 5 GHz, the other hopped between the two channels and was far slower (docs/bench/link.md). So 5 GHz comes
 * first only when [fiveBeside24] says that this phone was measured to be better there.
 */
fun radiosFor(routerFrequency: Int?, fiveBeside24: Boolean): List<Radio> = when {
    routerFrequency == null -> listOf(Radio.Band5, Radio.Auto)
    routerFrequency in 5150..5895 -> listOf(Radio.Frequency(routerFrequency), Radio.Band5, Radio.Auto)
    fiveBeside24 -> listOf(Radio.Band5, Radio.Frequency(routerFrequency), Radio.Auto)
    else -> listOf(Radio.Frequency(routerFrequency), Radio.Auto)
}

/**
 * Raises or joins a Wi-Fi Direct group whose name and passphrase are known in advance, which needs no system dialog.
 * The phone's normal Wi-Fi stays connected. Callers must hold NEARBY_WIFI_DEVICES (API 33+) or ACCESS_FINE_LOCATION.
 *
 * The system's own callbacks are not enough: success of connect() only means that a scan started, and the connection
 * broadcast can be withheld. So both sides poll the group until it is really usable.
 */
@SuppressLint("MissingPermission")
class WifiDirectPath(context: Context) {
    private val app = context.applicationContext
    private val manager: WifiP2pManager? = app.getSystemService(WifiP2pManager::class.java)
    private var channel: WifiP2pManager.Channel? = null
    private val lock = Mutex()

    val supported: Boolean get() = manager != null

    /** Raises [group] on the first of [radios] that works and returns the real state. */
    suspend fun host(group: DirectGroup, radios: List<Radio>): DirectState = lock.withLock {
        state()?.let { if (it.isOwner && it.ssid == group.ssid) return it }
        var why = ""
        for (radio in radios) {
            for (attempt in 0..2) {
                clear()
                val refused = act { createGroup(it.channel, config(group, radio), it.listener) }
                if (refused == null) {
                    poll(HOST_LIMIT_MS) { state()?.takeIf { it.isOwner && it.ssid == group.ssid && it.ownerAddress != null } }
                        ?.let { return it }
                    why = "the group did not start in time"
                    break
                }
                why = reason(refused)
                if (refused != WifiP2pManager.BUSY) break
                delay(300L shl attempt)
            }
        }
        clear()
        throw DirectFailed("Could not start Wi-Fi Direct: $why")
    }

    /** Joins [group] and returns its state with the owner's address. Looks on [frequency] first, then everywhere. */
    suspend fun join(group: DirectGroup, frequency: Int?, limitMs: Long = JOIN_LIMIT_MS): DirectState = lock.withLock {
        state()?.let { if (!it.isOwner && it.ssid == group.ssid && it.ownerAddress != null) return it }
        var why = "the other phone was not found"
        val joined = withTimeoutOrNull(limitMs) {
            var radio = frequency?.let(Radio::Frequency) ?: Radio.Auto
            var attempt = 0
            while (true) {
                clear()
                val refused = act { connect(it.channel, config(group, radio), it.listener) }
                if (refused == null) {
                    val slice = if (radio is Radio.Frequency) HINT_LIMIT_MS else limitMs
                    poll(slice) { state()?.takeIf { !it.isOwner && it.ssid == group.ssid && it.ownerAddress != null } }
                        ?.let { return@withTimeoutOrNull it }
                    radio = Radio.Auto
                } else {
                    why = reason(refused)
                    delay(300L shl attempt.coerceAtMost(3))
                    attempt++
                }
            }
            @Suppress("UNREACHABLE_CODE") null
        }
        if (joined == null) {
            clear()
            throw DirectFailed("Could not join over Wi-Fi Direct: $why")
        }
        joined
    }

    /** Leaves or ends the current group. */
    suspend fun leave() = lock.withLock { clear() }

    suspend fun state(): DirectState? {
        val (info, group) = read()
        if (group == null) return null
        return DirectState(
            ssid = group.networkName.orEmpty(),
            isOwner = group.isGroupOwner,
            frequency = group.frequency,
            ownerAddress = info?.takeIf { it.groupFormed }?.groupOwnerAddress,
            clients = group.clientList.size,
        )
    }

    private suspend fun read(): Pair<WifiP2pInfo?, WifiP2pGroup?> {
        val ch = open() ?: return null to null
        val info = CompletableDeferred<WifiP2pInfo?>()
        val group = CompletableDeferred<WifiP2pGroup?>()
        manager!!.requestConnectionInfo(ch) { info.complete(it) }
        manager.requestGroupInfo(ch) { group.complete(it) }
        return withTimeoutOrNull(CALL_LIMIT_MS) { info.await() to group.await() } ?: (null to null)
    }

    /** A group left over from an earlier run makes every call fail with BUSY, so remove it and wait until it is gone. */
    private suspend fun clear() {
        if (read().second == null) {
            act { cancelConnect(it.channel, it.listener) }
            return
        }
        act { removeGroup(it.channel, it.listener) }
        poll(CALL_LIMIT_MS) { if (read().second == null) Unit else null }
    }

    private class Call(val channel: WifiP2pManager.Channel, val listener: ActionListener)

    /** Null on success, else the failure code. */
    private suspend fun act(call: WifiP2pManager.(Call) -> Unit): Int? {
        val ch = open() ?: return WifiP2pManager.P2P_UNSUPPORTED
        val done = CompletableDeferred<Int?>()
        manager!!.call(Call(ch, object : ActionListener {
            override fun onSuccess() { done.complete(null) }
            override fun onFailure(reason: Int) { done.complete(reason) }
        }))
        return withTimeoutOrNull(CALL_LIMIT_MS) { done.await() ?: OK }.let { if (it == OK) null else it ?: WifiP2pManager.ERROR }
    }

    private fun open(): WifiP2pManager.Channel? {
        channel?.let { return it }
        return manager?.initialize(app, Looper.getMainLooper()) { channel = null }.also { channel = it }
    }

    private suspend fun <T : Any> poll(limitMs: Long, look: suspend () -> T?): T? = withTimeoutOrNull(limitMs) {
        var found = look()
        while (found == null) { delay(POLL_MS); found = look() }
        found
    }

    private fun reason(code: Int) = when (code) {
        WifiP2pManager.P2P_UNSUPPORTED -> "this phone has no Wi-Fi Direct"
        WifiP2pManager.BUSY -> "Wi-Fi Direct is busy"
        WifiP2pManager.NO_PERMISSION -> "the nearby devices permission is missing"
        else -> "the phone refused (is Wi-Fi on?)"
    }

    private fun config(group: DirectGroup, radio: Radio): WifiP2pConfig = WifiP2pConfig.Builder()
        .setNetworkName(group.ssid)
        .setPassphrase(group.pass)
        .apply {
            when (radio) {
                is Radio.Frequency -> setGroupOperatingFrequency(radio.mhz)
                Radio.Band5 -> setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ)
                Radio.Auto -> setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_AUTO)
            }
        }.build()

    companion object {
        const val JOIN_LIMIT_MS = 12_000L
        /** A join that works on the hinted channel took at most 3 s on the test phones. */
        private const val HINT_LIMIT_MS = 4_000L
        private const val HOST_LIMIT_MS = 5_000L
        private const val CALL_LIMIT_MS = 3_000L
        private const val POLL_MS = 50L
        private const val OK = -1
    }
}
