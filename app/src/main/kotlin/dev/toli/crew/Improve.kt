package dev.toli.crew

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.toli.core.ToliJson
import dev.toli.core.job.ImproveQueue
import dev.toli.core.job.JobView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * What each built app's improvement queue holds, on this phone only, under the app's RunActivity key. Never sent to another phone:
 * only the request built from it travels, as a "Change something" does.
 */
internal object ImproveStore {
    private var queues: MutableStateFlow<Map<String, ImproveQueue>>? = null

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("improve", Context.MODE_PRIVATE)

    fun queue(c: Context, key: String): ImproveQueue =
        prefs(c).getString(key, null)?.let { runCatching { ToliJson.decodeFromString(ImproveQueue.serializer(), it) }.getOrNull() } ?: ImproveQueue()

    /** Read, change and write as one step: the running app and the controller both write here. Returns the queue as written. */
    @Synchronized fun update(c: Context, key: String, change: (ImproveQueue) -> ImproveQueue): ImproveQueue {
        val old = queue(c, key)
        val new = change(old)
        if (new != old) {
            prefs(c).edit().putString(key, ToliJson.encodeToString(ImproveQueue.serializer(), new)).commit()
            queues?.value = read(c)
        }
        return new
    }

    @Synchronized fun queues(c: Context): StateFlow<Map<String, ImproveQueue>> = queues ?: MutableStateFlow(read(c)).also { queues = it }

    private fun read(c: Context) = prefs(c).all.keys.associateWith { queue(c, it) }

    /** Something waits and nothing runs: the nightly job has work. */
    fun waiting(c: Context) = read(c).values.any { it.ready(System.currentTimeMillis()) }
}

/** Runs once a day while the phone charges and rests (and, for a cloud model, is on Wi-Fi), for every app with queued items. */
class ImproveWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!ImproveStore.waiting(applicationContext)) return Result.success() // no need to wake the crew
        val controller = withContext(Dispatchers.Main) { (applicationContext as Toli).controller }
        controller.improveTonight()
        return Result.success()
    }

    companion object {
        /** Again when the model changes: a cloud model needs an unmetered network, the phone's own model none. */
        fun schedule(c: Context, cloud: Boolean) {
            val rules = Constraints.Builder().setRequiresCharging(true).setRequiresDeviceIdle(true)
                .setRequiredNetworkType(if (cloud) NetworkType.UNMETERED else NetworkType.NOT_REQUIRED).build()
            WorkManager.getInstance(c).enqueueUniquePeriodicWork(
                "improve", ExistingPeriodicWorkPolicy.UPDATE, PeriodicWorkRequestBuilder<ImproveWorker>(1, TimeUnit.DAYS).setConstraints(rules).build(),
            )
        }
    }
}

/** A run that has not settled after this long is taken as lost: its request never reached the log, for example. */
internal const val IMPROVE_STALE_MS = 10 * 60_000L

/** Items wait, and no run is under way (a run older than [IMPROVE_STALE_MS] whose job is over counts as lost, see [improveRefusal]). */
internal fun ImproveQueue.ready(now: Long) = items.isNotEmpty() && run?.let { now - it.at >= IMPROVE_STALE_MS } != false

/**
 * Why the app's queue cannot be sent now, as a string resource; null when it can. Only a finished job that has a proved version, on a crew
 * that is free and has a model, is changed, so that a failed night always leaves a proved version to fall back on.
 */
internal fun improveRefusal(view: JobView?, q: ImproveQueue, now: Long, crewBusy: Boolean, model: Boolean): Int? = when {
    q.items.isEmpty() -> R.string.improve_nothing
    q.run?.let { now - it.at < IMPROVE_STALE_MS } == true -> R.string.improve_running
    view == null || !view.over || view.proven == null -> R.string.improve_not_ready
    crewBusy -> R.string.improve_busy
    !model -> R.string.improve_no_model
    else -> null
}

/** An error from a running app's page, as the queue keeps it: without the app's private address, and where it happened. Null for what is not the app's mistake. */
internal fun pageError(message: String, file: String?, line: Int, siteUrl: String): String? {
    if (message.startsWith("Permissions policy violation")) return null // sensors the owner did not allow
    val m = message.replace(siteUrl, "")
    val f = file.orEmpty().removePrefix(siteUrl).substringBefore('?').takeLast(60).ifEmpty { "index.html" }
    return m + if (line > 0) " ($f:$line)" else ""
}
