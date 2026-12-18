package dev.toli.crew.runtime

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Message
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.ServiceWorkerClient
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.VisibleForTesting
import androidx.webkit.ProfileStore
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import dev.toli.core.job.AppBundle

/** Whether an address is exactly an app's own: https, the app's host [site], no port. The one test behind [Site.owns] and [Bridge.from]. */
internal fun atSite(scheme: String?, host: String?, port: Int, site: String) = scheme == "https" && host == site && port == -1

/** A generated app and the private address it is served from. Nothing at this address exists outside memory. */
internal class Site(val host: String, val bundle: AppBundle) {
    val url = "https://$host/"
    fun owns(u: Uri) = atSite(u.scheme, u.host, u.port, host)
}

/** The walls around a generated app. The same for a tested app and for an app the user runs. */
internal object Sandbox {
    /** Inline code and eval stay allowed: the whole app is untrusted either way, and the walls below do not depend on it. */
    const val INLINE_CSP = "default-src 'none'; script-src 'unsafe-inline' 'unsafe-eval' data: blob:; style-src 'unsafe-inline' data:; " +
        "img-src data: blob:; font-src data:; media-src data: blob: mediastream:; worker-src blob:; base-uri 'none'; form-action 'none'"
    private const val CSP = "default-src 'none'; script-src 'self' 'unsafe-inline' 'unsafe-eval' blob:; style-src 'self' 'unsafe-inline'; " +
        "img-src 'self' data: blob:; font-src 'self' data:; media-src 'self' data: blob: mediastream:; connect-src 'self' data: blob:; " +
        "worker-src blob:; manifest-src 'self'; frame-src 'none'; object-src 'none'; base-uri 'self'; form-action 'self'"

    private val NEEDED = listOf(
        WebViewFeature.MULTI_PROFILE, WebViewFeature.DOCUMENT_START_SCRIPT, WebViewFeature.WEB_MESSAGE_LISTENER,
        WebViewFeature.WEB_VIEW_RENDERER_TERMINATE, WebViewFeature.WEB_VIEW_RENDERER_CLIENT_BASIC_USAGE, WebViewFeature.PROXY_OVERRIDE, WebViewFeature.DELETE_BROWSING_DATA,
        WebViewFeature.GET_WEB_VIEW_RENDERER, WebViewFeature.VISUAL_STATE_CALLBACK,
    )

    /**
     * The first WebView that keeps to the Connection-Allowlist header, by Chromium's plan (an origin trial ran from 148 to 151).
     * That header is the only wall against a peer connection from a fresh frame, so an older WebView is refused. Tests may raise it.
     */
    @VisibleForTesting internal var minimum = 152

    /** The major version in a WebView's version name such as "158.0.8127.92". Null when it does not start with one. */
    internal fun major(versionName: String?) = versionName?.substringBefore('.')?.toIntOrNull()

    /** Null when this phone's WebView has every wall, else what the person can do about it. */
    fun problem(context: Context): String? =
        problem(WebViewCompat.getCurrentWebViewPackage(context)?.versionName) { NEEDED.all { WebViewFeature.isFeatureSupported(it) } }

    /** The same from the WebView's version name. [complete] says whether it has every feature the walls need. */
    internal fun problem(versionName: String?, complete: () -> Boolean): String? {
        val version = major(versionName)
        return when {
            version == null -> "Android System WebView is missing or turned off on this phone. Toli needs version $minimum or newer from the Play Store."
            version < minimum -> "Android System WebView on this phone is version $versionName, and Toli needs $minimum or newer. Update it in the Play Store."
            !complete() -> "Android System WebView $versionName on this phone lacks a part Toli needs. Update it in the Play Store."
            else -> null
        }
    }

    /** A WebView with every door closed. [profile] keeps its storage, and its render process, apart from other profiles. */
    @SuppressLint("SetJavaScriptEnabled")
    fun <W : WebView> close(web: W, profile: String): W {
        problem(web.context)?.let { throw IllegalStateException(it) }
        WebViewCompat.setProfile(web, profile)
        // Catches what the page policy does not cover, such as early connections from a link tag: every host is sent to a closed port.
        ProxyController.getInstance().setProxyOverride(ProxyConfig.Builder().addProxyRule("127.0.0.1:9").removeImplicitRules().build(), Runnable::run) {}
        val p = checkNotNull(ProfileStore.getInstance().getProfile(profile))
        p.cookieManager.setAcceptCookie(false)
        p.cookieManager.setAcceptThirdPartyCookies(web, false)
        p.serviceWorkerController.apply {
            serviceWorkerWebSettings.apply { blockNetworkLoads = true; allowFileAccess = false; allowContentAccess = false }
            setServiceWorkerClient(object : ServiceWorkerClient() {
                override fun shouldInterceptRequest(request: WebResourceRequest) = refusal()
            })
        }
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            blockNetworkLoads = true
            allowFileAccess = false
            allowContentAccess = false
            safeBrowsingEnabled = false // nothing here comes from the network
            setGeolocationEnabled(false)
            setSupportMultipleWindows(true) // so that a new window is a question, and the answer is no
            javaScriptCanOpenWindowsAutomatically = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
            setSupportZoom(false)
        }
        web.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        web.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_BOUND, false) // a greedy app dies before Toli does
        return web
    }

    fun script(context: Context, name: String) = context.assets.open("toli/$name").bufferedReader().use { it.readText() }

    fun refusal() = WebResourceResponse("text/plain", "utf-8", 403, "Refused", emptyMap(), ByteArray(0).inputStream())

    private val HINTS = Regex("""<link\b[^>]*\brel\s*=\s*["']?[^"'>]*\b(?:dns-prefetch|preconnect)\b[^>]*>""", RegexOption.IGNORE_CASE)

    private val types = mapOf(
        "html" to "text/html", "htm" to "text/html", "js" to "text/javascript", "mjs" to "text/javascript", "css" to "text/css",
        "json" to "application/json", "webmanifest" to "application/manifest+json", "svg" to "image/svg+xml", "csv" to "text/csv",
    )

    fun type(file: String) = types[file.substringAfterLast('.').lowercase()] ?: "text/plain"

    /** Answers from the bundle or refuses. Null (which would mean "ask the network") is returned only for addresses that carry their own data. */
    fun serve(site: Site?, request: WebResourceRequest, sensors: Boolean = false): WebResourceResponse? {
        val u = request.url
        if (u.scheme == "data" || u.scheme == "blob") return null
        if (site == null || !site.owns(u)) return refusal()
        val name = u.path.orEmpty().trimStart('/').ifEmpty { "index.html" }
        // Hints that make the browser look up or connect to a host before any request. They could carry data out in a host name.
        val text = (site.bundle.files[name] ?: if (name == "favicon.ico") "" else null)?.let { if (type(name) == "text/html") it.replace(HINTS, "") else it }
        val motion = if (sensors) "(self)" else "()"
        val headers = mapOf(
            "Content-Security-Policy" to CSP,
            "Connection-Allowlist" to "(response-origin)", // also stops early connections and peer connections; see [minimum]
            "Permissions-Policy" to "accelerometer=$motion, gyroscope=$motion, magnetometer=$motion",
            "X-Content-Type-Options" to "nosniff", "X-DNS-Prefetch-Control" to "off",
            "Referrer-Policy" to "no-referrer", "Cache-Control" to "no-store",
        )
        return if (text == null) WebResourceResponse(type(name), "utf-8", 404, "Not in this app", headers, ByteArray(0).inputStream())
        else WebResourceResponse(type(name), "utf-8", 200, "OK", headers, text.encodeToByteArray().inputStream())
    }

    /** Page clients that keep the walls up. [refused] hears, in plain words, about everything that was turned away. */
    open class Guard(private val site: () -> Site?, private val refused: (String) -> Unit) : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val s = site()
            // A request to another Toli address is a late one from the app that was here before. It is refused without blaming this app.
            val late = request.url.host?.endsWith(".toli.invalid") == true
            if (s == null || !s.owns(request.url) && !late && request.url.scheme !in setOf("data", "blob")) refused("The app tried to reach ${request.url.toString().take(120)}. Apps have no network.")
            return serve(s, request)
        }
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (site()?.owns(request.url) == true) return false
            refused("The app tried to open ${request.url.toString().take(120)}. Links out of the app are refused.")
            return true
        }
    }

    open class Chrome(private val refused: (String) -> Unit, private val error: (String, String?, Int) -> Unit) : WebChromeClient() {
        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
            refused("The app tried to open a new window.")
            return false
        }
        override fun onConsoleMessage(m: ConsoleMessage): Boolean {
            if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) error(m.message(), m.sourceId(), m.lineNumber())
            return true
        }
    }
}
