package dev.toli.crew

import dev.toli.core.job.JobView
import dev.toli.core.job.extend
import dev.toli.core.store.FileLogStore
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The finished apps that come with the install open and verify with today's reader. */
class ExamplesTest {
    private val assets = File("src/main/assets")
    private fun seed(jobs: File) = seedExamples(jobs, File(jobs.parentFile, "work"), { dir -> assets.resolve(dir).list().orEmpty().toList() }) { assets.resolve(it).inputStream() }
    private fun tmp() = Files.createTempDirectory("toli").toFile()

    @Test fun `a new phone gets three finished apps whose logs verify and whose final version is proved`() {
        val root = tmp().also { seed(File(it, "crew")) }
        val store = FileLogStore(File(root, "crew"))
        assertEquals(3, store.jobs().size)
        for (id in store.jobs()) {
            val view = JobView(id).extend(store.read(id)).getOrThrow() // refuses a broken chain, a wrong job id, a Done without proof
            assertTrue("$id is done", view.done != null)
            assertTrue("$id is proven", view.isProven(view.current!!))
            assertTrue("$id has its page", view.bundle!!.files["index.html"]!!.isNotBlank())
            assertTrue("$id has a title", view.title.isNotBlank())
        }
    }

    @Test fun `a phone that already has a crew folder gets no examples`() {
        val root = tmp()
        val crew = File(root, "crew").apply { mkdirs() }
        seed(crew)
        assertEquals(emptyList<String>(), crew.list().orEmpty().toList())
        assertFalse(File(root, "work").exists())
        assertNotNull(assets.resolve("examples/jobs").list())
    }

    @Test fun `the screenshots the examples name are known, so no peer is asked for them`() {
        val texts = assets.resolve("examples/jobs").listFiles().orEmpty().map { it.readText() }
        val named = Regex("\"shot\":\"([0-9a-f]{64})\"").findAll(texts.joinToString()).map { it.groupValues[1] }.toSet()
        assertEquals("the logs name 11 different pictures", 11, named.size)
        assertEquals(named, shippedShots(texts))
        assertTrue("none of them ships", named.none { assets.resolve("examples/blobs/$it").exists() })
    }
}
