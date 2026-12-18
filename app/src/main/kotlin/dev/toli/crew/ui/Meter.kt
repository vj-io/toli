package dev.toli.crew.ui

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import dev.toli.core.crew.NodeStatus
import dev.toli.core.model.ModelClient
import dev.toli.crew.R
import dev.toli.crew.model.LocalStats
import kotlin.math.roundToInt

/** Where this phone's model runs. */
enum class Runs { CPU, GPU, CLOUD }

/** What the phone meter shows. Null: not measured, so not shown. */
@Immutable
data class MeterUi(
    val batteryPct: Int? = null, val charging: Boolean = false, val thermal: Int? = null, val batteryTempC: Float? = null,
    val appMb: Long? = null, val runs: Runs? = null, val tokensPerSecond: Double? = null,
)

/** [status] is what this phone last told the crew. [stats] only come from a model on this phone. */
fun meterOf(status: NodeStatus?, batteryTempC: Float?, rssKb: Long?, model: ModelClient?, stats: LocalStats?): MeterUi {
    val runs = when {
        model == null -> null
        !model.local -> Runs.CLOUD
        stats?.loaded == true -> if (stats.backend == "gpu") Runs.GPU else Runs.CPU
        else -> null // before a load LocalStats says "cpu" by default, which is no measurement
    }
    return MeterUi(
        status?.batteryPct?.takeIf { it >= 0 }, status?.charging == true, status?.thermal, batteryTempC, rssKb?.takeIf { it > 0 }?.let { it / 1024 },
        runs, stats?.decodeTps?.takeIf { runs == Runs.CPU || runs == Runs.GPU },
    )
}

/** This phone's battery, heat, memory and model in one small line, for whoever watches the job. A long press runs [onLongPress] (debug builds pass one). */
@Composable
fun PhoneMeter(m: MeterUi?, modifier: Modifier = Modifier, onLongPress: (() -> Unit)? = null) {
    if (m == null) return
    val parts = buildList {
        m.batteryPct?.let { add(stringResource(if (m.charging) R.string.battery_charging else R.string.battery, it)) }
        m.thermal?.let { t -> stringResource(heatWord(t)).let { heat -> add(m.batteryTempC?.let { stringResource(R.string.heat_with_temp, heat, it.toInt()) } ?: heat) } }
        m.appMb?.let { add(stringResource(R.string.meter_memory, it)) }
        m.runs?.let { add(stringResource(when (it) { Runs.CPU -> R.string.meter_cpu; Runs.GPU -> R.string.meter_gpu; Runs.CLOUD -> R.string.meter_cloud })) }
        m.tokensPerSecond?.let { add(stringResource(R.string.meter_speed, number((it * 10).roundToInt() / 10.0))) }
    }
    if (parts.isEmpty()) return
    val press = onLongPress?.let { Modifier.pointerInput(it) { detectTapGestures(onLongPress = { _ -> it() }) } } ?: Modifier
    Say(parts.joinToString(" · "), Type.small, modifier.fillMaxWidth().then(press), maxLines = 2)
}
