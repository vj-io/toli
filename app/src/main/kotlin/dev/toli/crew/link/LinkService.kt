package dev.toli.crew.link

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import dev.toli.crew.R

/**
 * Keeps Toli alive while a crew is together. The notification names the crew and has "Leave".
 * Set [onLeave] and [onRestart] once in Application.onCreate: after the system killed the app it may start this service
 * alone, and [onRestart] is then the place for Connector.resume().
 */
class LinkService : Service() {
    private var cpu: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == LEAVE) {
            onLeave()
            stopSelf()
            return START_NOT_STICKY
        }
        crew = intent?.getStringExtra(CREW) ?: crew
        working = intent?.getBooleanExtra(WORKING, false) ?: false
        try {
            startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: IllegalStateException) {
            // Android may refuse this after it restarted a killed app in the background. The link comes back when the app is opened.
            Log.w("ToliLink", "No foreground service now: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        hold(working)
        // Without a crew and a job there is nothing to keep alive. It ends here, after startForeground: stopService before that crashes the app.
        if (crew == "" && !working) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(startId); return START_NOT_STICKY }
        if (intent == null) onRestart()
        return START_STICKY
    }

    override fun onDestroy() = hold(false)

    private fun notification(): Notification {
        val channel = NotificationChannel(CHANNEL, getString(R.string.link_channel), NotificationManager.IMPORTANCE_LOW)
            .apply { description = getString(R.string.link_channel_about); setShowBadge(false) }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val open = packageManager.getLaunchIntentForPackage(packageName)
            ?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE) }
        val leave = PendingIntent.getService(this, 1, Intent(this, LinkService::class.java).setAction(LEAVE), PendingIntent.FLAG_IMMUTABLE)
        // Without a crew the service only keeps a job of this phone alive, so there is nothing to leave.
        val alone = crew == ""
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
            .setContentTitle(if (alone) getString(R.string.link_working) else getString(R.string.link_crew, crew ?: getString(R.string.another_phone)))
            .apply { if (!alone) setContentText(getString(if (working) R.string.link_working else R.string.link_waiting)).addAction(Notification.Action.Builder(null, getString(R.string.leave), leave).build()) }
            .setContentIntent(open)
            .setOngoing(true).setOnlyAlertOnce(true).build()
    }

    /**
     * The processor and Wi-Fi stay at full speed only while a job runs. The limit covers a job whose end was missed.
     * Android applies the Wi-Fi lock only while Toli is in front with the screen on.
     */
    private fun hold(on: Boolean) {
        if (on) {
            if (cpu == null) cpu = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "toli:job").apply { setReferenceCounted(false) }
            cpu?.acquire(JOB_LIMIT_MS)
            if (wifi == null) wifi = applicationContext.getSystemService(WifiManager::class.java)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "toli:job").apply { setReferenceCounted(false) }
            wifi?.acquire()
        } else {
            cpu?.takeIf { it.isHeld }?.release()
            wifi?.takeIf { it.isHeld }?.release()
        }
    }

    companion object {
        private const val CHANNEL = "crew"
        private const val ID = 1
        private const val LEAVE = "dev.toli.crew.LEAVE"
        private const val CREW = "crew"
        private const val WORKING = "working"
        private const val JOB_LIMIT_MS = 30 * 60_000L
        private var crew: String? = null
        private var working = false

        var onLeave: () -> Unit = {}
        var onRestart: () -> Unit = {}

        /** Call when a crew forms, when its members change and when a job starts or ends. The app must be in front the first time. */
        fun show(context: Context, crewNames: String, working: Boolean) {
            ContextCompat.startForegroundService(context, Intent(context, LinkService::class.java).putExtra(CREW, crewNames).putExtra(WORKING, working))
        }

        fun stop(context: Context) { context.stopService(Intent(context, LinkService::class.java)) }
    }
}

/** A settings page that keeps the phone maker's battery saver from freezing Toli. [key] stays the same in every language. */
data class Hint(val key: String, val title: String, val why: String, val intent: Intent)

/**
 * Only pages that exist on this phone and that Toli may open. Empty when nothing is left to do. Every hint falls back to Android's
 * own list of apps without battery limits, so a phone whose maker moved a page still gets somewhere useful.
 */
fun oemHints(context: Context, maker: String? = makerOf(Build.MANUFACTURER, Build.BRAND)): List<Hint> {
    val hints = mutableListOf<Hint>()
    val battery = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    fun add(title: Int, why: Int, vararg intents: Intent) {
        val i = (intents.toList() + battery).firstOrNull { context.canOpen(it) } ?: return
        hints += Hint(context.resources.getResourceEntryName(title), context.getString(title), context.getString(why), i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    if (!context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)) add(R.string.hint_battery, R.string.hint_battery_why)
    val page = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    // OxygenOS keeps its own list for itself, so there the app's page is the way: Battery usage, then Allow auto launch.
    if (maker == "oplus") add(R.string.hint_start, R.string.hint_start_why, *OPLUS.map(::page).toTypedArray(), page)
    if (maker == "samsung") add(R.string.hint_sleep, R.string.hint_sleep_why, *SAMSUNG.map(::page).toTypedArray())
    // vivo and iQOO publish no page another app may open, and https://dontkillmyapp.com/vivo (read 18 Dec 2026) names none,
    // so this opens Android's battery screen and the hint names the switches it lists: high background power use, autostart.
    if (maker == "vivo") add(R.string.hint_vivo, R.string.hint_vivo_why, Intent(Intent.ACTION_POWER_USAGE_SUMMARY), page)
    return hints
}

/** The phone maker whose battery saver Toli knows, from Build.MANUFACTURER and Build.BRAND: iQOO phones are made by vivo. */
internal fun makerOf(vararg names: String): String? = names.firstNotNullOfOrNull { MAKERS[it.lowercase()] }

private val MAKERS = mapOf("vivo" to "vivo", "iqoo" to "vivo", "oneplus" to "oplus", "oppo" to "oplus", "realme" to "oplus", "samsung" to "samsung")

private fun page(name: Pair<String, String>) = Intent().setComponent(ComponentName(name.first, name.second))

private fun Context.canOpen(i: Intent): Boolean {
    val a = i.resolveActivity(packageManager)?.let { runCatching { packageManager.getActivityInfo(it, 0) }.getOrNull() } ?: return false
    return a.exported && a.enabled && (a.permission == null || checkSelfPermission(a.permission) == PackageManager.PERMISSION_GRANTED)
}

private val OPLUS = listOf(
    "com.oplus.battery" to "com.oplus.startupapp.view.StartupAppListActivity",
    "com.oplus.safecenter" to "com.oplus.safecenter.startupapp.view.StartupAppListActivity",
    "com.oneplus.security" to "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity",
)
private val SAMSUNG = listOf(
    "com.samsung.android.lool" to "com.samsung.android.sm.battery.ui.BatteryActivity",
    "com.samsung.android.lool" to "com.samsung.android.sm.ui.battery.BatteryActivity",
)

/**
 * Returns a function to call when the user taps "Add a phone" or "Join". It asks for what is missing, then reports whether the
 * link may start. The notification question comes at the same moment, because the crew is what the notification is about;
 * refusing it does not stop the link.
 */
@Composable
fun rememberLinkPermission(onAnswer: (Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val answer by rememberUpdatedState(onAnswer)
    val need = remember { if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION }
    fun has(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answer(has(need)) }
    val prefs = remember { context.getSharedPreferences("link", Context.MODE_PRIVATE) }
    return {
        // The notification question is asked once: a phone that said no is not asked again each time Add a phone is tapped.
        val asked = prefs.getBoolean(ASKED_NOTIFICATIONS, false)
        val missing = buildList {
            add(need)
            if (Build.VERSION.SDK_INT < 33) add(Manifest.permission.ACCESS_COARSE_LOCATION) // Android 12 wants both in one question
            else if (!asked) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filterNot(::has)
        if (Manifest.permission.POST_NOTIFICATIONS in missing) prefs.edit().putBoolean(ASKED_NOTIFICATIONS, true).apply()
        if (missing.isEmpty()) answer(true) else ask.launch(missing.toTypedArray())
    }
}

private const val ASKED_NOTIFICATIONS = "asked_notifications"

/** Whether to ask now if Toli may show notifications: Android 13 or newer, not allowed yet, and never asked before (a no stays a no). */
internal fun askNotifications(sdk: Int, granted: Boolean, asked: Boolean) = sdk >= 33 && !granted && !asked

/**
 * Returns a function to call when this phone asks for a job. The first time, it asks whether Toli may show notifications, then calls
 * [then] whatever the answer. Only Add a phone and Join asked before, so a phone alone kept its job's notice hidden.
 */
@Composable
fun rememberNotificationAsk(then: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val go by rememberUpdatedState(then)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { go() }
    val prefs = remember { context.getSharedPreferences("link", Context.MODE_PRIVATE) }
    return {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (askNotifications(Build.VERSION.SDK_INT, granted, prefs.getBoolean(ASKED_NOTIFICATIONS, false))) {
            prefs.edit().putBoolean(ASKED_NOTIFICATIONS, true).apply()
            ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else go()
    }
}

/** Keeps the screen on while [on]. Phone makers freeze apps soon after the screen goes off, so the screen that shows a job should say so. */
@Composable
fun KeepScreenOn(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(on) { view.keepScreenOn = on; onDispose { view.keepScreenOn = false } }
}
