package dev.toli.crew.model

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.toli.core.model.ModelDelta
import dev.toli.core.model.ModelMessage
import dev.toli.core.model.ModelRequest
import dev.toli.core.model.OpenAiClient
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith

/** One real call from this phone. Runs only with `-e toliUrl http://localhost:8791/v1`. */
@RunWith(AndroidJUnit4::class)
class LiveEndpointTest {
    @Test fun aRealEndpointAnswersFromThisPhone() {
        val args = InstrumentationRegistry.getArguments()
        val url = args.getString("toliUrl")
        assumeNotNull(url)
        val client = OpenAiClient(url!!, args.getString("toliModel") ?: "codex", { "none" }, debugBuild = true, stallMs = 240_000)
        val out = runBlocking { client.stream(ModelRequest("Answer with one word.", listOf(ModelMessage("user", "Capital of Karnataka?")))).toList() }
        Log.i("ToliTest", "LIVE $out")
        assertTrue("$out", out.filterIsInstance<ModelDelta.Text>().joinToString("") { it.text }.contains("engal", ignoreCase = true))
    }
}
