package dev.toli.crew.runtime

import android.app.Activity
import android.os.Bundle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.toli.core.job.AppBundle

private val assets get() = InstrumentationRegistry.getInstrumentation().context.assets
private fun read(path: String) = assets.open(path).bufferedReader().use { it.readText() }

/** An app from androidTest/assets: a folder, or one .html file. */
internal fun fixture(name: String) =
    if (name.endsWith(".html")) AppBundle(mapOf("index.html" to read(name)))
    else AppBundle(assets.list(name)!!.associateWith { read("$name/$it") })

internal fun page(body: String, vararg more: Pair<String, String>) = AppBundle(
    mapOf("index.html" to "<!DOCTYPE html><html><head><meta charset=utf-8><meta name=viewport content=\"width=device-width\"></head><body>$body</body></html>") + more
)

/** Prints a measured value into the output of `am instrument`. Some phones hide the log of an app. */
internal fun note(text: String) = InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "\nNOTE $text") })

private var waking = false

/** Opens a full-screen activity. Test phones lie locked on a desk, so it may show over the lock screen; nothing is unlocked. */
internal fun launchRun(appId: String, title: String, app: AppBundle): ActivityScenario<RunActivity> {
    val i = InstrumentationRegistry.getInstrumentation()
    if (!waking) i.runOnMainSync {
        waking = true
        ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback { a: Activity, s: Stage ->
            if (s == Stage.PRE_ON_CREATE) { a.setShowWhenLocked(true); a.setTurnScreenOn(true) }
        }
    }
    return ActivityScenario.launch(RunActivity.intent(i.targetContext, appId, title, app))
}
