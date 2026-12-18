package dev.toli.crew.model

import dev.toli.core.agent.Prompts
import dev.toli.core.model.ModelClient
import dev.toli.core.model.ModelDelta
import dev.toli.core.model.ModelRequest
import dev.toli.core.model.OpenAiClient
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** The wiring Brains uses: which saved model name answers which kind of call. */
class CloudModelsTest {
    private class Guarded(override val name: String) : ModelClient {
        val asked = ArrayList<String>()
        override val local = false
        override fun stream(req: ModelRequest) = flow { asked += req.system; emit(ModelDelta.End()) }
    }

    @Test fun theCheapModelWritesChecksAndFirstVersionsTheMainModelTheRest() {
        val guarded = mapOf("big" to Guarded("big"), "small" to Guarded("small"))
        val client = cloudModels(OpenAiClient("https://models.example/v1", "big", { "k" }), OpenAiClient("https://models.example/v1", "small", { "k" })) { guarded.getValue(it.name) }
        for (system in listOf(Prompts.CHECKS, Prompts.BUILD, Prompts.RECOMPUTE, Prompts.CHANGE, Prompts.FIX)) runBlocking { client.stream(ModelRequest(system, emptyList())).toList() }
        assertEquals(listOf(Prompts.CHECKS, Prompts.BUILD), guarded.getValue("small").asked)
        assertEquals(listOf(Prompts.RECOMPUTE, Prompts.CHANGE, Prompts.FIX), guarded.getValue("big").asked)
    }

    @Test fun withoutACheapModelTheMainOneAnswersEverything() {
        val big = Guarded("big")
        assertSame(big, cloudModels(OpenAiClient("https://models.example/v1", "big", { "k" }), null) { big })
    }
}
