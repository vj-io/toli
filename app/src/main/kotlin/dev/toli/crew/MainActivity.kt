package dev.toli.crew

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.result.contract.ActivityResultContracts.TakePicture
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.toli.core.job.ShareIn
import dev.toli.crew.link.Invite
import dev.toli.crew.link.KeepScreenOn
import dev.toli.crew.link.QrScanner
import dev.toli.crew.link.oemHints
import dev.toli.crew.link.rememberLinkPermission
import dev.toli.crew.link.rememberNotificationAsk
import dev.toli.crew.ui.CrewActions
import dev.toli.crew.ui.PhoneMeter
import dev.toli.crew.ui.Question
import dev.toli.crew.ui.ToliApp
import dev.toli.crew.ui.ended
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var invite by mutableStateOf<String?>(null)
    private var shared by mutableStateOf<String?>(null) // cleaned text from Share, until the home screen has taken it

    override fun onResume() {
        super.onResume()
        (application as Toli).controller.checkWebView()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val bars = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(bars, bars)
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) onNewIntent(intent)
        val toli = (application as Toli).controller
        setContent {
            val state by toli.state.collectAsStateWithLifecycle()
            // Every action that needs a permission asks for it first and goes on when it is there.
            var next by remember { mutableStateOf({}) }
            val link = rememberUpdatedState(rememberLinkPermission { if (it) next() else toli.notice(getString(R.string.need_nearby)) })
            val mic = rememberLauncherForActivityResult(RequestPermission()) { if (it) next() else toli.notice(getString(R.string.need_microphone)) }
            // Toli declares the camera permission, so the system camera refuses to start until it is given.
            var photoLang by rememberSaveable { mutableStateOf("en") }
            val camera = rememberLauncherForActivityResult(TakePicture()) { taken -> if (taken) toli.readPhoto(photoLang) else toli.dropPhoto() }
            val cam = rememberLauncherForActivityResult(RequestPermission()) { if (it) next() else toli.notice(getString(R.string.need_camera)) }
            val ui = rememberCoroutineScope()
            val modelFile = rememberLauncherForActivityResult(OpenDocument()) { it?.let(toli::importModel) }
            val notify = rememberUpdatedState(rememberNotificationAsk { next() }) // once, at the first job: the job starts whatever the answer
            val notifyForApp = rememberLauncherForActivityResult(RequestPermission()) {} // without it an app's reminder hears false
            val actions = remember {
                object : CrewActions by toli {
                    override fun hostCrew() { next = toli::hostCrew; link.value() }
                    override fun scanToJoin() { next = toli::scanToJoin; link.value() }
                    override fun listen(lang: String) { next = { toli.listen(lang) }; mic.launch(Manifest.permission.RECORD_AUDIO) }
                    override fun readPhoto(lang: String) {
                        ui.launch {
                            toli.photoRefusal()?.let { toli.notice(it); return@launch }
                            photoLang = lang
                            next = { try { camera.launch(toli.photoUri()) } catch (e: ActivityNotFoundException) { toli.notice(getString(R.string.photo_no_camera)) } }
                            cam.launch(Manifest.permission.CAMERA)
                        }
                    }
                    override fun importLocalModel() = modelFile.launch(arrayOf("*/*")) // a .litertlm file has no type of its own
                    override fun ask(request: String) { next = { toli.ask(request) }; notify.value() }
                    override fun allowPhone(id: String, allow: Boolean) {
                        toli.allowPhone(id, allow)
                        if (allow && Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                            notifyForApp.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            }
            KeepScreenOn(state.job?.phase?.ended == false)
            ToliApp(
                state, actions,
                stage = { m -> AndroidView({ toli.driver.view.apply { (parent as? ViewGroup)?.removeView(this) } }, m) },
                shot = toli::shot, scanner = { m -> QrScanner(m, toli::joinWith) }, localModelMb = toli.brains.localMb,
                hints = remember { oemHints(this) },
                shared = shared, onShared = { shared = null },
                meter = { m -> val now by toli.meter.collectAsStateWithLifecycle(null); PhoneMeter(now, m, toli::toggleHot.takeIf { BuildConfig.DEBUG }) },
            )
            // The link may come from any web page or message, so the owner decides.
            invite?.let { text ->
                val close = { invite = null }
                val host = Invite.parse(text)?.ticket?.name
                if (host == null) Question(stringResource(R.string.join_bad), stringResource(R.string.join_bad_about), stringResource(R.string.close), stringResource(R.string.back), false, close, close)
                else Question(
                    stringResource(R.string.join_crew_title, host), stringResource(R.string.join_crew_about), stringResource(R.string.join), stringResource(R.string.dont_join), false,
                    { close(); next = { toli.joinWith(text) }; link.value() }, close,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == Intent.ACTION_VIEW) invite = intent.dataString
        if (intent.action == Intent.ACTION_SEND) takeShare(intent)
    }

    /** Share to Toli. Whatever comes is untrusted: text only fills the request field, an image only goes to the photo reader, nothing starts a job. */
    private fun takeShare(intent: Intent) {
        val toli = (application as Toli).controller
        val text = runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT) }.getOrNull()
        @Suppress("DEPRECATION") val stream = runCatching { intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) }.getOrNull()
        setIntent(Intent(this, MainActivity::class.java)) // a recreated screen must not take the share again
        when (ShareIn.branch(intent.action, intent.type, text != null, stream != null)) {
            ShareIn.Branch.TEXT -> when {
                ShareIn.tooLong(text!!) -> toli.notice(getString(R.string.share_too_long))
                else -> ShareIn.clean(text)?.let { shared = it; toli.notice(getString(R.string.share_text_added)) } ?: toli.notice(getString(R.string.share_empty))
            }
            ShareIn.Branch.IMAGE -> toli.shareImage(stream!!, if (resources.configuration.locales[0].language == "hi") "hi" else "en")
            ShareIn.Branch.NONE -> toli.notice(getString(R.string.share_unsupported))
        }
    }
}
