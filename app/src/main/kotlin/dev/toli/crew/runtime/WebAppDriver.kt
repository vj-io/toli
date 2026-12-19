package dev.toli.crew.runtime

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.FrameMetrics
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import androidx.core.graphics.createBitmap
import androidx.webkit.ProfileStore
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewRenderProcess
import androidx.webkit.WebViewRenderProcessClient
import dev.toli.core.ToliJson
import dev.toli.core.job.AppBundle
import dev.toli.core.job.Check
import dev.toli.core.job.CheckResult
import dev.toli.core.job.Metrics
import dev.toli.core.job.Step
import dev.toli.core.prove.A11y
import dev.toli.core.prove.AppDriver
import dev.toli.core.prove.LoadReport
import dev.toli.core.prove.NoScreen
import dev.toli.core.prove.Outcome
import dev.toli.core.prove.readA11y
import dev.toli.core.sha256
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt

/** The app did not open. [message] is written for the user. */
class AppLoadException(message: String) : Exception(message)

/**
 * Opens a generated app in a sandbox and uses it as a person would, with real touches.
 *
 * Create it on the main thread with an activity, or with any context before the activity resumes. Show [view] in a screen, or leave it:
 * then the driver lays it out behind the content of the activity in front.
 */
class WebAppDriver(context: Context) : AppDriver {
    private val app = context.applicationContext
    private val box = Box(app)
    private val turn = Mutex()
    private val main = Handler(Looper.getMainLooper())

    private var activity: Activity? = generateSequence(context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull()
    private var page: Page? = null
    private var bundle: AppBundle? = null
    private var loadMs = 0L
    private var parked = false
    private var frames = 0
    private var slow = 0
    private var free = 0L to 0L // the phone's free memory when the app started, and the lowest since then

    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(a: Activity) { activity = a }
        override fun onActivityDestroyed(a: Activity) {
            if (a === activity) activity = null
            if (parked && box.context(a)) unpark()
        }
        override fun onActivityCreated(a: Activity, b: Bundle?) {}
        override fun onActivityStarted(a: Activity) {}
        override fun onActivityPaused(a: Activity) {}
        override fun onActivityStopped(a: Activity) {}
        override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
    }

    init { (app as Application).registerActivityLifecycleCallbacks(lifecycle) }

    /** The app on screen. A host adds this view to its layout; it stays the same for the life of the driver. */
    val view: View get() { if (parked || !box.isAttachedToWindow) unpark(); return box }

    /** Optional. Starts the browser early, so that the first [load] is as fast as the next ones. */
    suspend fun warm() { onMain { page() } }

    /** Removes the app and everything it stored. The driver can be used again afterwards. */
    suspend fun close() = onMain { page?.let(::discard); if (parked) unpark(); if (bundle != null) forget(); bundle = null }

    override suspend fun load(bundle: AppBundle): LoadReport = onMain {
        this.bundle = bundle
        frames = 0; slow = 0
        val stopWatching = watchMemory()
        try {
            var n = 1
            while (true) try { loadMs = open(bundle); break } catch (e: Broken) { if (!e.bySystem || n++ >= tries()) throw e; again(e) }
            LoadReport(loadMs, page().errors())
        } catch (e: Broken) {
            val said = said(e)
            recover(e)
            throw AppLoadException(said)
        } finally { stopWatching() }
    }

    /** Android may stop the page because the whole phone is short of memory. That says nothing about the app, so the app is tried again when there is room. */
    private suspend fun again(e: Broken) {
        Log.w("Toli", "Trying the app again. " + said(e))
        recover(e)
        delay(PAUSE)
        withTimeoutOrNull(ROOM_LIMIT) { while (memory().lowMemory) delay(100) }
    }

    /** Toli may not read the memory of the app's own process. How far the phone's free memory falls while the app runs is what it can measure. */
    private fun watchMemory(): () -> Unit {
        val first = freeMemory()
        free = first to first
        val look = object : Runnable { override fun run() { free = first to minOf(free.second, freeMemory()); main.postDelayed(this, WATCH) } }
        main.postDelayed(look, WATCH)
        return { main.removeCallbacks(look) }
    }

    /** An app that uses up the memory itself gets one try less, because every try makes Android close more of the owner's other apps. */
    private fun tries() = if (free.second < free.first / 2) TRIES - 1 else TRIES

    /** In bytes. A test replaces it, because really using up the memory would close the owner's apps. */
    internal var freeMemory: () -> Long = { memory().availMem }

    private fun memory() = ActivityManager.MemoryInfo().also(app.getSystemService(ActivityManager::class.java)::getMemoryInfo)

    /** For a page that was stopped from outside: what the phone recorded and measured. What is not known is called so. */
    private suspend fun said(e: Broken): String {
        if (!e.bySystem) return e.said
        val (why, page) = if (Build.VERSION.SDK_INT >= 30) record(e.at) else NO_RECORD
        val toli = withContext(Dispatchers.Default) { Debug.getPss() } / 1024
        return "$why. The whole browser process ended, not only the page. While the app ran, the free memory of the phone went from ${free.first shr 20} MB to ${free.second shr 20} MB at the lowest, of ${memory().totalMem shr 20} MB. Toli used $toli MB, the app $page"
    }

    /** The phone's own record of the end of the browser process: the reason, and the memory it last used. The record comes a moment after the end. */
    @RequiresApi(30)
    private suspend fun record(at: Long): Pair<String, String> {
        val exit = withTimeoutOrNull(RECORD_LIMIT) {
            var found: ApplicationExitInfo? = null
            while (found == null) {
                found = app.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(app.packageName, 0, 8)
                    .firstOrNull { "sandboxed" in it.processName && it.timestamp > at - RECORD_LIMIT }
                if (found == null) delay(POLL)
            }
            found
        } ?: return NO_RECORD
        val why = when {
            exit.reason == ApplicationExitInfo.REASON_LOW_MEMORY -> "Android stopped the app because the phone was short of memory"
            exit.reason == ApplicationExitInfo.REASON_SIGNALED -> "The app was stopped with signal ${exit.status}"
            "isolated not needed" in exit.description.orEmpty() -> "The browser stopped the app, not Android, and gave no reason" // the record after terminate(), read on Android 15
            else -> "Android stopped the app, reason ${exit.reason} (${exit.description})"
        }
        val used = maxOf(exit.rss, exit.pss)
        return why to if (used > 0) "${used / 1024} MB" else NOT_MEASURED
    }

    /** What the app under test had the phone do in the last load or check, through window.toli. Only written down: nothing happens on the phone. */
    internal val asked: List<Ask> get() = page?.asked?.toList().orEmpty()

    override suspend fun run(check: Check): Outcome = onMain { (1..TRIES).firstNotNullOf { attempt(check, it) } }

    /** Null when the page was stopped from outside and there is a try left. */
    private suspend fun attempt(check: Check, n: Int): Outcome? {
        val bundle = checkNotNull(this.bundle) { "Load an app first." }
        val start = SystemClock.elapsedRealtime()
        var step = -1
        var failure: Failure? = null
        var errors = emptyList<String>()
        var words: String? = null
        box.busy = true
        val stopCounting = countFrames()
        val stopWatching = watchMemory()
        try {
            open(bundle)
            page().popup?.let { throw Failed(OPENS, it) }
            for ((i, s) in check.steps.withIndex()) {
                step = i
                shown()
                perform(s)
                page().popup?.let { throw Failed(s.goal(), it) }
            }
        } catch (e: Failed) {
            failure = Failure(e.expected, e.got)
            words = page?.words()
        } catch (e: Broken) {
            if (e.bySystem && n < tries()) { again(e); return null }
            failure = Failure(if (step < 0) OPENS else check.steps[step].goal(), said(e) + if (e.bySystem) ". This happened $n times in a row" else "")
            errors = page?.errors().orEmpty()
            recover(e)
        } finally {
            stopCounting()
            stopWatching()
            box.busy = false
        }
        val shot = if (failure == null || page != null) runCatching { picture() }.getOrNull() else null
        return Outcome(
            CheckResult(check.id, failure == null, step.takeIf { failure != null && it >= 0 }, failure?.expected, failure?.got, SystemClock.elapsedRealtime() - start, shot?.let(::sha256), words),
            shot, page?.errors() ?: errors,
        )
    }

    override suspend fun screenshot(): ByteArray = onMain { checkNotNull(page) { "Load an app first." }; shown(); picture() }

    override suspend fun metrics(): Metrics = onMain {
        val battery = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        Metrics(
            loadMs = loadMs,
            jsHeapKb = null, // a WebView reports only a rounded number that stays the same for minutes
            // Whole Toli process, model included. Android has no public way to read the WebView renderer's own memory, so the screen labels this "Toli memory".
            appPssKb = withContext(Dispatchers.Default) { Debug.getPss() }.takeIf { it > 0 },
            slowFrames = slow.takeIf { frames > 0 },
            frames = frames.takeIf { it > 0 },
            thermalStatus = app.getSystemService(PowerManager::class.java).currentThermalStatus,
            batteryTempC = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE }?.let { it / 10f },
            widthPx = box.width, heightPx = box.height, density = app.resources.displayMetrics.density,
        )
    }

    /** The accessibility rules on a fresh load, so the first screen is measured. A page that does not answer gives null, never a failed check. */
    override suspend fun a11y(): A11y? = onMain {
        val bundle = this.bundle ?: return@onMain null
        try {
            open(bundle)
            readA11y(page().js(Sandbox.script(app, "a11y.js")).toString(), app.resources.displayMetrics.density)
        } catch (e: Broken) { recover(e); null } catch (_: NoScreen) { null }
    }

    // ---- opening ----

    private suspend fun open(bundle: AppBundle): Long {
        shown()
        val page = page()
        while (page.web.width == 0) delay(FRAME) // a new web view: the app must not measure a screen of size zero
        forget()
        val site = Site(UUID.randomUUID().toString().replace("-", "") + ".toli.invalid", bundle)
        page.clear()
        page.serve(site)
        return settle(page) { page.web.loadUrl(site.url) }
    }

    /** Removes all that tested apps have stored. Apps the user runs live in another profile and are not touched. */
    private suspend fun forget() {
        val storage = ProfileStore.getInstance().getOrCreateProfile(PROFILE).webStorage
        withTimeoutOrNull(HANG_LIMIT) { suspendCancellableCoroutine<Unit> { c -> WebStorageCompat.deleteBrowsingData(storage) { if (c.isActive) c.resume(Unit) } } }
            ?: error("The storage of the last app could not be removed.")
    }

    private suspend fun settle(page: Page, go: () -> Unit): Long {
        val finished = CompletableDeferred<Unit>()
        page.finished = finished
        go()
        val end = SystemClock.elapsedRealtime() + LOAD_LIMIT
        select {
            finished.onAwait {}
            page.dead.onAwait { throw it }
            onTimeout(LOAD_LIMIT) { throw Broken(NEVER_OPENED) }
        }
        page.web.pretendFocus()
        while (true) {
            val o = page.toli("opened()") as? JsonObject
            val ms = o?.double("ms") ?: 0.0
            if (o?.text("host") == page.site?.host && ms > 0) return ms.roundToInt().toLong()
            if (SystemClock.elapsedRealtime() > end) throw Broken(NEVER_OPENED)
            delay(8)
        }
    }

    // ---- steps ----

    private suspend fun perform(step: Step) {
        val page = page()
        when (step) {
            is Step.Tap -> tap(page, step, "point(${step.target.js()})")
            is Step.Type -> type(page, step)
            is Step.Select -> tap(page, step, "choose(${step.target.js()},${step.value.js()})")
            is Step.Wait -> { delay(step.ms.coerceIn(0, MAX_WAIT).toLong()); page.js("1") }
            Step.Reload -> settle(page) { page.web.reload() }
            is Step.ExpectText -> read(page, step, if ('#' in step.target) "read" else "readAll") { if (shows(it, step.contains)) null else showing(it) }
            is Step.ExpectNumber -> read(page, step) {
                val n = firstNumber(it)
                if (n == null) showing(it) + ", which has no number in it" else if (abs(n - step.value) <= step.tolerance + 1e-9) null else showing(it, n)
            }
            is Step.ExpectVisible -> read(page, step) { null }
            is Step.ExpectHidden -> expect(page, step) {
                val o = page.toli("read(${step.target.js()})") as? JsonObject
                if (o == null || o.text("s") == "loading") NO_ANSWER else if (o.text("s") == "ok") "It is still visible" else null
            }
            is Step.ExpectCount -> expect(page, step) {
                val n = (page.toli("count(${step.target.js()})") as? JsonPrimitive)?.intOrNull
                if (n == null) NO_ANSWER else if (n == step.count) null else "It shows $n"
            }
        }
    }

    private fun showing(text: String, n: Double? = null) = when {
        text.isBlank() -> "It is empty"
        n != null && text != n.plain() -> "It shows ${n.plain()} (${text.quoted()})"
        else -> "It shows ${if (n != null) n.plain() else text.quoted()}"
    }

    private suspend fun read(page: Page, step: Step, how: String = "read", wrong: (String) -> String?) = expect(page, step) {
        val o = page.toli("$how(${step.target().js()})") as? JsonObject
        if (o?.text("s") == "ok") wrong(o.text("text").orEmpty()) else trouble(o)
    }

    /** Asks again and again until [wrong] has nothing to say or the time is up, so that a running animation is not a failure. */
    private suspend fun expect(page: Page, step: Step, wrong: suspend () -> String?) {
        val start = SystemClock.elapsedRealtime()
        var left = false
        while (true) {
            page.popup?.let { throw Failed(step.goal(), it) }
            val got = wrong() ?: return
            val spent = SystemClock.elapsedRealtime() - start
            if (spent > STEP_LIMIT) {
                val why = (page.toli("refused()") as? JsonPrimitive)?.contentOrNull.orEmpty()
                throw Failed(step.goal(), if (why.isEmpty()) got else "$got. $why")
            }
            // Some apps work out the result only when a field is left. A person would tap somewhere else by now.
            if (!left && spent > STEP_LIMIT / 3) { left = true; page.toli("leave()") }
            delay(POLL)
        }
    }

    /** Waits until the probe's answer to [ask] gives a place that can be touched and that has stopped moving, then touches it. */
    private suspend fun tap(page: Page, step: Step, ask: String): JsonObject {
        val start = SystemClock.elapsedRealtime()
        var last: JsonObject? = null
        while (true) {
            page.popup?.let { throw Failed(step.goal(), it) }
            val o = page.toli(ask) as? JsonObject
            val s = o?.text("s")
            if (s == "done") return o
            if (s == "ok") {
                if (o["picker"] == JsonPrimitive(true)) return o
                if (last != null && last["x"] == o["x"] && last["y"] == o["y"]) { touch(page, step, o.double("x")!!, o.double("y")!!); return o }
            } else if (SystemClock.elapsedRealtime() - start > STEP_LIMIT) throw Failed(step.goal(), trouble(o))
            if (SystemClock.elapsedRealtime() - start > 2 * STEP_LIMIT) throw Failed(step.goal(), "It never stops moving")
            last = o.takeIf { s == "ok" }
            delay(if (last != null) FRAME else POLL)
        }
    }

    private suspend fun touch(page: Page, step: Step, fx: Double, fy: Double) {
        val web = page.web
        val x = (fx * web.width).toFloat(); val y = (fy * web.height).toFloat()
        val before = page.toli("state()") as? JsonObject
        box.ring(web.left + x, web.top + y)
        val down = SystemClock.uptimeMillis()
        web.finger(MotionEvent.ACTION_DOWN, down, x, y)
        delay(PRESS)
        web.finger(MotionEvent.ACTION_UP, down, x, y)
        // The next step must see what this touch did, so wait until the page has handled it. A page that is stuck fails here.
        val start = SystemClock.elapsedRealtime()
        while (true) {
            val now = page.toli("state()") as? JsonObject
            val fresh = now?.double("boot") != before?.double("boot")
            if (fresh || now?.double("clicks") != before?.double("clicks")) return
            val touched = now?.double("touches") != before?.double("touches")
            val spent = SystemClock.elapsedRealtime() - start
            if (page.popup != null || touched && spent > NO_CLICK) return // the app handles touches itself
            if (spent > STEP_LIMIT) throw Failed(step.goal(), "The tap had no effect")
            delay(FRAME)
        }
    }

    private suspend fun type(page: Page, step: Step.Type) {
        val target = step.target.js()
        val f = tap(page, step, "field($target)")
        if (f["picker"] == JsonPrimitive(true)) {
            val v = (page.toli("pick($target,${iso(f.text("type"), step.text).js()})") as? JsonObject)?.text("value")
            if (v.isNullOrEmpty() && step.text.isNotEmpty()) throw Failed(step.goal(), "It does not accept this text")
            return
        }
        val enter = step.text.endsWith("\n") && f["lines"] != JsonPrimitive(true)
        val text = if (enter) step.text.trimEnd('\n') else step.text
        page.toli("type($target,${text.js()})")
        val t = withTimeoutOrNull(STEP_LIMIT) {
            var r: JsonObject? = null
            while (r == null) { r = page.toli("typed()") as? JsonObject; if (r == null) delay(FRAME) }
            r
        } ?: throw Failed(step.goal(), "It does not take any text")
        if (t["lost"] == JsonPrimitive(true)) throw Failed(step.goal(), "The field closed after ${t.text("done").orEmpty().quoted()}, so the rest of the text was lost")
        if (text.isNotBlank() && t.text("value").isNullOrEmpty()) {
            // Either the app took the text away at once, or the field refuses it.
            if (t["number"] == JsonPrimitive(true)) throw Failed(step.goal(), "It does not accept this text")
        }
        if (enter) for (a in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) page.web.dispatchKeyEvent(KeyEvent(a, KeyEvent.KEYCODE_ENTER))
    }

    private fun trouble(o: JsonObject?) = when (o?.text("s")) {
        "hidden" -> "It is on the page but hidden"
        "empty" -> showing("")
        "disabled" -> "It is switched off"
        "small" -> "It is too small to tap (${o.text("w")} by ${o.text("h")})"
        "covered" -> "It is covered by ${o.text("by")}"
        "through" -> "It does not react to touch"
        "readonly" -> "It can only be read"
        "nofield" -> "It is not a text field"
        "nochoice" -> o.text("has").orEmpty().let { if (it.isEmpty()) "It has no choices" else "It offers only: $it" }
        else -> "It is not on the page"
    }

    // ---- screen ----

    /** Makes sure the app is on a lit screen. Without one, nothing is drawn and no measurement would be true. */
    private suspend fun shown() {
        if (!box.isAttachedToWindow) {
            unpark() // a screen that has closed may still hold the view
            val root = (activity ?: throw NoScreen()).findViewById<ViewGroup>(android.R.id.content)
            box.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            root.addView(box, 0, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            parked = true
            box.parked = true
        }
        withTimeoutOrNull(SHOW_LIMIT) {
            while (!(box.isAttachedToWindow && box.isShown && box.windowVisibility == View.VISIBLE && box.width > 0 && box.height > 0)) delay(FRAME)
        } ?: throw NoScreen()
    }

    private fun unpark() {
        (box.parent as? ViewGroup)?.removeView(box)
        box.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        parked = false
        box.parked = false
    }

    private fun window(): Window? = activity?.window?.takeIf { it.peekDecorView() === box.rootView }

    private suspend fun picture(): ByteArray {
        val page = page()
        box.quiet()
        withTimeoutOrNull(HANG_LIMIT) {
            suspendCancellableCoroutine { c -> WebViewCompat.postVisualStateCallback(page.web, 0) { if (c.isActive) c.resume(Unit) } }
            repeat(2) { suspendCancellableCoroutine { c -> box.postOnAnimation { if (c.isActive) c.resume(Unit) } } }
        }
        val web = page.web
        val w = web.width.coerceAtMost(MAX_SHOT)
        val image = createBitmap(w, (web.height.toLong() * w / web.width).toInt().coerceAtLeast(1))
        val window = window()
        // While parked, the window shows Toli's own screen on top, so only the web view itself can be asked to draw.
        val copied = !parked && window != null && suspendCancellableCoroutine { c ->
            val at = IntArray(2).also(web::getLocationInWindow)
            try {
                PixelCopy.request(window, Rect(at[0], at[1], at[0] + web.width, at[1] + web.height), image, { if (c.isActive) c.resume(it == PixelCopy.SUCCESS) }, main)
            } catch (_: IllegalArgumentException) { c.resume(false) } // the window has no surface yet
        }
        if (!copied) Canvas(image).run { scale(w / web.width.toFloat(), w / web.width.toFloat()); translate(-web.scrollX.toFloat(), -web.scrollY.toFloat()); web.draw(this) }
        return withContext(Dispatchers.Default) {
            ByteArrayOutputStream().also {
                @Suppress("DEPRECATION")
                image.compress(if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP, 80, it)
                image.recycle()
            }.toByteArray()
        }
    }

    private fun countFrames(): () -> Unit {
        val window = window() ?: return {}
        @Suppress("DEPRECATION") val budget = (1e9 / (box.display?.refreshRate ?: 60f)).toLong()
        val l = Window.OnFrameMetricsAvailableListener { _, m, dropped ->
            val deadline = if (Build.VERSION.SDK_INT >= 31) m.getMetric(FrameMetrics.DEADLINE) else budget
            frames += 1 + dropped
            if (m.getMetric(FrameMetrics.TOTAL_DURATION) > deadline) slow++
        }
        window.addOnFrameMetricsAvailableListener(l, main)
        return { runCatching { window.removeOnFrameMetricsAvailableListener(l) } }
    }

    // ---- the page and its end ----

    private fun page(): Page = page ?: Page().also { page = it }

    private suspend fun recover(e: Broken) {
        val p = page ?: return
        if (p.dead.isActive) {
            // All web views of this profile share one process, so a stuck page must be killed, not just left.
            p.kill()
            withTimeoutOrNull(KILL_LIMIT) { p.dead.await() } ?: throw IllegalStateException("The stuck app could not be stopped: ${e.said}")
        }
        discard(p)
    }

    private fun discard(p: Page) {
        box.removeView(p.web)
        p.web.destroy()
        if (page === p) page = null
    }

    private suspend fun <T> onMain(block: suspend () -> T): T = turn.withLock { withContext(Dispatchers.Main.immediate) { block() } }

    /** One WebView and what happened in it. Replaced after a crash. */
    @SuppressLint("ViewConstructor")
    private inner class Page {
        val web = Sandbox.close(FingerWebView(app), PROFILE)
        val dead = CompletableDeferred<Broken>()
        private var stuck = false
        var finished: CompletableDeferred<Unit>? = null
        private var loads = 0
        /** A system box (alert, confirm, prompt) that the app opened. It would block a person, so it fails the check. */
        var popup: String? = null
        @Volatile var site: Site? = null
        /** The probe's name in this web view. It is random, so that an app cannot tell by a fixed name that it is being tested; a search of window's properties still finds it. */
        private val probe = "t" + UUID.randomUUID().toString().replace("-", "")
        private val errors = LinkedHashMap<String, String>()
        /** A tested app is answered as if its owner allowed reminders, vibration and sharing, within the same limits; the calls are only written down here, and no share sheet opens. */
        val asked = CopyOnWriteArrayList<Ask>()
        private var granted = Grant(allowed = true)
        private var bridge = onPaper()
        private fun onPaper() = Bridge({ granted }, { granted = it }, { it(true); true }, { if (asked.size < ASKED) asked += it; true })

        init {
            WebViewCompat.addWebMessageListener(web, "toliLog", ORIGINS) { _, m, _, _, _ ->
                val o = runCatching { ToliJson.parseToJsonElement(m.data.orEmpty()) }.getOrNull() as? JsonObject
                if (o != null) error(o.text("message").orEmpty(), o.text("file"), o.double("line")?.toInt() ?: 0)
            }
            WebViewCompat.addDocumentStartJavaScript(web, Sandbox.script(app, "sandbox.js") + Sandbox.script(app, "probe.js").replace("'__toli'", "'$probe'"), ORIGINS)
            WebViewCompat.addDocumentStartJavaScript(web, Sandbox.script(app, "bridge.js"), ORIGINS)
            web.webViewClient = object : Sandbox.Guard({ site }, ::refused) {
                override fun onPageStarted(view: WebView, url: String, icon: Bitmap?) { loads++ }
                override fun onPageFinished(view: WebView, url: String) { loads++; if (url.startsWith(site?.url ?: return)) finished?.complete(Unit) }
                // The browser's own message about a missing file does not reach the console of a web view.
                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                    if (site?.owns(request.url) == true) error("The app asks for ${request.url.path?.trimStart('/').orEmpty().quoted()}, a file it does not have.", null, 0)
                }
                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    dead.complete(
                        if (stuck) Broken(FROZE) else if (detail.didCrash()) Broken("The app crashed")
                        else Broken(STOPPED, bySystem = true)
                    )
                    if (!turn.isLocked) main.post { if (page === this@Page) discard(this@Page) } // nobody is testing, so nobody else will clean up
                    return true
                }
            }
            web.webChromeClient = object : Sandbox.Chrome(::refused, ::error) {
                override fun onJsAlert(v: WebView, u: String, m: String?, r: JsResult) = boxed("an alert", m, r)
                override fun onJsConfirm(v: WebView, u: String, m: String?, r: JsResult) = boxed("a question box", m, r)
                override fun onJsPrompt(v: WebView, u: String, m: String?, d: String?, r: JsPromptResult) = boxed("an input box", m, r)
                override fun onJsBeforeUnload(v: WebView, u: String, m: String?, r: JsResult): Boolean { r.confirm(); return true }
            }
            WebViewCompat.setWebViewRenderProcessClient(web, { it.run() }, object : WebViewRenderProcessClient() {
                override fun onRenderProcessUnresponsive(view: WebView, renderer: WebViewRenderProcess?) { stuck = true; renderer?.terminate() }
                override fun onRenderProcessResponsive(view: WebView, renderer: WebViewRenderProcess?) {}
            })
            web.setDownloadListener { _, _, _, _, _ -> refused("The app tried to save a file. Downloads are refused.") }
            box.addView(web, 0, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }

        private fun boxed(what: String, message: String?, r: JsResult): Boolean {
            r.cancel()
            val said = "The app opened $what: ${message.orEmpty().quoted()}"
            if (popup == null) popup = said
            refused(said)
            return true
        }

        fun refused(said: String) = error(said, null, 0)

        @Synchronized fun error(message: String, file: String?, line: Int) {
            if (message.startsWith("Permissions policy violation")) return // sensors are off in a test; that is not the app's mistake
            val m = message.replace(site?.url.orEmpty().ifEmpty { "\n" }, "").take(300)
            if (m in errors || errors.size >= MAX_ERRORS) return
            val f = file.orEmpty().removePrefix(site?.url.orEmpty()).substringBefore('?').takeLast(60).ifEmpty { "index.html" }
            errors[m] = if (line > 0) " ($f:$line)" else ""
        }
        @Synchronized fun errors() = errors.map { it.key + it.value }
        /** Serves [s] next. The bridge is offered to that app's address alone, so it is set up again for each app. */
        fun serve(s: Site) {
            site = s
            WebViewCompat.removeWebMessageListener(web, "toliBridge")
            WebViewCompat.addWebMessageListener(web, "toliBridge", Bridge.origins(s.host)) { _, m, origin, main, reply ->
                val (n, ask) = Bridge.heard(main, origin.scheme, origin.host, origin.port, s.host) { runCatching { m.data }.getOrNull() } ?: return@addWebMessageListener
                bridge.call(ask) { reply.postMessage("$n $it") }
                bridge.back() // no sheet opens on paper, so none stays open
            }
        }

        @Synchronized fun clear() { errors.clear(); popup = null; asked.clear(); granted = Grant(allowed = true); bridge = onPaper() }

        fun kill() { WebViewCompat.getWebViewRenderProcess(web)?.terminate() }

        /** Calls the probe, for example toli("read(\"total\")"). */
        suspend fun toli(call: String) = js("$probe.$call")

        /** Every question to the page has a limit. A page that does not answer is stuck, unless it was just replaced: then the question is lost and the answer is null. */
        suspend fun js(code: String): JsonElement {
            val answer = CompletableDeferred<String?>()
            val asked = loads
            val end = SystemClock.elapsedRealtime() + HANG_LIMIT
            web.evaluateJavascript(code) { answer.complete(it) }
            while (true) {
                val a = select<JsonElement?> {
                    answer.onAwait { it?.let(ToliJson::parseToJsonElement) ?: JsonNull }
                    dead.onAwait { throw it }
                    onTimeout(LOST) { null }
                }
                if (a != null) return a
                if (loads != asked) return JsonNull
                if (SystemClock.elapsedRealtime() >= end) throw Broken(FROZE)
            }
        }
    }

    /** The words on the page. Null when it does not answer at once: they help to repair the app, but the result must not wait for them or change because of them. */
    private suspend fun Page.words(): String? = try {
        withTimeoutOrNull(WORDS_LIMIT) { (toli("words()") as? JsonPrimitive)?.contentOrNull }?.ifBlank { null }
    } catch (_: Broken) { null }

    private class Failure(val expected: String, val got: String)
    private class Failed(val expected: String, val got: String) : Exception(got)
    private class Broken(val said: String, val bySystem: Boolean = false) : Exception(said) { val at = System.currentTimeMillis() }

    private companion object {
        const val PROFILE = "toli-prover"
        val ORIGINS = setOf("https://*.toli.invalid")
        const val STEP_LIMIT = 2_500L
        const val LOAD_LIMIT = 8_000L
        const val HANG_LIMIT = 4_000L
        const val KILL_LIMIT = 3_000L
        const val SHOW_LIMIT = 5_000L
        const val NO_CLICK = 350L
        const val POLL = 30L
        const val FRAME = 16L
        const val PRESS = 40L
        const val MAX_WAIT = 10_000
        const val MAX_SHOT = 720
        const val MAX_ERRORS = 20
        const val ASKED = 100 // calls written down per load; a loop of calls would fill the memory
        const val TRIES = 3
        const val PAUSE = 500L
        const val ROOM_LIMIT = 5_000L
        const val WATCH = 100L
        const val RECORD_LIMIT = 1_000L
        const val LOST = 250L
        const val WORDS_LIMIT = 500L
        const val NO_ANSWER = "The page is still loading"
        const val OPENS = "The app opens"
        const val STOPPED = "The app was stopped from outside"
        const val NOT_MEASURED = "an amount that Toli cannot read"
        // Seen on Android 16: after a real low-memory kill the phone does write a record, but keeps it where the app may not read it.
        val NO_RECORD = "$STOPPED, and Android does not tell Toli why" to NOT_MEASURED
        const val FROZE = "The app froze and did not answer for ${HANG_LIMIT / 1000} seconds"
        const val NEVER_OPENED = "The app did not finish opening in ${LOAD_LIMIT / 1000} seconds"
    }
}

private fun String.js() = JsonPrimitive(this).toString()
private fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.double(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull

private fun Step.target() = when (this) {
    is Step.Tap -> target; is Step.Type -> target; is Step.Select -> target
    is Step.ExpectText -> target; is Step.ExpectNumber -> target; is Step.ExpectVisible -> target
    is Step.ExpectHidden -> target; is Step.ExpectCount -> target
    is Step.Wait, Step.Reload -> ""
}

/** What should happen, in words for the user. */
private fun Step.goal(): String = when (this) {
    is Step.Tap -> "${target.quoted()} can be tapped"
    is Step.Type -> "${target.quoted()} accepts ${text.trim().quoted()}"
    is Step.Select -> "${target.quoted()} can be set to ${value.quoted()}"
    is Step.Wait -> "The app keeps running"
    Step.Reload -> "The app opens again"
    is Step.ExpectText -> "${target.quoted()} shows ${contains.quoted()}"
    is Step.ExpectNumber -> "${target.quoted()} shows ${value.plain()}"
    is Step.ExpectVisible -> "${target.quoted()} is visible"
    is Step.ExpectHidden -> "${target.quoted()} is hidden"
    is Step.ExpectCount -> "${target.quoted()} appears $count times"
}

/** A WebView that a driver can touch and type into without taking the keyboard or the focus from the rest of the screen. */
@SuppressLint("ViewConstructor")
private class FingerWebView(context: Context) : WebView(context) {
    private var pretending = false

    /** Tells the page that it has the focus. The view system is not told, so no keyboard opens over the app. */
    fun pretendFocus() {
        pretending = true
        onFocusChanged(false, FOCUS_DOWN, null)
        onFocusChanged(true, FOCUS_DOWN, null)
        onWindowFocusChanged(true)
        pretending = false
    }

    override fun hasWindowFocus() = !pretending && super.hasWindowFocus()

    fun finger(action: Int, down: Long, x: Float, y: Float) {
        val at = IntArray(2).also(::getLocationOnScreen)
        val p = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val c = MotionEvent.PointerCoords().apply { this.x = at[0] + x; this.y = at[1] + y; pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f; size = 0.1f }
        val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, arrayOf(p), arrayOf(c), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        e.offsetLocation(-at[0].toFloat(), -at[1].toFloat())
        dispatchTouchEvent(e)
        e.recycle()
    }
}

/** Holds the WebView and, above it, the ring that shows where a touch lands. */
private class Box(context: Context) : FrameLayout(context) {
    /** True while a check runs. A finger on the glass would spoil the result, so it is kept out. */
    var busy = false
        set(v) { field = v; keepScreenOn = v; descendantFocusability = if (v) FOCUS_BLOCK_DESCENDANTS else FOCUS_BEFORE_DESCENDANTS }
    var parked = false
    private val ring = Ring(context)

    init { addView(ring, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) }

    override fun dispatchTouchEvent(e: MotionEvent) = !parked && (busy || super.dispatchTouchEvent(e))
    fun ring(x: Float, y: Float) = ring.show(x, y)
    fun quiet() = ring.hide()
    fun context(a: Activity) = rootView === a.window.peekDecorView()
}

private class Ring(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFC857.toInt() } // soft amber: used for nothing else on a screen
    private val dp = resources.displayMetrics.density
    private var x0 = 0f
    private var y0 = 0f
    private var since = 0L

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun show(x: Float, y: Float) { x0 = x; y0 = y; since = SystemClock.uptimeMillis(); invalidate() }
    fun hide() { since = 0; invalidate() }

    override fun onDraw(canvas: Canvas) {
        val t = (SystemClock.uptimeMillis() - since) / LASTS
        if (t >= 1f) return
        val ease = 1 - (1 - t) * (1 - t)
        paint.style = Paint.Style.FILL; paint.alpha = (70 * (1 - t)).toInt()
        canvas.drawCircle(x0, y0, 22 * dp * ease, paint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 3 * dp; paint.alpha = (255 * (1 - t)).toInt()
        canvas.drawCircle(x0, y0, (12 + 16 * ease) * dp, paint)
        postInvalidateOnAnimation()
    }

    private companion object { const val LASTS = 500f }
}
