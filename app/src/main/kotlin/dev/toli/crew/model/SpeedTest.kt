package dev.toli.crew.model

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Process
import dev.toli.core.model.LocalModels
import dev.toli.core.model.ModelSpec
import dev.toli.crew.BuildConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs [LocalModel.selfTestGpu] in the `:speedtest` process. A GPU driver that crashes natively takes that process down and nothing
 * else: the verdict file already says "untrusted" by then, so the app goes on with the CPU. The process ends itself when done.
 */
class SpeedTestService : Service() {
    override fun onBind(intent: Intent): IBinder {
        val spec = listOf(LocalModels.E2B, LocalModels.E4B).first { it.id == intent.getStringExtra("spec") }
        val die = BuildConfig.DEBUG && intent.getBooleanExtra("die", false)
        val speedOnly = intent.getBooleanExtra("speed", false)
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            try { LocalModel(this@SpeedTestService, spec).let { if (speedOnly) it.recordSpeed() else it.selfTestGpu(die) } } finally { Process.killProcess(Process.myPid()) }
        }
        return Binder()
    }
}

class SpeedTestRunner(private val context: Context) {
    /** Unloads [model], keeps every generation waiting, and returns when the other process is gone. False if it could not start. */
    suspend fun run(model: LocalModel, dieForTest: Boolean = false, measureSpeedOf: ModelSpec? = null): Boolean = model.exclusive {
        val gone = CompletableDeferred<Unit>()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(n: ComponentName, b: IBinder) {}
            override fun onServiceDisconnected(n: ComponentName) { gone.complete(Unit) }
            override fun onBindingDied(n: ComponentName) { gone.complete(Unit) }
            override fun onNullBinding(n: ComponentName) { gone.complete(Unit) }
        }
        val intent = Intent(context, SpeedTestService::class.java).putExtra("spec", measureSpeedOf?.id ?: model.specId).putExtra("die", dieForTest).putExtra("speed", measureSpeedOf != null)
        if (!context.bindService(intent, conn, Context.BIND_AUTO_CREATE)) return@exclusive false
        try { withTimeoutOrNull(15 * 60_000L) { gone.await() } } finally { context.unbindService(conn) }
        if (measureSpeedOf == null) model.settleVerdict()
        true
    }
}
