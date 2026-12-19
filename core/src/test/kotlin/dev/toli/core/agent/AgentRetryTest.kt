package dev.toli.core.agent

import dev.toli.core.model.ModelClient
import dev.toli.core.model.ModelDelta
import dev.toli.core.model.ModelError
import dev.toli.core.model.ModelMessage
import dev.toli.core.model.ModelRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Phone session 5: the model on the phone failed one call ("Cannot auto-resize tensor kv_cache_v_20") and answered the next. */
class AgentRetryTest {
    /** Fails its first call with [error], then answers. */
    private class FailsOnce(override val local: Boolean, private val error: Exception) : ModelClient {
        override val name = "m"
        var calls = 0
        override fun stream(req: ModelRequest) = flow {
            if (calls++ == 0) { emit(ModelDelta.Text("{\"che")); throw error }
            emit(ModelDelta.Text("{}")); emit(ModelDelta.End())
        }
    }

    private val stopped = ModelError("The model on this phone stopped with an error.", retryable = true)
    private fun ask(model: ModelClient, json: Boolean = true) = runBlocking { Agent(model, Dispatchers.Unconfined) { _, _ -> }.ask(ModelRequest("s", listOf(ModelMessage("user", "q")), json = json)) }

    @Test fun `a JSON question to the model on the phone is asked once more after a failed call`() {
        val m = FailsOnce(local = true, stopped)
        assertEquals("{}", ask(m).text)
        assertEquals(2, m.calls)
    }

    @Test fun `only then`() {
        assertFailsWith<ModelError>("a cloud model: the engine retries") { ask(FailsOnce(local = false, stopped)) }
        assertFailsWith<ModelError>("plain text was shown as it grew") { ask(FailsOnce(local = true, stopped), json = false) }
        assertFailsWith<ModelError>("not retryable") { ask(FailsOnce(local = true, ModelError("The model is not downloaded on this phone yet.", retryable = false))) }
        var calls = 0
        assertFailsWith<ModelError>("one more time, not two") { ask(object : ModelClient by FailsOnce(true, stopped) { override fun stream(req: ModelRequest) = flow<ModelDelta> { calls++; throw stopped } }) }
        assertEquals(2, calls)
    }
}
