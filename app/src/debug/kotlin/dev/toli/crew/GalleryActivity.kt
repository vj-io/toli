package dev.toli.crew

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import dev.toli.core.job.CheckResult
import dev.toli.crew.ui.CrewActions
import dev.toli.crew.ui.Ink
import dev.toli.crew.ui.JobUi
import dev.toli.crew.ui.LocalOpening
import dev.toli.crew.ui.LocalStill
import dev.toli.crew.ui.ToliApp
import dev.toli.crew.ui.ToliTheme
import dev.toli.crew.ui.Type
import dev.toli.crew.ui.desk
import kotlinx.coroutines.delay
import java.lang.reflect.Proxy
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

private const val TAG = "Gallery"

/** How the next screen is drawn. Applies to this activity only, so no system setting is touched. */
private data class Look(val lang: String? = null, val font: Float = 0f, val widthDp: Int = 0)

/**
 * Debug only. Shows any screen with sample state:
 *   am start -n dev.toli.crew/.GalleryActivity --es screen job_fixing --es lang hi
 * Other extras: --ef font 1.5, --ei width 360 (in dp), --ez land true, --ez still true (no movement),
 * --ez live true (code arrives in small pieces, and recompositions are counted in logcat).
 * Screens: the keys of Samples.all, "tour" (a whole job, with its movement), "flips" (checks turning over without end), "icon" and "list".
 */
class GalleryActivity : ComponentActivity() {
    var screen by mutableStateOf("list")

    override fun attachBaseContext(base: Context) {
        val c = Configuration()
        val locale = look.lang?.let(Locale::forLanguageTag) ?: Resources.getSystem().configuration.locales[0]
        c.setLocale(locale); Locale.setDefault(locale)
        if (look.font > 0) c.fontScale = look.font
        if (look.widthDp > 0) c.densityDpi = base.resources.displayMetrics.run { minOf(widthPixels, heightPixels) } * 160 / look.widthDp
        super.attachBaseContext(base.createConfigurationContext(c))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.light(0, 0), SystemBarStyle.light(0, 0))
        val want = Look(intent.getStringExtra("lang"), intent.getFloatExtra("font", 0f), intent.getIntExtra("width", 0))
        if (want != look) { look = want; super.onCreate(null); recreate(); return }
        super.onCreate(savedInstanceState)
        requestedOrientation = if (intent.getBooleanExtra("land", false)) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        screen = intent.getStringExtra("screen") ?: "list"
        setContent {
            CompositionLocalProvider(LocalStill provides intent.getBooleanExtra("still", false)) {
                key(screen) {
                    when (screen) {
                        "list" -> Lines(Samples.all.keys.toList())
                        "tour" -> Tour()
                        "flips" -> Flips()
                        "icon" -> Icons()
                        else -> Samples.all[screen]?.let { Show(it, intent.getBooleanExtra("live", false)) } ?: Lines(listOf("No screen \"$screen\""))
                    }
                }
            }
        }
        Log.i(TAG, "showing $screen")
    }

    companion object {
        private var look = Look()
        /** Every action the screens asked for, as "name(arguments)". Read by the tests. */
        val calls = CopyOnWriteArrayList<String>()
    }
}

/** One entry of [GalleryActivity.calls], as "name(arguments)"; the token of GitHub is left out. */
internal fun recorded(name: String, args: Array<Any?>?) = if (name == "githubToken") name else name + args.orEmpty().joinToString(prefix = "(", postfix = ")")

/** Writes down what the screens ask for instead of doing it. */
fun actions(onReplay: (Int?) -> Unit = {}) = Proxy.newProxyInstance(CrewActions::class.java.classLoader, arrayOf(CrewActions::class.java)) { self, m, args ->
    if (m.declaringClass != CrewActions::class.java) return@newProxyInstance when (m.name) { "hashCode" -> System.identityHashCode(self); "equals" -> self === args?.get(0); else -> "actions" }
    val call = recorded(m.name, args)
    GalleryActivity.calls += call
    // The key of a cloud model and the token of GitHub must not reach the log, not even from a gallery.
    Log.i(TAG, "action " + if (m.name == "setCloudModel" || m.name == "githubToken") m.name else call)
    if (m.name == "replay") onReplay(args?.get(0) as Int?)
    null
} as CrewActions

@Composable
private fun Show(sample: Sample, live: Boolean) {
    var state by remember { mutableStateOf(sample.state) }
    val now = sample.state.job
    val actions = remember { actions { step -> if (now != null) state = state.copy(job = asOf(now.copy(replay = null), step)) } }
    if (live) LaunchedEffect(Unit) {
        delay(1_500)
        val count = counter()
        repeat(150) { i -> delay(33); state = state.copy(job = state.job?.let { it.copy(writing = it.writing + if (i % 8 == 7) "\n    " else "x$i ") }) }
        Log.i(TAG, "recompositions after 150 pieces: " + count().entries.sortedByDescending { it.value }.joinToString { "${it.key}=${it.value}" })
    }
    CompositionLocalProvider(LocalOpening provides sample.opening) {
        ToliApp(state, actions, { FakeApp(it) }, { pictures[it] }, { FakeCamera(it) }, localModelMb = 2482, runningStep = sample.step)
    }
}

/** A whole job passing between two phones, check by check, to see everything that moves. */
@Composable
private fun Tour() {
    var state by remember { mutableStateOf(Samples.all.getValue("home").state) }
    var step by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) {
        fun show(name: String) { state = Samples.all.getValue(name).state; Log.i(TAG, "tour $name") }
        delay(2_000); show("job_checks"); delay(2_000); show("job_plan"); delay(1_500); show("job_writing"); delay(2_000)
        val proving = Samples.all.getValue("job_proving").state
        prove(proving.job!!, 2) { job, s -> state = proving.copy(job = job); step = s }
        step = null
        for (next in listOf("job_fixing", "job_kept", "card_two")) { show(next); delay(2_500) }
    }
    ToliApp(state, remember { actions() }, { FakeApp(it) }, { pictures[it] }, runningStep = step)
}

/** Runs the checks of [job] one after another. Check number [fail] fails. */
private suspend fun prove(job: JobUi, fail: Int, onChange: (JobUi, Int?) -> Unit) {
    var rows = job.checks.map { it.copy(running = false, result = null) }
    for (i in rows.indices) {
        rows = rows.mapIndexed { n, r -> r.copy(running = n == i) }
        rows[i].check.steps.indices.forEach { onChange(job.copy(checks = rows), it); delay(250) }
        val result = if (i == fail) CheckResult(rows[i].check.id, false, 3, "750", "700", shot = brokenShot) else CheckResult(rows[i].check.id, true, shot = shotHash)
        rows = rows.mapIndexed { n, r -> if (n == i) r.copy(running = false, result = result, by = "OnePlus 10T") else r }
        onChange(job.copy(checks = rows), null)
    }
    delay(600)
}

@Composable
private fun Flips() {
    val proving = Samples.all.getValue("job_proving").state
    var state by remember { mutableStateOf(proving) }
    var step by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) { while (true) prove(proving.job!!, 2) { job, s -> state = proving.copy(job = job); step = s } }
    ToliApp(state, remember { actions() }, { FakeApp(it) }, { pictures[it] }, runningStep = step)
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
    Column(Modifier.fillMaxSize().desk().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(4.dp)) { lines.forEach { Text(it, style = Type.label) } }
}

/** The launcher icon under a round mask, and its one-colour layer as a themed launcher would tint it. */
@Composable
private fun Icons() = ToliTheme {
    Row(Modifier.fillMaxSize().desk().safeDrawingPadding().padding(24.dp), Arrangement.spacedBy(24.dp)) {
        listOf(R.drawable.ic_launcher_foreground to null, R.drawable.ic_launcher_monochrome to Color(0xFF2B4A7F)).forEach { (layer, tint) ->
            // A launcher shows the middle 72 of the 108 units.
            androidx.compose.foundation.layout.Box(Modifier.size(120.dp).clip(CircleShape).background(if (tint == null) Ink.ink else Color(0xFFD6E3FF))) {
                Image(painterResource(layer), null, Modifier.size(120.dp).scale(1.5f), colorFilter = tint?.let { ColorFilter.tint(it) })
            }
        }
    }
}

/** Stands in for the app being built. */
@Composable
private fun FakeApp(modifier: Modifier) = Column(modifier.background(Color(0xFFE9F1FF)).padding(20.dp), Arrangement.spacedBy(12.dp)) {
    Text("Hostel splitter", color = Color.Black, style = Type.title)
    listOf("Riya paid ₹3,000", "Aman owes ₹750", "Dev owes ₹750", "Sana owes ₹750").forEach { Text(it, color = Color(0xFF333333), style = Type.body) }
}

@Composable
private fun FakeCamera(modifier: Modifier) = Column(modifier.background(Color(0xFF444444)), Arrangement.Center) { Text("camera preview", Modifier.padding(24.dp), color = Color.White) }

private fun picture(share: String) = Bitmap.createBitmap(540, 760, Bitmap.Config.ARGB_8888).apply {
    val c = Canvas(this); c.drawColor(0xFFE9F1FF.toInt())
    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 52f; isFakeBoldText = true }
    c.drawText("Hostel splitter", 40f, 120f, p)
    p.textSize = 36f; p.isFakeBoldText = false
    listOf("Riya paid ₹3,000", "Aman owes $share", "Dev owes $share", "Sana owes $share").forEachIndexed { i, s -> c.drawText(s, 40f, 230f + i * 80, p) }
    p.textAlign = Paint.Align.RIGHT; c.drawText("room 12", 520f, 120f, p)
}.asImageBitmap()

private val pictures by lazy { mapOf(shotHash to picture("₹750"), brokenShot to picture("₹700")) }
