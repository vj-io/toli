package dev.toli.crew

import android.app.Activity
import android.app.Application
import android.os.Bundle
import dev.toli.crew.link.LinkService

/** Owns the [Controller], because jobs and crew links outlive the screen. */
class Toli : Application() {
    @Volatile private var screens = 0
    val controller: Controller by lazy(LazyThreadSafetyMode.NONE) { Controller(this) { screens > 0 } }

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { screens++ }
            override fun onActivityStopped(a: Activity) { screens-- }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        LinkService.onLeave = { controller.leaveCrew() }
        LinkService.onRestart = { controller.resumeCrew() }
    }
}
