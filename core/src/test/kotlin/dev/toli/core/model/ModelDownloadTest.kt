package dev.toli.core.model

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking

private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
private fun spec(url: String, data: ByteArray, hash: String = sha(data)) = ModelSpec("t", "m.bin", "$url/m.bin", data.size.toLong(), hash)
private fun tmp() = Files.createTempDirectory("dl").toFile().also { it.deleteOnExit() }
private fun events(d: ModelDownload) = runBlocking { d.run().toList() }

/** Serves [data] with HTTP range. [cut] decides, per request, how many body bytes to send before dropping the connection (null = all). */
private fun server(data: ByteArray, honourRange: Boolean = true, cut: (Int) -> Int? = { null }, gap: Long = 0): TestServer {
    var n = 0
    return TestServer { r ->
        val from = if (honourRange) r.headers["range"]?.removePrefix("bytes=")?.removeSuffix("-")?.toLong() ?: 0L else 0L
        val body = data.copyOfRange(from.toInt(), data.size)
        val send = cut(n++)?.coerceAtMost(body.size) ?: body.size
        val pieces = body.copyOfRange(0, send).toList().chunked(64 * 1024).map { it.toByteArray() }
        val h = mutableMapOf("Content-Length" to body.size.toString())
        if (from > 0) h["Content-Range"] = "bytes $from-${data.size - 1}/${data.size}"
        Resp(if (from > 0) 206 else 200, h, pieces, gap)
    }
}

class ModelDownloadTest {
    private val data = Random(7).nextBytes(3 * 1024 * 1024 + 123)

    @Test fun `plain download writes hash-checked file, removes part, reports progress`() {
        server(data).use { s ->
            val dir = tmp()
            val ev = events(ModelDownload(spec(s.url, data), dir))
            assertTrue(ev.last() is DownloadEvent.Done)
            assertTrue(ev.filterIsInstance<DownloadEvent.Progress>().size >= 2)
            assertTrue(File(dir, "m.bin").readBytes().contentEquals(data))
            assertFalse(File(dir, "m.bin.part").exists())
        }
    }

    @Test fun `resume after cuts at random offsets always ends with the exact file`() {
        for (seed in 1..12) {
            val rnd = Random(seed)
            server(data, cut = { i -> if (i < 6) rnd.nextInt(0, data.size) else null }).use { s ->
                val dir = tmp(); val sp = spec(s.url, data)
                var done = false; var tries = 0; var lastPart = 0L
                while (!done && tries++ < 20) {
                    try { done = events(ModelDownload(sp, dir)).last() is DownloadEvent.Done }
                    catch (e: ModelError) { assertTrue(e.retryable, "seed $seed: ${e.message}") }
                    val part = File(dir, "m.bin.part")
                    if (!done) { assertTrue(part.length() >= lastPart, "part must never shrink"); lastPart = part.length() }
                }
                assertTrue(done, "seed $seed never finished")
                assertTrue(File(dir, "m.bin").readBytes().contentEquals(data), "seed $seed: wrong bytes")
                // every resumed request asked for exactly what was already on disk, never from zero again
                val starts = s.requests.map { it.headers["range"]?.removePrefix("bytes=")?.removeSuffix("-")?.toLong() ?: 0L }
                assertEquals(0L, starts[0]); assertTrue(starts.size > 1, "seed $seed: the cut never happened")
                assertTrue(starts.zipWithNext().all { (a, b) -> b >= a }, "seed $seed: $starts")
            }
        }
    }

    @Test fun `wrong hash deletes the part and fails without retry advice`() {
        val bad = data.copyOf().also { it[100] = (it[100] + 1).toByte() }
        server(bad).use { s ->
            val dir = tmp()
            val e = assertFailsWith<ModelError> { events(ModelDownload(spec(s.url, data), dir)) }
            assertFalse(e.retryable); assertContains(e.message!!, "damaged")
            assertFalse(File(dir, "m.bin").exists()); assertFalse(File(dir, "m.bin.part").exists())
        }
    }

    @Test fun `wrong hash found after a resume is also caught`() {
        val bad = data.copyOf().also { it[10] = (it[10] + 1).toByte() } // first bytes differ, so the early part is bad
        server(bad, cut = { if (it == 0) 200_000 else null }).use { s ->
            val dir = tmp(); val sp = spec(s.url, data)
            assertFailsWith<ModelError> { events(ModelDownload(sp, dir)) }
            assertTrue(File(dir, "m.bin.part").exists())
            assertFailsWith<ModelError> { events(ModelDownload(sp, dir)) }
            assertFalse(File(dir, "m.bin").exists())
        }
    }

    @Test fun `not enough free space fails before any request`() {
        server(data).use { s ->
            val e = assertFailsWith<ModelError> { events(ModelDownload(spec(s.url, data), tmp(), freeSpace = { data.size - 1L })) }
            assertContains(e.message!!, "free space"); assertEquals(0, s.requests.size)
        }
    }

    @Test fun `disk fills mid-download, part is kept, and a later run completes`() {
        server(data).use { s ->
            val dir = tmp(); val sp = spec(s.url, data)
            var budget = 1_000_000
            val full: (File, Boolean) -> OutputStream = { f, append ->
                val real = java.io.FileOutputStream(f, append)
                object : OutputStream() {
                    override fun write(b: Int) = real.write(b)
                    override fun write(b: ByteArray, o: Int, l: Int) { if (l > budget) throw IOException("No space left on device"); budget -= l; real.write(b, o, l) }
                    override fun close() = real.close()
                }
            }
            val e = assertFailsWith<ModelError> { events(ModelDownload(sp, dir, openOut = full)) }
            assertContains(e.message!!, "storage"); assertTrue(e.retryable)
            val kept = File(dir, "m.bin.part").length()
            assertTrue(kept in 1..1_000_000, "kept $kept")
            assertTrue(events(ModelDownload(sp, dir)).last() is DownloadEvent.Done)
            assertTrue(File(dir, "m.bin").readBytes().contentEquals(data))
        }
    }

    @Test fun `server that ignores Range makes the resume start over correctly`() {
        server(data, honourRange = false, cut = { if (it == 0) 500_000 else null }).use { s ->
            val dir = tmp(); val sp = spec(s.url, data)
            assertFailsWith<ModelError> { events(ModelDownload(sp, dir)) }
            assertTrue(events(ModelDownload(sp, dir)).last() is DownloadEvent.Done)
            assertTrue(File(dir, "m.bin").readBytes().contentEquals(data))
        }
    }

    @Test fun `206 that starts at the wrong place is refused`() {
        TestServer { Resp(206, mapOf("Content-Range" to "bytes 5-${data.size - 1}/${data.size}", "Content-Length" to "10"), listOf(ByteArray(10))) }.use { s ->
            val dir = tmp(); File(dir, "m.bin.part").writeBytes(data.copyOf(1000))
            val e = assertFailsWith<ModelError> { events(ModelDownload(spec(s.url, data), dir)) }
            assertContains(e.message!!, "different file")
            assertEquals(1000L, File(dir, "m.bin.part").length())
        }
    }

    @Test fun `pause stops with the part kept, then resume completes`() {
        server(data, gap = 15).use { s ->
            val dir = tmp(); val sp = spec(s.url, data)
            val d = ModelDownload(sp, dir)
            val first = runBlocking { d.run().takeWhile { if (it is DownloadEvent.Progress) { d.pause() }; true }.toList() }
            assertTrue(first.last() is DownloadEvent.Paused, first.last().toString())
            val kept = File(dir, "m.bin.part").length()
            assertTrue(kept in 1 until data.size, "kept $kept")
            assertTrue(events(ModelDownload(sp, dir)).last() is DownloadEvent.Done)
            assertTrue(File(dir, "m.bin").readBytes().contentEquals(data))
            assertTrue(s.requests.last().headers["range"] == "bytes=$kept-")
        }
    }

    @Test fun `file already pushed with adb is accepted after the hash check, with no request`() {
        server(data).use { s ->
            val dir = tmp(); File(dir, "m.bin").writeBytes(data)
            val ev = events(ModelDownload(spec(s.url, data), dir))
            assertEquals(listOf(DownloadEvent.Done(File(dir, "m.bin"))), ev)
            assertEquals(0, s.requests.size)
            assertTrue(File(dir, "m.bin.ok").exists())
        }
    }

    @Test fun `pushed file with the right size but wrong bytes is replaced by a download`() {
        server(data).use { s ->
            val dir = tmp(); File(dir, "m.bin").writeBytes(ByteArray(data.size))
            assertTrue(events(ModelDownload(spec(s.url, data), dir)).last() is DownloadEvent.Done)
            assertTrue(File(dir, "m.bin").readBytes().contentEquals(data))
            assertEquals(1, s.requests.size)
        }
    }

    @Test fun `marker is dropped when the file changes size`() {
        server(data).use { s ->
            val dir = tmp(); val f = File(dir, "m.bin"); f.writeBytes(data)
            events(ModelDownload(spec(s.url, data), dir))
            f.appendBytes(byteArrayOf(1))                       // size changed after the marker was written
            assertTrue(events(ModelDownload(spec(s.url, data), dir)).last() is DownloadEvent.Done)
            assertEquals(1, s.requests.size)                    // had to download again
        }
    }

    @Test fun `address rule`() {
        assertFailsWith<IllegalArgumentException> { ModelDownload(ModelSpec("t", "m", "http://example.com/m", 1, "00"), tmp()) }
    }

    /** A phone that cannot download takes a file the person picked. It is checked like a download, then used without hashing it again. */
    @Test fun `an imported file gets the model's name only after the check`() {
        val dir = tmp(); val sp = spec("https://x.test", data)
        File(dir, "m.bin.part").writeBytes(data.copyOf(1000)) // a download that was started is not needed any more
        ModelDownload(sp, dir).import(data.inputStream())
        assertTrue(File(dir, "m.bin").readBytes().contentEquals(data))
        assertTrue(ModelDownload.verified(sp, dir))
        assertEquals(listOf("m.bin", "m.bin.ok"), dir.list()!!.sorted())
    }

    @Test fun `an imported file of another hash or size is deleted and nothing else changes`() {
        val dir = tmp()
        val pushed = File(dir, "m.bin").apply { writeBytes(data.copyOf(10)) } // a broken copy from adb, and a download to resume, stay as they were
        val part = File(dir, "m.bin.part").apply { writeBytes(data.copyOf(1000)) }
        val cases = listOf(
            "wrong hash" to (spec("https://x.test", data, "0".repeat(64)) to data),
            "one byte changed" to (spec("https://x.test", data) to data.copyOf().also { it[42] = (it[42] + 1).toByte() }),
            "too short" to (spec("https://x.test", data) to data.copyOf(data.size - 1)),
            "too long" to (spec("https://x.test", data) to data + byteArrayOf(1)),
        )
        for ((label, case) in cases) {
            val (sp, bytes) = case
            val e = assertFailsWith<ModelError>(label) { ModelDownload(sp, dir).import(bytes.inputStream()) }
            assertEquals("This is not the file m.bin: its size or checksum differs. Nothing was changed.", e.message, label)
            assertEquals(listOf("m.bin", "m.bin.part"), dir.list()!!.sorted(), label)
            assertEquals(10, pushed.length(), label); assertEquals(1000, part.length(), label)
            assertFalse(ModelDownload.verified(sp, dir), label)
        }
        val huge = object : java.io.InputStream() { // a 100 MB video picked by mistake is not copied whole
            var read = 0L
            override fun read() = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int) = if (read >= 100_000_000) -1 else len.also { read += it }
        }
        assertFailsWith<ModelError> { ModelDownload(spec("https://x.test", data), dir).import(huge) }
        assertTrue(huge.read <= data.size + (2 shl 20), "read ${huge.read}")
        assertEquals(listOf("m.bin", "m.bin.part"), dir.list()!!.sorted())
        val full = assertFailsWith<ModelError> { ModelDownload(spec("https://x.test", data), dir, freeSpace = { 0 }).import(data.inputStream()) }
        assertContains(full.message.orEmpty(), "Not enough free space")
        assertEquals(listOf("m.bin", "m.bin.part"), dir.list()!!.sorted())
    }
}
