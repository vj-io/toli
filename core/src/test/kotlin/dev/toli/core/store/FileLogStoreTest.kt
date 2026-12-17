package dev.toli.core.store

import dev.toli.core.job.JobEvent
import dev.toli.core.job.LogEntry
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class FileLogStoreTest {
    private val dir = Files.createTempDirectory("toli").toFile()
    private fun entry(seq: Int) = LogEntry("j1", seq, 1, 0, "aa", "", JobEvent.Stopped("reason $seq"))

    @Test fun `entries survive a new store and a half-written last line`() {
        FileLogStore(dir).append("j1", listOf(entry(0), entry(1)))
        File(dir, "jobs/j1.jsonl").appendText("{\"job\":\"j1\",\"seq\":2,\"te")
        val again = FileLogStore(dir)
        assertEquals(listOf(entry(0), entry(1)), again.read("j1"))
        again.append("j1", listOf(entry(2)))
        assertEquals(listOf(0, 1, 2), FileLogStore(dir).read("j1").map { it.seq })
    }

    @Test fun `a torn line is dropped even when append comes before read`() {
        FileLogStore(dir).append("j1", listOf(entry(0)))
        File(dir, "jobs/j1.jsonl").appendText("{\"job\"")
        FileLogStore(dir).append("j1", listOf(entry(1)))
        assertEquals(listOf(0, 1), FileLogStore(dir).read("j1").map { it.seq })
    }

    @Test fun `truncate keeps the head`() {
        val s = FileLogStore(dir).apply { append("j1", List(5, ::entry)) }
        s.truncate("j1", 3)
        assertEquals(listOf(0, 1, 2), s.read("j1").map { it.seq })
    }

    @Test fun `blobs are checked against their name and job ids cannot leave the folder`() {
        val s = FileLogStore(dir)
        val h = s.putBlob(byteArrayOf(1, 2, 3))
        assertEquals(3, s.blob(h)?.size)
        File(dir, "blobs/$h").writeBytes(byteArrayOf(9))
        assertNull(s.blob(h))
        assertNull(s.blob("../jobs/j1.jsonl"))
        assertFailsWith<IllegalArgumentException> { s.read("../../etc") }
    }
}
