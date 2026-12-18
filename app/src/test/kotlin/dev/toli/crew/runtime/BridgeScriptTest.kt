package dev.toli.crew.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class BridgeScriptTest {
    /**
     * Runs src/test/js/bridge-check.js on the page script under node: what it posts, that answers find their calls, and that every call settles,
     * also one the phone would not read. Skipped where node is not installed; the script also runs by hand.
     */
    @Test fun thePageScriptCarriesTheCallsAndEveryCallSettles() {
        val node = runCatching { ProcessBuilder("node", "src/test/js/bridge-check.js", "src/main/assets/toli/bridge.js").redirectErrorStream(true).start() }.getOrNull()
        assumeTrue("node is not installed", node != null)
        val out = node!!.inputStream.bufferedReader().readText()
        assertTrue("node did not finish", node.waitFor(30, TimeUnit.SECONDS))
        assertEquals(out, 0, node.exitValue())
        assertTrue(out, Regex("bridge.js: \\d+ checks passed").containsMatchIn(out))
    }
}
