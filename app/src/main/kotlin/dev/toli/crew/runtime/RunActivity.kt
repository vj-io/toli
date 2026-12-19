package dev.toli.crew.runtime

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.BidiFormatter
import android.util.AtomicFile
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewRenderProcess
import androidx.webkit.WebViewRenderProcessClient
import dev.toli.core.ToliJson
import dev.toli.core.job.AppBundle
import dev.toli.core.sha256
import dev.toli.crew.R
import dev.toli.crew.ui.said
import kotlinx.serialization.Serializable
import java.io.File

/**
 * Runs a finished app for its user, full screen. What the app saves stays on the phone for its next start.
 * Start it with [intent]. The same intent works for a home-screen shortcut.
 */
@SuppressLint("InvalidFragmentVersionForActivityResult") // no fragments here; without this the release build stops
class RunActivity : ComponentActivity() {
    @Serializable
    private class Saved(val title: String, val bundle: AppBundle)

    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private lateinit var site: Site
    @Volatile private var sensors = false // read on the browser's own thread
    private var asking = false
    private var bridge: Bridge? = null
    private var answered: ((Boolean) -> Unit)? = null
    private val phonePermission = registerForActivityResult(RequestMultiplePermissions()) { r -> answered?.invoke(r.isNotEmpty() && r.values.all { it }); answered = null }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        root = FrameLayout(this)
        setContentView(root)
        val key = intent.getStringExtra(KEY)?.takeIf { it.matches(Regex("[0-9a-f]{16}")) }
        val saved = key?.let { k -> runCatching { ToliJson.decodeFromString(Saved.serializer(), file(this, k).readFully().decodeToString()) }.getOrNull() }
        if (saved == null) { say(getString(R.string.run_gone)); finish(); return }
        title = saved.title
        site = Site("$key.toli.invalid", saved.bundle)
        Sandbox.problem(this)?.let { say(it); finish(); return }
        web = Sandbox.close(WebView(this), PROFILE)
        val own = Bridge.origins(site.host) // the page's questions are heard from this app's address alone
        WebViewCompat.addWebMessageListener(web, "toliAsk", own) { _, _, _, _, reply ->
            ask(R.string.cap_sensors, R.string.run_about_sensors) { yes ->
                if (yes) { sensors = true; WebViewCompat.removeWebMessageListener(web, "toliAsk"); web.reload() } else reply.postMessage("denied")
            }
        }
        WebViewCompat.addDocumentStartJavaScript(web, Sandbox.script(this, "sandbox.js"), ORIGINS)
        // Reminders, vibration and the share sheet, once the owner allows them for this app. The bridge checks every call; the page reaches nothing else.
        // Only while the app is in front: one left in the background, or under an open share sheet, cannot buzz, share or ask.
        val bridge = Bridge({ PhoneBridge.grant(this, key) }, { PhoneBridge.keep(this, key, it) }, ::askOnce, { PhoneBridge.act(this, key, it) }).also { bridge = it }
        WebViewCompat.addWebMessageListener(web, "toliBridge", own) { _, m, origin, main, reply ->
            val (n, ask) = Bridge.heard(main, origin.scheme, origin.host, origin.port, site.host) { runCatching { m.data }.getOrNull() } ?: return@addWebMessageListener
            bridge.call(ask.takeIf { lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }) { reply.postMessage("$n $it") }
        }
        WebViewCompat.addDocumentStartJavaScript(web, Sandbox.script(this, "bridge.js"), ORIGINS)
        web.webViewClient = object : Sandbox.Guard({ site }, ::refused) {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest) = Sandbox.serve(site, request, sensors)
            override fun onPageFinished(view: WebView, url: String) = paintBars()
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                root.removeView(web)
                web.destroy()
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) { say(getString(R.string.run_stopped, shown(this@RunActivity, title.toString()))); finish() } else recreate()
                return true
            }
        }
        web.webChromeClient = object : Sandbox.Chrome(::refused, { _, _, _ -> }) {
            override fun onPermissionRequest(request: PermissionRequest) {
                val wants = request.resources.map { WANTS[it] }
                if (!site.owns(request.origin) || wants.isEmpty() || wants.any { it == null }) return request.deny()
                ask(if (wants.size > 1) R.string.cap_both else wants.single()!!.first) { yes ->
                    if (!yes) return@ask request.deny()
                    answered = { if (it) request.grant(request.resources) else request.deny() }
                    phonePermission.launch(wants.map { it!!.second }.toTypedArray())
                }
            }
        }
        WebViewCompat.setWebViewRenderProcessClient(web, { it.run() }, object : WebViewRenderProcessClient() {
            override fun onRenderProcessUnresponsive(view: WebView, renderer: WebViewRenderProcess?) { renderer?.terminate() }
            override fun onRenderProcessResponsive(view: WebView, renderer: WebViewRenderProcess?) {}
        })
        web.setDownloadListener { _, _, _, _, _ -> refused("The app tried to save a file. Downloads are refused.") }
        root.addView(web, MATCH_PARENT, MATCH_PARENT)
        web.requestFocus() // the browser holds back sensors and key presses from a page without focus
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, all ->
            val i = all.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            v.updatePadding(i.left, i.top, i.right, i.bottom)
            WindowInsetsCompat.CONSUMED
        }
        web.loadUrl(site.url)
    }

    override fun onPause() { super.onPause(); if (::web.isInitialized) web.onPause() }
    override fun onResume() { super.onResume(); bridge?.back(); if (::web.isInitialized) web.onResume() } // back from a share sheet, if one was open
    override fun onDestroy() { super.onDestroy(); if (::web.isInitialized) { root.removeView(web); web.destroy() } }

    /** Asks the owner, every time. One question at a time, so an app cannot bury the owner in questions. */
    private fun ask(what: Int, about: Int = R.string.run_about, answer: (Boolean) -> Unit) {
        if (asking || isFinishing) return answer(false)
        asking = true
        var yes = false
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(getString(R.string.permission_title, shown(this, title.toString()), getString(what)))
            .setMessage(about)
            .setPositiveButton(R.string.run_allow) { _, _ -> yes = true }
            .setNegativeButton(R.string.dont_allow, null)
            .setOnDismissListener { asking = false; answer(yes) }
            .show()
    }

    /**
     * Asks once for the bridge, and the answer is kept. Null when there is no answer: another question is open, or this one was closed without a button.
     * After a yes, Android asks whether Toli may post notifications before the app's waiting calls run, so that a reminder hears whether it can show.
     */
    private fun askOnce(answer: (Boolean?) -> Unit): Boolean {
        if (asking || isFinishing) return false
        asking = true
        var said: Boolean? = null
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(getString(R.string.bridge_ask, shown(this, title.toString())))
            .setMessage(R.string.bridge_about)
            .setPositiveButton(R.string.bridge_allow) { _, _ -> said = true }
            .setNegativeButton(R.string.dont_allow) { _, _ -> said = false }
            .setOnDismissListener {
                asking = false
                if (said == true && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    answered = { answer(true) }
                    phonePermission.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                } else answer(said)
            }
            .show()
        return true
    }

    private fun refused(said: String) = runOnUiThread { say(resources.said(said)) }
    private fun say(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    /** The app ends at the system bars. Their background takes the colour of the page, so that no black strip shows. */
    private fun paintBars() = web.evaluateJavascript("[document.body, document.documentElement].map((e) => e ? getComputedStyle(e).backgroundColor : '').join('|')") { css ->
        val rgb = Regex("rgb\\((\\d+), (\\d+), (\\d+)\\)").find(css)?.destructured?.let { (r, g, b) -> Color.rgb(r.toInt(), g.toInt(), b.toInt()) } ?: Color.WHITE
        root.setBackgroundColor(rgb)
        WindowCompat.getInsetsController(window, root).apply {
            isAppearanceLightStatusBars = ColorUtils.calculateLuminance(rgb) > 0.4
            isAppearanceLightNavigationBars = isAppearanceLightStatusBars
        }
    }

    companion object {
        private const val KEY = "app"
        private const val PROFILE = "toli-apps"
        private val ORIGINS = setOf("https://*.toli.invalid")
        private val WANTS = mapOf(
            PermissionRequest.RESOURCE_VIDEO_CAPTURE to (R.string.cap_camera to Manifest.permission.CAMERA),
            PermissionRequest.RESOURCE_AUDIO_CAPTURE to (R.string.cap_microphone to Manifest.permission.RECORD_AUDIO),
        )

        private fun file(c: Context, key: String) = AtomicFile(File(File(c.filesDir, "run").apply { mkdirs() }, "$key.json"))

        /** What an app's saved data and its bridge answer are kept under. */
        internal fun key(appId: String) = sha256(appId).take(16)

        /** The name of the app kept under [key], null when there is none. */
        internal fun title(c: Context, key: String) = runCatching { ToliJson.decodeFromString(Saved.serializer(), file(c, key).readFully().decodeToString()).title }.getOrNull()

        /** An app's name as Toli's own questions and notifications show it: [plainName], set apart from the words around it. */
        internal fun shown(c: Context, name: String): String = BidiFormatter.getInstance().unicodeWrap(plainName(name).ifEmpty { c.getString(R.string.app_untitled) })

        /** Opens the app kept under [key]. */
        internal fun open(context: Context, key: String): Intent = Intent(context, RunActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra(KEY, key)

        /** Keeps [bundle] on the phone and returns the intent that runs it. The same [appId] keeps its saved data when the app is updated. */
        fun intent(context: Context, appId: String, title: String, bundle: AppBundle): Intent {
            val key = key(appId)
            val f = file(context, key)
            val out = f.startWrite()
            try {
                out.write(ToliJson.encodeToString(Saved.serializer(), Saved(title.take(60), bundle)).encodeToByteArray())
                f.finishWrite(out)
            } catch (e: Exception) { f.failWrite(out); throw e }
            return open(context, key)
        }
    }
}
