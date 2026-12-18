package dev.toli.crew.runtime

import dev.toli.core.job.AppBundle
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private fun unzip(bytes: ByteArray): Map<String, String> {
    val out = linkedMapOf<String, String>()
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        while (true) { val e = zip.nextEntry ?: break; out[e.name] = zip.readBytes().decodeToString() }
    }
    return out
}

class ExportZipTest {
    private val bundle = AppBundle(mapOf("index.html" to "<p>नमस्ते ₹750</p>", "app.js" to "const a = 1;\n", "toli.css" to "body{}"))

    @Test fun everyFileAtTheRootAndTheChecks() {
        val got = unzip(exportZip(bundle, """{"checks":[]}"""))
        assertEquals(bundle.files + ("checks.json" to """{"checks":[]}"""), got)
        assertTrue(got.keys.none { '/' in it })
    }

    @Test fun aFileNamedChecksJsonDoesNotMakeTwoEntries() {
        val zip = exportZip(AppBundle(mapOf("index.html" to "x", "checks.json" to "mine")), "ours")
        var n = 0
        ZipInputStream(ByteArrayInputStream(zip)).use { while (it.nextEntry != null) n++ }
        assertEquals(2, n)
        assertEquals("ours", unzip(zip).getValue("checks.json"))
    }
}
