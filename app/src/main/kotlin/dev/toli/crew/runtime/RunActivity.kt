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
import android.text.InputFilter
import android.util.TypedValue
import android.view.Gravity
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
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
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewRenderProcess
import androidx.webkit.WebViewRenderProcessClient
import dev.toli.core.ToliJson
import dev.toli.core.job.AppBundle
import dev.toli.core.job.MAX_REPORT
import dev.toli.core.job.Mistake
import dev.toli.core.sha256
import dev.toli.crew.ImproveStore
import dev.toli.crew.R
import dev.toli.crew.pageError
import dev.toli.crew.ui.said
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    private lateinit var key: String
    /** Errors already noted while this screen is open: an error in a timer repeats without end, and is written once. */
    private val noted = HashSet<String>()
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
        this.key = key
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
        web.webChromeClient = object : Sandbox.Chrome(::refused, ::noteError) {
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
        // Toli's own frame around the app: the app's page cannot reach or cover this line.
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(web, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(TextView(this@RunActivity).apply {
                text = getString(R.string.report_open)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(Color.GRAY)
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                minHeight = (40 * resources.displayMetrics.density).toInt()
                setPadding(minHeight / 2, 0, minHeight / 2, 0)
                setOnClickListener { report() }
            }, LinearLayout.LayoutParams(MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }, MATCH_PARENT, MATCH_PARENT)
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

    /** An error on the app's page, from the same path the tests read. Kept for the night's improvement: the message and where, never what was typed. */
    private fun noteError(message: String, file: String?, line: Int) {
        val text = pageError(message, file, line, site.url) ?: return
        if (noted.size >= 20 || !noted.add(text)) return
        val at = System.currentTimeMillis()
        lifecycleScope.launch(Dispatchers.IO) { ImproveStore.update(this@RunActivity, key) { it.add(Mistake.Kind.ERROR, text, at) } }
    }

    /** "Something's wrong?": the person's words go to the app's queue, to be built as a change at night once Toli has checked them. */
    private fun report() {
        if (asking || isFinishing) return
        asking = true
        val field = EditText(this).apply {
            hint = getString(R.string.report_hint)
            filters = arrayOf(InputFilter.LengthFilter(MAX_REPORT))
            importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
            minLines = 2
        }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(getString(R.string.report_title, shown(this, title.toString())))
            .setMessage(R.string.report_about)
            .setView(field)
            .setPositiveButton(R.string.report_send) { _, _ ->
                val words = field.text.toString()
                lifecycleScope.launch {
                    val kept = withContext(Dispatchers.IO) {
                        var before: Any? = null
                        val after = ImproveStore.update(this@RunActivity, key) { q -> before = q; q.add(Mistake.Kind.REPORT, words, System.currentTimeMillis()) }
                        after != before
                    }
                    say(getString(if (kept) R.string.report_kept else R.string.report_refused))
                }
            }
            .setNegativeButton(R.string.report_cancel, null)
            .setOnDismissListener { asking = false }
            .show()
    }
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

        /** After a proved improvement: the app's kept copy becomes [bundle], so that Open and the home-screen shortcut run it. Nothing when the app was never opened. */
        internal fun refresh(context: Context, appId: String, title: String, bundle: AppBundle) {
            if (file(context, key(appId)).baseFile.exists()) intent(context, appId, title, bundle)
        }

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
