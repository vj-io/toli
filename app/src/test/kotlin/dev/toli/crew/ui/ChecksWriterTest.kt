package dev.toli.crew.ui

import dev.toli.core.crew.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The board names the phone that really writes the checks: the Lead writes them when the Prover's own model fails (phone session 5). */
class ChecksWriterTest {
    private fun phone(node: String, name: String, self: Boolean, vararg roles: Role) = PhoneUi(node, name, self, roles.toList(), null, null, null, 0, "")
    private fun crew(phones: List<PhoneUi>, working: List<String>) = Crew(phones, "lead", true, BrainUi.Ready("codex", local = false), false, working, null, false)

    private val onLead = listOf(phone("lead", "Galaxy A17", true, Role.LEAD), phone("prover", "OnePlus 10T 5G", false, Role.PROVER))
    private val onProver = listOf(phone("lead", "Galaxy A17", false, Role.LEAD), phone("prover", "OnePlus 10T 5G", true, Role.PROVER))

    @Test fun theProverWritesThem() {
        assertEquals("OnePlus 10T 5G", checksWriter(crew(onLead, listOf("prover"))))
        assertNull(checksWriter(crew(onProver, listOf("prover"))))
    }

    @Test fun theLeadTookThemOver() {
        assertNull("the Lead's own board says it writes them", checksWriter(crew(onLead, listOf("lead"))))
        assertEquals("Galaxy A17", checksWriter(crew(onProver, listOf("lead"))))
    }
}
