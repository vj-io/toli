package dev.toli.core.model

import dev.toli.core.agent.Prompts
import dev.toli.core.crew.Ask
import dev.toli.core.crew.CrewEngine
import dev.toli.core.crew.FakeDriver
import dev.toli.core.crew.FakeLink
import dev.toli.core.crew.FakeNet
import dev.toli.core.crew.MemoryStore
import dev.toli.core.crew.NodeStatus
import dev.toli.core.crew.REQUEST
import dev.toli.core.crew.ScriptModel
import dev.toli.core.crew.kind
import dev.toli.core.crew.script
import dev.toli.core.job.JobEvent
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest

class TwoModelsTest {
    @Test fun `fixes go to the main model, all else to the cheap one, and the name is the newest call's`() {
        val cheap = Scripted("cheap", listOf(ModelDelta.End()))
        val main = Scripted("main", listOf(ModelDelta.End()))
        val two = TwoModels(cheap, main) { it.system == "fix" }
        runBlocking { two.stream(ModelRequest("build", emptyList())).toList() }
        assertEquals(1 to 0, cheap.calls to main.calls)
        assertEquals("cheap", two.name)
        runBlocking { two.stream(ModelRequest("fix", emptyList())).toList() }
        assertEquals(1 to 1, cheap.calls to main.calls)
        assertEquals("main", two.name)
        assertEquals(false, two.local)
        assertEquals(false, TwoModels(object : ModelClient by cheap { override val local = true }, main) { false }.local) // one cloud model makes it cloud
    }

    /** The predicate is the one the app passes. The engine is the real one; only the link, store, screen and models are fakes. */
    @Test fun `in a whole job the cheap model writes the checks and the first version, the main model only the fix`() = runTest {
        val cheap = ScriptModel("cheap", answer = script("broken:total"))
        val main = ScriptModel("main", answer = script("broken:total"))
        val two = TwoModels(cheap, main) { it.system == Prompts.FIX }
        val store = MemoryStore()
        val engine = CrewEngine(
            "a", FakeLink(FakeNet(backgroundScope), "a"), store, FakeDriver(), { two }, { NodeStatus("a", "Phone a", "X1", 8_000, 4_000, 80, false, 0) },
            { currentTime }, CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job])), io = EmptyCoroutineContext,
        )
        engine.start()
        val job = engine.ask(REQUEST, "en")
        while (engine.state.value.jobs[job]?.over != true) { assertTrue(currentTime < 3_600_000, "the job never ended"); delay(20) }

        assertEquals(setOf(Ask.CHECKS, Ask.RECOMPUTE, Ask.BUILD), cheap.asked.map { it.kind }.toSet())
        assertTrue(main.asked.isNotEmpty() && main.asked.all { it.kind == Ask.FIX }, main.asked.map { it.kind }.toString())
        val events = store.read(job).map { it.event }
        assertEquals("cheap", events.filterIsInstance<JobEvent.ChecksReady>().single().model)
        assertEquals(listOf("cheap", "main"), events.filterIsInstance<JobEvent.Built>().map { it.model })
        assertTrue(events.last() is JobEvent.Done)
    }
}
