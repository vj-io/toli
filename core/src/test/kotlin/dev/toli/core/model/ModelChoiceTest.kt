package dev.toli.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Real /proc/meminfo lines captured from the two test phones. */
private val ONEPLUS = "MemTotal:        7399716 kB\nMemAvailable:    2462428 kB\nSwapTotal:       7864316 kB\nSwapFree:        5715196 kB\n"
private val SAMSUNG = "MemTotal:        5583248 kB\nMemAvailable:    1903836 kB\nSwapTotal:       8388604 kB\nSwapFree:        6725000 kB\n"

class ModelChoiceTest {
    @Test fun `parses real meminfo`() {
        assertEquals(Mem(7399716, 2462428, 7864316, 5715196), parseMeminfo(ONEPLUS))
        assertEquals(Mem(0, 0, 0, 0), parseMeminfo("garbage\nMemTotal: x kB"))
    }

    @Test fun `8 GB phone with swap is asked to trial E4B, E2B meanwhile`() {
        val m = parseMeminfo(ONEPLUS)
        assertEquals(Pick(LocalModels.E2B, "Testing whether the larger model is fast enough here.", true), pickLocalModel(m))
    }

    @Test fun `trial result decides at the minimum speed`() {
        val m = parseMeminfo(ONEPLUS)
        assertEquals(LocalModels.E4B, pickLocalModel(m, MIN_E4B_DECODE_TPS).spec)
        assertEquals(LocalModels.E2B, pickLocalModel(m, MIN_E4B_DECODE_TPS - 0.01).spec)
        assertEquals(false, pickLocalModel(m, 1.0).trialE4b)
    }

    @Test fun `without 4 GB free swap there is no E4B trial`() {
        val m = parseMeminfo(ONEPLUS).copy(swapFreeKb = 4L * 1024 * 1024 - 1)
        assertEquals(Pick(LocalModels.E2B, "This phone has enough memory for the smaller model."), pickLocalModel(m, 99.0))
    }

    @Test fun `6 GB phone gets E2B even with swap and a fast trial`() {
        assertEquals(LocalModels.E2B, pickLocalModel(parseMeminfo(SAMSUNG), 99.0).spec)
        assertEquals(false, pickLocalModel(parseMeminfo(SAMSUNG)).trialE4b)
    }

    @Test fun `big phone gets E4B outright, tiny phone gets nothing and a plain reason`() {
        assertEquals(LocalModels.E4B, pickLocalModel(Mem(11_500_000, 5_000_000, 0, 0)).spec)
        val tiny = pickLocalModel(Mem(3_600_000, 1_000_000, 4_000_000, 4_000_000))
        assertNull(tiny.spec); assertTrue("too little memory" in tiny.why)
    }

    @Test fun `load is refused only when memory plus free swap cannot hold the file`() {
        val s = LocalModels.E2B
        val need = s.bytes / 1024
        assertNull(loadRefusal(Mem(0, need / 2, 0, need / 2 + 1), s))
        assertTrue(loadRefusal(Mem(0, need / 2, 0, need / 2 - 1), s)!!.startsWith("Not enough free memory"))
    }

    @Test fun `model table matches the brief`() {
        assertEquals(2481831936, LocalModels.E2B.bytes); assertEquals(3486040064, LocalModels.E4B.bytes)
        assertEquals(64, LocalModels.E2B.sha256.length); assertEquals(64, LocalModels.E4B.sha256.length)
    }
}
