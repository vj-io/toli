package dev.toli.crew

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import dev.toli.crew.ui.CrewActions
import dev.toli.crew.ui.LocalOpening
import dev.toli.crew.ui.LocalStill
import dev.toli.crew.ui.ToliApp
import dev.toli.crew.ui.ToliTheme
import dev.toli.crew.ui.Type
import kotlinx.coroutines.delay
import java.lang.reflect.Proxy
import java.util.Locale

private const val TAG = "Gallery"

/** How the next screen is drawn. Applies to this activity only, so no system setting is touched. */
private data class Look(val lang: String? = null, val font: Float = 0f, val widthDp: Int = 0)

/**
 * Debug only. Shows any screen with sample state:
 *   am start -n dev.toli.crew/.GalleryActivity --es screen job_fixing --es lang hi
 * Other extras: --ef font 1.5, --ei width 360 (in dp), --ez land true, --ez still true (no movement),
 * --ez live true (code arrives in small pieces, and recompositions are counted in logcat).
 * Screens: the keys of Samples.all, "selfcheck", "tour" and "list".
 */
class GalleryActivity : ComponentActivity() {
    override fun attachBaseContext(base: Context) {
        val c = Configuration()
        look.lang?.let { c.setLocale(Locale.forLanguageTag(it)); Locale.setDefault(Locale.forLanguageTag(it)) }
        if (look.font > 0) c.fontScale = look.font
        if (look.widthDp > 0) c.densityDpi = base.resources.displayMetrics.run { minOf(widthPixels, heightPixels) } * 160 / look.widthDp
        super.attachBaseContext(base.createConfigurationContext(c))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        val want = Look(intent.getStringExtra("lang"), intent.getFloatExtra("font", 0f), intent.getIntExtra("width", 0))
        if (want != look) { look = want; super.onCreate(null); recreate(); return }
        super.onCreate(savedInstanceState)
        requestedOrientation = if (intent.getBooleanExtra("land", false)) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        show(intent)
    }

    private fun show(intent: Intent) {
        val name = intent.getStringExtra("screen") ?: "list"
        setContent {
            CompositionLocalProvider(LocalStill provides intent.getBooleanExtra("still", false)) {
                when (name) {
                    "list" -> Lines(Samples.all.keys.toList())
                    "selfcheck" -> {
                        val (run, bad) = remember { selfCheck() }
                        Log.i(TAG, "selfcheck run=$run failed=${bad.size}" + bad.joinToString("") { "\n$it" })
                        Lines(listOf("$run rules checked, ${bad.size} failed") + bad)
                    }
                    "tour" -> Tour()
                    else -> Samples.all[name]?.let { Show(it, intent.getBooleanExtra("live", false)) } ?: Lines(listOf("No screen \"$name\""))
                }
            }
        }
        Log.i(TAG, "showing $name")
    }

    companion object { private var look = Look() }
}

private val actions = Proxy.newProxyInstance(CrewActions::class.java.classLoader, arrayOf(CrewActions::class.java)) { _, m, args ->
    // The key of a cloud model must not reach the log, not even from a gallery.
    if (m.declaringClass == CrewActions::class.java) Log.i(TAG, "action ${m.name}${if (m.name == "setCloudModel") "" else args.orEmpty().joinToString(prefix = "(", postfix = ")")}")
    null
} as CrewActions

@Composable
private fun Show(sample: Sample, live: Boolean) {
    var state by remember { mutableStateOf(sample.state) }
    if (live) LaunchedEffect(Unit) {
        delay(1_500)
        val count = counter()
        repeat(150) { i -> delay(33); state = state.copy(job = state.job?.let { it.copy(writing = it.writing + if (i % 8 == 7) "\n    " else "x$i ") }) }
        Log.i(TAG, "recompositions after 150 pieces: " + count().entries.sortedByDescending { it.value }.joinToString { "${it.key}=${it.value}" })
    }
    CompositionLocalProvider(LocalOpening provides sample.opening) {
        ToliApp(state, actions, { FakeApp(it) }, { FakeCamera(it) }, { if (it == shotHash) fakeShot else null }, localModelMb = 2482, runningStep = sample.step)
    }
}

/** A job passing between two phones, to see the crew line move. */
@Composable
private fun Tour() {
    var at by remember { mutableStateOf("job_checks") }
    LaunchedEffect(Unit) { for (next in listOf("job_plan", "job_writing", "job_proving", "job_fixing", "job_kept", "card_two")) { delay(2_500); at = next; Log.i(TAG, "tour $next") } }
    ToliApp(Samples.all.getValue(at).state, actions, { FakeApp(it) }, shot = { fakeShot })
}

/** Counts how often each of Toli's composables runs. The compiler reports every run to this tracer. */
@OptIn(InternalComposeTracingApi::class)
private fun counter(): () -> Map<String, Int> {
    val seen = HashMap<String, Int>()
    androidx.compose.runtime.Composer.setTracer(object : CompositionTracer {
        override fun isTraceInProgress() = true
        override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) { if (info.startsWith("dev.toli.crew.ui")) info.substringBefore(" (").removePrefix("dev.toli.crew.ui.").let { seen[it] = (seen[it] ?: 0) + 1 } }
        override fun traceEventEnd() {}
    })
    return { seen.toMap() }
}

@Composable
private fun Lines(lines: List<String>) = ToliTheme {
    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(4.dp)) { lines.forEach { Text(it, style = Type.data, color = Color.White) } }
}

/** Stands in for the app being built. */
@Composable
private fun FakeApp(modifier: Modifier) = Column(modifier.background(Color(0xFFFAFAFA)).padding(20.dp), Arrangement.spacedBy(12.dp)) {
    Text("Hostel splitter", color = Color.Black, style = Type.title)
    listOf("Riya paid ₹3,000", "Aman owes ₹750", "Dev owes ₹750", "Sana owes ₹750").forEach { Text(it, color = Color(0xFF333333), style = Type.bodyText) }
}

@Composable
private fun FakeCamera(modifier: Modifier) = Column(modifier.background(Color(0xFF444444)), Arrangement.Center) { Text("camera preview", Modifier.padding(24.dp), color = Color.White) }

private val fakeShot by lazy {
    Bitmap.createBitmap(540, 1170, Bitmap.Config.ARGB_8888).apply {
        val c = Canvas(this); c.drawColor(0xFFFAFAFA.toInt())
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 52f; isFakeBoldText = true }
        c.drawText("Hostel splitter", 40f, 120f, p)
        p.textSize = 36f; p.isFakeBoldText = false
        listOf("Riya paid ₹3,000", "Aman owes ₹750", "Dev owes ₹750", "Sana owes ₹750").forEachIndexed { i, s -> c.drawText(s, 40f, 230f + i * 80, p) }
    }.asImageBitmap()
}
