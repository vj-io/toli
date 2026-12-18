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
import java.io.File
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest

class TwoModelsTest {
    private fun ask(system: String, borrowed: Boolean = false) = ModelRequest(system, emptyList(), borrowed = borrowed)

    @Test fun `the cheap model gets the checks and the first version, the main model all else and calls lent to other phones`() {
        val cheap = Scripted("cheap", listOf(ModelDelta.End()))
        val main = Scripted("main", listOf(ModelDelta.End()))
        val two = TwoModels.forCrew(cheap, main)
        val asks = listOf(ask(Prompts.CHECKS), ask(Prompts.BUILD), ask(Prompts.RECOMPUTE), ask(Prompts.CHANGE), ask(Prompts.FIX), ask(Prompts.BUILD, borrowed = true))
        val served = asks.map { req -> val before = main.calls; runBlocking { two.stream(req).toList() }; if (main.calls > before) "main" else "cheap" }
        assertEquals(listOf("cheap", "cheap", "main", "main", "main", "main"), served)
        assertEquals(listOf("cheap", "cheap", "main", "main", "main", "main"), asks.map { OneTask(two).apply { runBlocking { stream(it).toList() } }.name })
        assertEquals("main", two.name) // what the phone shows as its model
        assertEquals("cheap", JobSpend(File.createTempFile("costs", ".json").apply { deleteOnExit() }).meter(two) { null }.nameFor(ask(Prompts.CHECKS)), "the app's meter passes the pick through")
        assertEquals(false, two.local)
        assertEquals(false, TwoModels.forCrew(object : ModelClient by cheap { override val local = true }, main).local) // one cloud model makes it cloud
    }

    /** Each piece of work has its own view of the client, so another call that starts in between cannot lend it its model's name. */
    @Test fun `two calls at once on different models each keep their own model's name`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val cheap = object : ModelClient {
            override val name = "cheap"
            override val local = false
            override fun stream(req: ModelRequest) = flow { gate.await(); emit(ModelDelta.End()) }
        }
        val two = TwoModels.forCrew(cheap, Scripted("main", listOf(ModelDelta.End())))
        val checks = OneTask(two)
        val fix = OneTask(two)
        val slow = launch(start = CoroutineStart.UNDISPATCHED) { checks.stream(ask(Prompts.CHECKS)).toList() }
        fix.stream(ask(Prompts.FIX)).toList()
        assertEquals("cheap", checks.name) // while it still runs
        gate.complete(Unit)
        slow.join()
        assertEquals("cheap" to "main", checks.name to fix.name)
    }

    /** Phone b has no model, so its checks and second opinions are thought on phone a's: those calls go to the main model. */
    @Test fun `thinking lent to another phone goes to the main model`() = runTest {
        val cheap = ScriptModel("cheap", answer = script())
        val main = ScriptModel("main", answer = script())
        val net = FakeNet(backgroundScope)
        fun phone(id: String, model: ModelClient?, ram: Int) = CrewEngine(
            id, FakeLink(net, id), MemoryStore(), FakeDriver(), { model }, { NodeStatus(id, "Phone $id", "X1", ram, ram / 2, 80, false, 0) },
            { currentTime }, CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job])), io = EmptyCoroutineContext,
        ).also { it.start() }
        val a = phone("a", TwoModels.forCrew(cheap, main), 12_000)
        val b = phone("b", null, 8_000)
        net.connect("a", "b")
        while (listOf(a, b).any { it.state.value.lead != "a" } || a.state.value.phones.size != 2 || a.state.value.phones.any { it.status == null }) delay(20)
        val job = a.ask(REQUEST, "en")
        while (a.state.value.jobs[job]?.over != true) { assertTrue(currentTime < 3_600_000, "the job never ended"); delay(20) }

        val checks = a.state.value.jobs.getValue(job).log.map { it.event }.filterIsInstance<JobEvent.ChecksReady>().single()
        assertEquals("b" to "main", checks.by to checks.model, "written on b with a's main model, and named after it")
        assertEquals(setOf(Ask.BUILD), cheap.asked.map { it.kind }.toSet(), "only phone a's own first version")
        assertEquals(setOf(Ask.CHECKS, Ask.RECOMPUTE), main.asked.map { it.kind }.toSet())
    }

    /** The split is the one the app uses. The engine is the real one; only the link, store, screen and models are fakes. */
    @Test fun `in a whole job the cheap model writes the checks and the first version, the main model the second opinion and the fix`() = runTest {
        val cheap = ScriptModel("cheap", answer = script("broken:total"))
        val main = ScriptModel("main", answer = script("broken:total"))
        val two = TwoModels.forCrew(cheap, main)
        val store = MemoryStore()
        val engine = CrewEngine(
            "a", FakeLink(FakeNet(backgroundScope), "a"), store, FakeDriver(), { two }, { NodeStatus("a", "Phone a", "X1", 8_000, 4_000, 80, false, 0) },
            { currentTime }, CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job])), io = EmptyCoroutineContext,
        )
        engine.start()
        val job = engine.ask(REQUEST, "en")
        while (engine.state.value.jobs[job]?.over != true) { assertTrue(currentTime < 3_600_000, "the job never ended"); delay(20) }

        assertEquals(setOf(Ask.CHECKS, Ask.BUILD), cheap.asked.map { it.kind }.toSet())
        assertEquals(setOf(Ask.RECOMPUTE, Ask.FIX), main.asked.map { it.kind }.toSet())
        val events = store.read(job).map { it.event }
        assertEquals("cheap", events.filterIsInstance<JobEvent.ChecksReady>().single().model)
        assertEquals("cheap", events.filterIsInstance<JobEvent.Planned>().single().model) // named while the first version was still being written
        assertEquals(listOf("cheap", "main"), events.filterIsInstance<JobEvent.Built>().map { it.model })
        assertTrue(events.last() is JobEvent.Done)
    }
}
