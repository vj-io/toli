package dev.toli.crew.runtime

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.ActivityManager
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.WebView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.toli.core.job.AppBundle
import dev.toli.core.job.Check
import dev.toli.core.job.Step
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

@RunWith(AndroidJUnit4::class)
class RunActivityTest {
    private val device = InstrumentationRegistry.getInstrumentation().uiAutomation
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun find(v: View): WebView? = v as? WebView ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
    private fun ActivityScenario<RunActivity>.ask(code: String): String {
        repeat(3) { // a page that is just being loaded again takes the question with it
            val f = CompletableFuture<String>()
            onActivity { a -> find(a.findViewById(android.R.id.content))!!.evaluateJavascript(code) { f.complete(it) } }
            try { return f.get(2, TimeUnit.SECONDS).trim('"') } catch (_: TimeoutException) { note("no answer to: ${code.take(60)}") }
        }
        throw AssertionError("The page did not answer")
    }
    private fun until(what: String, seconds: Int = 6, ok: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + seconds * 1000
        while (!ok()) { assertTrue("Timed out: $what", SystemClock.elapsedRealtime() < end); SystemClock.sleep(50) }
    }
    private fun node(text: String): AccessibilityNodeInfo? = device.rootInActiveWindow?.findAccessibilityNodeInfosByText(text)?.let { all -> all.firstOrNull { it.text?.toString().equals(text, ignoreCase = true) } ?: all.firstOrNull() }
    private fun ActivityScenario<RunActivity>.press(text: String) {
        runCatching { until("$text on screen") { node(text) != null } }.onFailure { describe(); throw it }
        assertTrue(node(text)!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    /** Says why a dialog may be missing: the state of the phone, the windows, the activity and the page. Of other apps only the package name. */
    private fun ActivityScenario<RunActivity>.describe() {
        fun words(n: AccessibilityNodeInfo?): String = if (n == null) "" else n.text?.let { "$it|" }.orEmpty() + (0 until n.childCount).joinToString("") { words(n.getChild(it)) }
        val m = ActivityManager.MemoryInfo().also(context.getSystemService(ActivityManager::class.java)::getMemoryInfo)
        note("lit ${context.getSystemService(PowerManager::class.java).isInteractive}, locked ${context.getSystemService(KeyguardManager::class.java).isKeyguardLocked}, short of memory ${m.lowMemory}, free ${m.availMem shr 20} MB")
        device.serviceInfo = device.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        SystemClock.sleep(300)
        note("window in front: ${device.rootInActiveWindow?.packageName}")
        for (w in device.windows) w.root.let { r -> note("window type ${w.type} focused ${w.isFocused} ${r?.packageName} ${if (r?.packageName == context.packageName) words(r) else ""}") }
        note("activity $state")
        if (state != Lifecycle.State.DESTROYED) {
            onActivity { a ->
                val w = find(a.findViewById(android.R.id.content))
                note("activity finishing ${a.isFinishing}, window focus ${a.hasWindowFocus()}, page ${w?.progress}% ${w?.width}x${w?.height}")
            }
            note("page: " + runCatching { ask("[document.readyState,document.hasFocus(),document.visibilityState,typeof toliAsk,document.querySelector('b')?.textContent,document.querySelector('p')?.textContent].join(' ')") }.getOrElse { "no answer, $it" })
        }
        if (Build.VERSION.SDK_INT >= 30) for (e in context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 4))
            note("ended ${(System.currentTimeMillis() - e.timestamp) / 1000} s ago: ${e.processName.substringAfter(':')} reason ${e.reason} status ${e.status} ${e.description} rss ${e.rss / 1024} MB")
    }

    private val counter = page("<p></p><script>localStorage.n=+(localStorage.n||0)+1;document.querySelector('p').textContent=localStorage.n</script>")
    private val text = "document.querySelector('p')?.textContent"

    @Test fun savedDataStaysWithItsApp() {
        val id = UUID.randomUUID().toString()
        for (n in 1..3) launchRun(id, "Counter", counter).use { s -> until("start $n") { s.ask(text) == "$n" } }
        launchRun("$id-other", "Counter", counter).use { s -> until("another app starts empty") { s.ask(text) == "1" } }
    }

    @Test fun backReturns(): Unit = launchRun("back", "Back", counter).use { s ->
        until("open") { s.ask(text) != "null" }
        until("focus") { device.rootInActiveWindow?.packageName == context.packageName }
        device.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        until("closed") { s.state == Lifecycle.State.DESTROYED }
    }

    @Test fun staysClearOfTheSystemBars(): Unit = launchRun("bars", "Bars", page("<style>body{background:#c81e1e}</style>")).use { s ->
        until("open") { s.ask("document.readyState") == "complete" }
        s.onActivity { a ->
            val w = find(a.findViewById(android.R.id.content))!!
            val bars = ViewCompat.getRootWindowInsets(w)!!.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val at = IntArray(2).also(w::getLocationInWindow)
            assertTrue("$bars", bars.top > 0)
            assertEquals(bars.top, at[1])
            assertEquals(a.window.decorView.height - bars.bottom, at[1] + w.height)
        }
    }

    private val shaker = page("<p>0</p><b></b><script>let n=0;DeviceMotionEvent.requestPermission().then(r=>{document.querySelector('b').textContent=r});addEventListener('devicemotion',()=>{document.querySelector('p').textContent=++n})</script>")

    @Test fun motionSensorsNeedTheOwner() {
        launchRun("shake", "Sh\u200Bake", shaker).use { s -> // Toli shows the name cleaned
            until("question") { node("Let “Shake” use the motion sensors?") != null }
            s.press("Don't allow")
            until("answer") { s.ask("document.querySelector('b').textContent") == "denied" }
            SystemClock.sleep(1000)
            assertEquals("0", s.ask(text))
        }
        launchRun("shake", "Shake", shaker).use { s ->
            s.press("Allow this time") // asked again: the answer is not remembered
            until("sensor events") { (s.ask(text).toIntOrNull() ?: 0) > 3 }
            assertEquals("granted", s.ask("document.querySelector('b').textContent"))
        }
    }

    @Test fun cameraAndMicrophoneNeedTheOwner() {
        fun app(what: String) = page("<p></p><script>navigator.mediaDevices.getUserMedia($what).then(()=>{document.querySelector('p').textContent='on'},e=>{document.querySelector('p').textContent=e.name})</script>")
        for ((what, words) in listOf("{video:true}" to "the camera", "{audio:true}" to "the microphone")) launchRun("cam", "Mirror", app(what)).use { s ->
            until("question about $words") { node("Let “Mirror” use $words?") != null }
            assertEquals("", s.ask(text))
            s.press("Don't allow")
            until("refusal") { s.ask(text) == "NotAllowedError" }
        }
    }

    /** Runs only where the owner has already given Toli the camera or the microphone. The stream is stopped at once and nothing is kept. */
    @Test fun anAllowedDeviceOpens() {
        val given = listOf("{video:true}" to Manifest.permission.CAMERA, "{audio:true}" to Manifest.permission.RECORD_AUDIO)
            .filter { context.checkSelfPermission(it.second) == PackageManager.PERMISSION_GRANTED }
        note("owner has granted ${given.map { it.second }}")
        assumeTrue("Toli has neither permission on this phone", given.isNotEmpty())
        for ((what, _) in given) launchRun("cam", "Mirror", page("<p></p><script>navigator.mediaDevices.getUserMedia($what).then((s)=>{s.getTracks().forEach((t)=>t.stop());document.querySelector('p').textContent='on'},e=>{document.querySelector('p').textContent=e.name})</script>")).use { s ->
            s.press("Allow this time")
            until("$what answered") { s.ask(text).isNotEmpty() }
            assertEquals("on", s.ask(text))
        }
    }

    /** Sets a reminder [at] milliseconds ahead and vibrates, then shows both answers. */
    private fun reminding(at: Long) = page("<p></p><script>Promise.all([toli.remind('fee', Date.now() + $at, 'Fee due', 'Pay the tutor'), toli.vibrate(100)]).then((r) => { document.querySelector('p').textContent = r.join(' ') })</script>")
    private val wants = "“Fees” wants to remind you, vibrate and share text. Allow?"
    /** Built here, not taken from [PhoneBridge]: the same address Android files the alarm under. Null when no alarm waits. */
    private fun alarm(key: String, id: String) = PendingIntent.getBroadcast(context, 0, Intent(context, Reminder::class.java).setData(Uri.parse("toli://$key/$id")), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)
    private fun notifications() { if (Build.VERSION.SDK_INT >= 33) device.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS) }
    private fun shown(key: String) = context.getSystemService(NotificationManager::class.java).activeNotifications.firstOrNull { it.tag == "toli://$key/fee" }

    @Test fun remindersAndVibrationNeedTheOwnerOnce() {
        notifications()
        val id = "bridge-" + UUID.randomUUID()
        val key = RunActivity.key(id)
        launchRun(id, "Fe\u202Ees\u201D", reminding(3_600_000)).use { s -> // Toli shows the name cleaned
            until("question") { node(wants) != null }
            assertEquals("nothing happens before the answer", "", s.ask(text))
            assertNull(alarm(key, "fee"))
            s.press("Allow")
            until("both done") { s.ask(text) == "true true" }
            assertNotNull(alarm(key, "fee"))
            s.ask("toli.cancelReminder('fee').then((r) => { document.querySelector('p').textContent = 'cancelled ' + r })")
            until("cancelled") { s.ask(text) == "cancelled true" }
            assertNull(alarm(key, "fee"))
        }
        launchRun(id, "Fees", reminding(3_600_000)).use { s ->
            until("allowed without a question") { s.ask(text) == "true true" }
            assertNull(node(wants))
        }
        assertNotNull(alarm(key, "fee"))
        PhoneBridge.allow(context, key, false) // what the app's card does
        assertNull("turning it off cancels the reminders", alarm(key, "fee"))
        launchRun(id, "Fees", reminding(3_600_000)).use { s ->
            until("refused without a question") { s.ask(text) == "false false" }
            assertNull(node(wants))
        }
    }

    @Test fun noIsKeptAndTheAppHearsFalse() {
        val id = "bridge-" + UUID.randomUUID()
        launchRun(id, "Fees", reminding(3_600_000)).use { s ->
            s.press("Don't allow")
            until("refused") { s.ask(text) == "false false" }
        }
        assertNull(alarm(RunActivity.key(id), "fee"))
        launchRun(id, "Fees", reminding(3_600_000)).use { s ->
            until("refused without a question") { s.ask(text) == "false false" }
            assertNull(node(wants))
        }
    }

    /** The whole way on a real phone: the page sets a reminder a few seconds ahead, the alarm service brings it, and it shows under the app's name. */
    @Test fun aReminderComesWithTheAppsName() {
        notifications()
        val id = "bridge-" + UUID.randomUUID()
        val key = RunActivity.key(id)
        launchRun(id, "Fe\u202Ees\u201D", reminding(8_000)).use { s -> // Toli shows the name cleaned
            s.press("Allow")
            until("set") { s.ask(text) == "true true" }
            until("shown", seconds = 90) { shown(key) != null }
        }
        val n = shown(key)!!.notification
        assertEquals("Fee due", n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertEquals("Pay the tutor", n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
        assertEquals("Fees", n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString())
        context.getSystemService(NotificationManager::class.java).cancel("toli://$key/fee", 0)
        // Turned off after it was set: a reminder that still comes shows nothing.
        PhoneBridge.allow(context, key, false)
        PhoneBridge.show(context, Intent(context, Reminder::class.java).setData(Uri.parse("toli://$key/fee")).putExtra(PhoneBridge.TITLE, "Fee due"))
        SystemClock.sleep(500)
        assertNull(shown(key))
    }

    /** A frame inside the app, at the app's own address, calls the bridge from its own window, or posts to the raw channel when its page script did not run. */
    private val framed = page("<p></p><iframe srcdoc='<b>in</b>'></iframe><script>" +
        "const f = document.querySelector('iframe'), p = document.querySelector('p');" +
        "f.onload = () => { const w = f.contentWindow;" +
        " if (w.toli) { p.textContent = 'posted'; w.toli.vibrate(100).then((r) => { p.textContent = 'heard ' + r }) }" +
        " else if (w.toliBridge) { p.textContent = 'posted'; w.toliBridge.onmessage = (e) => { p.textContent = 'heard ' + e.data }; w.toliBridge.postMessage(JSON.stringify({ n: '1', op: 'vibrate', args: [100] })) }" +
        " else p.textContent = 'no bridge in the frame' }</script>")

    /** The bridge hears only the app's own page. The frame has the same address, yet its call gets no question and no answer. */
    @Test fun aFrameInsideTheAppIsNotHeard() {
        launchRun("bridge-" + UUID.randomUUID(), "Fees", framed).use { s ->
            runCatching { until("the frame called") { s.ask(text).isNotEmpty() } }
            val said = s.ask(text)
            note("frame: $said") // the test counts only when it ran and the frame posted
            assumeTrue("the frame had no way to call: $said", said == "posted")
            SystemClock.sleep(2_000)
            assertNull("no question", node(wants))
            assertEquals("no answer", "posted", s.ask(text))
            // The page's own call is heard, so the silence above is the wall and not a broken bridge.
            s.ask("toli.vibrate(100).then((r) => { document.querySelector('p').textContent = 'main ' + r })")
            s.press("Don't allow")
            until("the page heard") { s.ask(text) == "main false" }
        }
    }

    @Test fun aStuckTestDoesNotHurtTheRunningApp(): Unit = launchRun("side", "Side", counter).use { s ->
        until("open") { s.ask(text) != "null" }
        lateinit var d: WebAppDriver
        s.onActivity { d = WebAppDriver(it) }
        runBlocking {
            d.load(fixture("loop.html"))
            val r = d.run(Check("c", "check", steps = listOf(Step.Tap("go")))).result
            assertEquals("The app froze and did not answer for 4 seconds", r.got)
        }
        s.onActivity { a -> (a.findViewById<ViewGroup>(android.R.id.content)).let { assertTrue(find(it.getChildAt(it.childCount - 1)) != null) } }
        runBlocking { d.close() }
        assertTrue(s.ask(text).toInt() > 0)
    }

    @Test fun aCrashClosesTheApp(): Unit = launchRun("crash", "Crash", counter).use { s ->
        until("open") { s.ask(text) != "null" }
        s.onActivity { find(it.findViewById(android.R.id.content))!!.loadUrl("chrome://crash") }
        until("closed") { s.state == Lifecycle.State.DESTROYED }
    }

    /** On a phone whose WebView lacks a wall, "Open app" says how to update it instead of crashing. */
    @Test fun anOldWebViewIsNamedNotACrash() {
        val was = Sandbox.minimum
        try {
            Sandbox.minimum = 10_000
            launchRun("old", "Old", counter).use { s -> until("closed") { s.state == Lifecycle.State.DESTROYED } }
        } finally { Sandbox.minimum = was }
        launchRun("old", "Old", counter).use { s -> until("open") { s.ask(text) != "null" } } // the control: the same app opens on this phone
    }

    @Test fun exportRunsAsOneFile() {
        val app = AppBundle(mapOf(
            "index.html" to "<!DOCTYPE html><html><head><title>T</title><link rel='stylesheet' href='css/a.css'><script defer src=\"late.js\"></script></head><body><img src='pic.svg'><p>₹</p><script type=\"module\" src=\"./main.js\"></script></body></html>",
            "css/a.css" to "p{color:rgb(1, 2, 3);background:url(../pic.svg)}",
            "late.js" to "window.late=document.querySelector('p').textContent+'</script>'",
            "main.js" to "import { twice } from './lib/twice.js';\nwindow.main=twice(21);",
            "lib/twice.js" to "import { two } from '../two.js';\nexport const twice=(n)=>n*two;",
            "two.js" to "export const two=2;",
            "pic.svg" to "<svg xmlns='http://www.w3.org/2000/svg' width='7' height='7'/>",
        ))
        val f = File(context.cacheDir, "export.html").apply { writeText(exportHtml(app)) }
        launchRun("export", "Export", page("")).use { s ->
            s.onActivity { a ->
                a.setContentView(WebView(a).apply { settings.javaScriptEnabled = true; settings.allowFileAccess = true; loadUrl("file://$f") })
            }
            val all = "[window.late,window.main,document.images[0]?.naturalWidth,getComputedStyle(document.querySelector('p')||document.body).color,getComputedStyle(document.querySelector('p')||document.body).backgroundImage.slice(0,24)].join(' ')"
            var last = ""
            runCatching { until("export") { last = s.ask(all); last.startsWith("₹") && "42" in last } }
            assertEquals("₹\\u003C/script> 42 7 rgb(1, 2, 3) url(\\\"data:image/svg+xml;", last)
            assertEquals("blocked", run {
                s.ask("window.r='?';fetch('https://example.com').then(()=>{r='out'},()=>{r='blocked'})")
                until("fetch") { s.ask("r") != "?" }; s.ask("r")
            })
            // No bridge outside Toli: a call without the guard hears false.
            s.ask("toli.vibrate(100).then((r) => { window.v = String(r) })")
            until("the stand-in answers") { s.ask("window.v") == "false" }
        }
        f.delete()
    }
}
