package dev.toli.core.model

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertTrue

/** One real call. Runs only when TOLI_LIVE_URL is set, for example http://localhost:8791/v1 with TOLI_LIVE_MODEL=codex. */
class LiveModelTest {
    @Test fun `a real endpoint answers`() {
        val url = System.getenv("TOLI_LIVE_URL") ?: return
        val client = OpenAiClient(url, System.getenv("TOLI_LIVE_MODEL") ?: "codex", { System.getenv("TOLI_LIVE_KEY").orEmpty() }, debugBuild = true, stallMs = 240_000)
        val out = runBlocking { client.stream(ModelRequest("Answer with one word.", listOf(ModelMessage("user", "Capital of Karnataka?")))).toList() }
        println("LIVE " + out)
        assertTrue(out.filterIsInstance<ModelDelta.Text>().joinToString("") { it.text }.contains("engal", ignoreCase = true), out.toString())
        assertTrue(out.last() is ModelDelta.End)
    }
}
