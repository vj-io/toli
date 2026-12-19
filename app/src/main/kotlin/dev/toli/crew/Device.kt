package dev.toli.crew

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import dev.toli.core.NodeId
import dev.toli.core.crew.NodeStatus
import dev.toli.crew.ui.Reading
import java.io.File

/** What this phone can say about itself. Values it does not report stay null. */
class Device(private val context: Context) {
    private val activity = context.getSystemService(ActivityManager::class.java)
    private val battery = context.getSystemService(BatteryManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)

    /** The name the owner gave the phone, or its model. */
    val name: String = (Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) ?: Build.MODEL)
        .filter { !it.isISOControl() }.trim().take(40).ifEmpty { Build.MODEL }

    // Android answers getThermalHeadroom with NaN when asked more than about once a second, so one value is kept for 5 s.
    private var headroomAt = 0L
    private var headroom: Float? = null

    @Synchronized
    private fun headroom(): Float? {
        val now = System.nanoTime() / 1_000_000
        if (Build.VERSION.SDK_INT >= 30 && (headroomAt == 0L || now - headroomAt > 5_000)) {
            headroomAt = now
            power.getThermalHeadroom(10).let { if (!it.isNaN() && it >= 0f) { headroom = it; trend = (trend + it).takeLast(6) } }
        }
        return headroom
    }

    /** The last six headroom readings, oldest first: about 30 s, for the heat trend of the role score. */
    @Volatile private var trend: List<Float> = emptyList()

    /** From the last battery broadcast; null when the phone gives none. */
    fun batteryTempC(): Float? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }?.let { it / 10f }

    /** Heat and battery now, for the phone-load summary of a job. */
    fun reading() = Reading(
        thermal = power.currentThermalStatus, tempC = batteryTempC(),
        pct = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }, charging = battery.isCharging,
    )

    /** Memory this app holds now (VmRSS), in kB. Read every second, so not PSS, which walks every page of a model of several GB. */
    fun rssKb(): Long? = runCatching { File("/proc/self/status").useLines { l -> l.first { it.startsWith("VmRSS:") } }.filter(Char::isDigit).toLong() }.getOrNull()

    /** [tps], [storedTps] and [firstTokenMs] describe this phone's own model, null when it has none or has not measured it. */
    fun status(node: NodeId, brain: String?, brainIsLocal: Boolean, foreground: Boolean, tps: Float? = null, storedTps: Float? = null, firstTokenMs: Int? = null): NodeStatus {
        val mem = ActivityManager.MemoryInfo().also(activity::getMemoryInfo)
        val screen = context.resources.displayMetrics
        return NodeStatus(
            node = node, name = name, model = "${Build.MANUFACTURER} ${Build.MODEL}",
            ramMb = (mem.totalMem shr 20).toInt(), freeMb = (mem.availMem shr 20).toInt(),
            batteryPct = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 } ?: -1, // Integer.MIN_VALUE: no reading
            charging = battery.isCharging, thermal = power.currentThermalStatus, headroom = headroom(),
            brain = brain, brainIsLocal = brainIsLocal,
            widthPx = screen.widthPixels, heightPx = screen.heightPixels, density = screen.density, foreground = foreground,
            tps = tps, storedTps = storedTps, firstTokenMs = firstTokenMs, headroomTrend = trend,
        )
    }
}
