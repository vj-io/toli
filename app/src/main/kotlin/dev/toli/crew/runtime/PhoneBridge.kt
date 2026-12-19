package dev.toli.crew.runtime

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.app.NotificationManagerCompat
import dev.toli.core.ToliJson
import dev.toli.crew.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * What the [Bridge] does on this phone, and the [Grant] it keeps for each app under the app's [RunActivity.key].
 *
 * Reminders use setAndAllowWhileIdle. It needs no permission on any Android version, while every exact kind needs SCHEDULE_EXACT_ALARM,
 * which Android 14 no longer gives by itself. It also rings while the phone dozes. Android may hold it back by three quarters of the time
 * until it is due, never more than an hour: a reminder set one minute ahead comes within 45 seconds of its time.
 * A restart of the phone drops every alarm, so [rearm] sets the pending ones again. A force stop drops them too, and Android tells an app nothing of it.
 */
internal object PhoneBridge {
    const val TITLE = "title"
    const val TEXT = "text"
    private const val CHANNEL = "reminders"
    private var answers: MutableStateFlow<Map<String, Boolean>>? = null

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("bridge", Context.MODE_PRIVATE)

    fun grant(c: Context, key: String): Grant =
        prefs(c).getString(key, null)?.let { runCatching { ToliJson.decodeFromString(Grant.serializer(), it) }.getOrNull() } ?: Grant()

    fun keep(c: Context, key: String, grant: Grant) {
        prefs(c).edit().putString(key, ToliJson.encodeToString(Grant.serializer(), grant)).apply()
        answers?.value = read(c)
    }

    /** The owner's answer for each app that asked, by key, now and after every change. The app's card offers to change it. */
    @Synchronized fun answers(c: Context): StateFlow<Map<String, Boolean>> = answers ?: MutableStateFlow(read(c)).also { answers = it }

    private fun read(c: Context) = prefs(c).all.keys.mapNotNull { k -> grant(c, k).allowed?.let { k to it } }.toMap()

    /** The owner's choice on the app's card. Turned off, the app's reminders are cancelled and its calls do nothing, without a question. */
    fun allow(c: Context, key: String, allow: Boolean) {
        val grant = grant(c, key)
        if (!allow) grant.reminders.keys.forEach { cancel(c, key, it) }
        keep(c, key, grant.copy(allowed = allow, reminders = if (allow) grant.reminders else emptyMap()))
    }

    /**
     * Does what the bridge let through. False for a reminder that could not show: Toli may not post notifications, or the owner blocked their kind.
     * [c] is the app's screen, which a share sheet opens over.
     */
    fun act(c: Context, key: String, ask: Ask): Boolean {
        when (ask) {
            is Ask.Vibrate -> c.getSystemService(Vibrator::class.java).vibrate(VibrationEffect.createOneShot(ask.ms, VibrationEffect.DEFAULT_AMPLITUDE))
            is Ask.Remind -> if (channel(c).importance == NotificationManager.IMPORTANCE_NONE || !NotificationManagerCompat.from(c).areNotificationsEnabled()) return false
                else set(c, key, ask.id, Due(ask.at, ask.title, ask.text))
            is Ask.Cancel -> cancel(c, key, ask.id)
            // The system's own sheet: the owner picks the app and sends from there. Started from the app's screen, so it opens over it.
            is Ask.Share -> c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, ask.text), c.getString(R.string.bridge_share)))
        }
        return true
    }

    /** After the phone restarts: sets every reminder still ahead again and forgets those that are past or belong to an app that is off. */
    fun rearm(c: Context) =
        Bridge.rearmAll(prefs(c).all.keys.associateWith { grant(c, it) }, System.currentTimeMillis(), { key, grant -> keep(c, key, grant) }) { key, id, due -> set(c, key, id, due) }

    private fun set(c: Context, key: String, id: String, due: Due) =
        c.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due.at, alarm(c, key, id, Intent().putExtra(TITLE, due.title).putExtra(TEXT, due.text)))

    /** The kind of notification reminders come as. Made with the first reminder, so that the owner finds it in Toli's settings. */
    private fun channel(c: Context): NotificationChannel = c.getSystemService(NotificationManager::class.java).run {
        createNotificationChannel(NotificationChannel(CHANNEL, c.getString(R.string.bridge_channel), NotificationManager.IMPORTANCE_HIGH))
        getNotificationChannel(CHANNEL)
    }

    private fun cancel(c: Context, key: String, id: String) = alarm(c, key, id, null).let { c.getSystemService(AlarmManager::class.java).cancel(it); it.cancel() }

    /** One app and id always give the same alarm, so a new time replaces the old one and cancel finds it. Android tells them apart by the address; extras do not count. */
    private fun alarm(c: Context, key: String, id: String, extras: Intent?) = PendingIntent.getBroadcast(
        c, 0, Intent(c, Reminder::class.java).setData(Uri.Builder().scheme("toli").authority(key).appendPath(id).build()).apply { extras?.let(::putExtras) },
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * Shows a built app's reminder when it is due, under the app's name so that it cannot pass for another app. A tap opens the app.
     * Nothing for an app that is off, however old the reminder: switching off cancels the pending ones, and this catches any that still come.
     */
    fun show(c: Context, i: Intent) {
        val key = i.data?.authority ?: return
        if (grant(c, key).allowed != true) return // turned off after it was set
        val app = RunActivity.shown(c, RunActivity.title(c, key).orEmpty())
        val notes = c.getSystemService(NotificationManager::class.java)
        channel(c)
        val open = PendingIntent.getActivity(c, 0, RunActivity.open(c, key).setData(i.data), PendingIntent.FLAG_IMMUTABLE)
        notes.notify(
            i.dataString, 0,
            Notification.Builder(c, CHANNEL).setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(i.getStringExtra(TITLE).orEmpty().ifEmpty { app }).setContentText(i.getStringExtra(TEXT)).setSubText(app)
                .setContentIntent(open).setAutoCancel(true).build(),
        )
    }
}

/** Brings a due reminder, and after a restart sets the pending ones again. Not exported: only the system and Toli reach it. */
class Reminder : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = if (intent.action == Intent.ACTION_BOOT_COMPLETED) PhoneBridge.rearm(context) else PhoneBridge.show(context, intent)
}
