package dev.toli.crew.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A phone whose WebView lacks a wall refuses every job, so the sentence names what was found, what is needed and what to do. */
class SandboxTest {
    @Test fun anOldWebViewIsNamedWithItsVersionAndTheMinimum() {
        assertEquals(
            "Android System WebView on this phone is version 140.0.7339.207, and Toli needs 152 or newer. Update it in the Play Store.",
            Sandbox.problem("140.0.7339.207") { true },
        )
        assertEquals("Android System WebView is missing or turned off on this phone. Toli needs version 152 or newer from the Play Store.", Sandbox.problem(null) { true })
        assertEquals("Android System WebView 158.0.8127.92 on this phone lacks a part Toli needs. Update it in the Play Store.", Sandbox.problem("158.0.8127.92") { false })
        assertNull(Sandbox.problem("152.0.7000.1") { true })
        val was = Sandbox.minimum
        try {
            Sandbox.minimum = 10_000 // the hook the device tests use
            assertEquals("Android System WebView on this phone is version 158.0.8127.92, and Toli needs 10000 or newer. Update it in the Play Store.", Sandbox.problem("158.0.8127.92") { true })
        } finally { Sandbox.minimum = was }
    }
}
