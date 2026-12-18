package dev.toli.crew

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.StringRes

/** One end of a process of this app, as ApplicationExitInfo reports it. */
data class Exit(val process: String, val at: Long, val reason: Int, val description: String?)

/**
 * What to tell the person about the last end of the app's [main] process ([exits] newest first), or null when there is nothing to tell.
 * Only an end during a job is told ([working]): Android ends an idle app in the background all the time. An end at or before [seen]
 * was told at an earlier start. The speed test runs in its own process, where a crash is expected, so other processes do not count.
 */
@StringRes
fun exitWords(exits: List<Exit>, main: String, seen: Long, working: Boolean): Int? {
    val last = exits.firstOrNull { it.process == main } ?: return null
    if (!working || last.at <= seen) return null
    return when {
        // Android 17's memory limit names itself in the description; its own reason code is not in SDK 36. UNCHECKED on a phone.
        last.description?.contains("MemoryLimiter") == true -> R.string.exit_limit
        last.reason == ApplicationExitInfo.REASON_LOW_MEMORY -> R.string.exit_memory
        last.reason == ApplicationExitInfo.REASON_CRASH || last.reason == ApplicationExitInfo.REASON_CRASH_NATIVE -> R.string.exit_crash
        else -> null
    }
}

/** [exitWords] for this phone, once per end: the end it read is remembered, told or not. */
fun lastExitWords(context: Context, working: Boolean): Int? {
    if (Build.VERSION.SDK_INT < 30) return null
    val exits = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 10)
        .map { Exit(it.processName, it.timestamp, it.reason, it.description) }
    val prefs = context.getSharedPreferences("toli_brain", Context.MODE_PRIVATE)
    val words = exitWords(exits, context.packageName, prefs.getLong("exit_seen", 0), working)
    exits.firstOrNull { it.process == context.packageName }?.let { prefs.edit().putLong("exit_seen", it.at).apply() }
    return words
}
