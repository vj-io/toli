package dev.toli.core.crew

import dev.toli.core.crew.Role.LEAD
import dev.toli.core.crew.Role.PROVER
import dev.toli.core.crew.Role.STAGE
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Shadow mode in the engine: the score is shown on every phone and counted, and the roles stay today's. */
class ShadowTest {
    @Test fun `the score shows on every phone and the roles stay as assignRoles gives them`() = runTest {
        val rig = Rig(this)
        rig.phone("a", ScriptModel("cloud", answer = script()), 12_000); rig.phone("b", null, 8_000)
        rig.connectAll(); rig.settled("a", "b")
        rig.until("both phones show the score") { rig.phones.values.all { p -> p.state.shadow?.roles?.keys == setOf("a", "b") } }
        for (p in rig.phones.values) {
            assertEquals(mapOf("a" to listOf(LEAD), "b" to listOf(STAGE, PROVER)), p.state.phones.associate { it.node to it.roles })
            assertEquals(Role.entries.toSet(), p.state.shadow!!.fits.getValue("b").keys)
        }
    }

    @Test fun `a phone tells the crew its round trip to the Lead`() = runTest {
        val rig = Rig(this)
        rig.phone("a", ScriptModel("cloud", answer = script()), 12_000); val b = rig.phone("b", null, 8_000)
        rig.connectAll(); rig.settled("a", "b")
        b.link.peers.value = b.link.peers.value.mapValues { (node, l) -> if (node == "a") l.copy(rttMs = 42) else l }
        val a = rig.phones.getValue("a")
        rig.until("the Lead hears b's round trip") { a.state.phones.firstOrNull { it.node == "b" }?.status?.leadRttMs == 42 }
        assertNull(a.state.phones.first { it.node == "a" }.status!!.leadRttMs, "the Lead has no round trip to itself")
    }

    @Test fun `a disagreement is counted once, not at every heartbeat, and changes nothing`() = runTest {
        val rig = Rig(this)
        val a = rig.phone("a", ScriptModel("cloud", answer = script()), 12_000).apply { headroom = 0.85f } // warm, not hot: today's rule keeps it
        rig.phone("b", ScriptModel("cloud", answer = script()), 8_000).apply { headroom = 0f }
        rig.connectAll(); rig.settled("a", "b")
        rig.until("the score would give b the lead") { a.state.shadow?.roles?.get("b")?.contains(LEAD) == true }
        val count = a.state.shadowDiffers
        assertTrue(count >= 1)
        delay(60_000) // forty heartbeats
        assertEquals(count, a.state.shadowDiffers)
        assertEquals(listOf(LEAD), a.state.phones.first { it.node == "a" }.roles, "shadow mode decides nothing")
        assertNotNull(a.state.shadow!!.fits["a"])
    }
}
