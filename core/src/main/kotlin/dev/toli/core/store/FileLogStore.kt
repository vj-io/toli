package dev.toli.core.store

import dev.toli.core.ToliJson
import dev.toli.core.job.LogEntry
import dev.toli.core.job.LogStore
import dev.toli.core.sha256
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * One JSON line per entry, synced to storage before [append] returns. A line that a crash cut short has no newline;
 * it is dropped the next time the file is opened, because its step was never reported as recorded.
 */
class FileLogStore(root: File) : LogStore {
    private val jobsDir = File(root, "jobs").apply { mkdirs() }
    private val blobDir = File(root, "blobs").apply { mkdirs() }
    private val lock = Any()

    private fun file(job: String): File {
        require(SAFE.matches(job)) { "Bad job id" }
        return File(jobsDir, "$job.jsonl")
    }

    override fun jobs(): List<String> = synchronized(lock) {
        jobsDir.listFiles { f -> f.name.endsWith(".jsonl") }.orEmpty()
            .sortedByDescending { it.lastModified() }.map { it.name.removeSuffix(".jsonl") }
    }

    override fun read(job: String): List<LogEntry> = synchronized(lock) {
        val f = file(job)
        if (!f.exists()) return emptyList()
        dropTornTail(f)
        f.useLines { lines -> lines.filter { it.isNotEmpty() }.map { ToliJson.decodeFromString(LogEntry.serializer(), it) }.toList() }
    }

    override fun append(job: String, entries: List<LogEntry>): Unit = synchronized(lock) {
        if (entries.isEmpty()) return
        val f = file(job)
        if (f.exists()) dropTornTail(f)
        FileOutputStream(f, true).use { out ->
            out.write(entries.joinToString("") { ToliJson.encodeToString(LogEntry.serializer(), it) + "\n" }.encodeToByteArray())
            out.fd.sync()
        }
    }

    override fun truncate(job: String, fromSeq: Int): Unit = synchronized(lock) {
        val kept = read(job).filter { it.seq < fromSeq }
        replace(file(job), kept.joinToString("") { ToliJson.encodeToString(LogEntry.serializer(), it) + "\n" }.encodeToByteArray())
    }

    override fun delete(job: String): Unit = synchronized(lock) { file(job).delete() }

    // ponytail: blobs are only removed by clearing app storage. Screenshots are small; add a sweep if a phone ever holds thousands of jobs.
    override fun putBlob(bytes: ByteArray): String {
        val hash = sha256(bytes)
        val f = File(blobDir, hash)
        if (!f.exists()) synchronized(lock) { replace(f, bytes) }
        return hash
    }

    override fun blob(hash: String): ByteArray? =
        if (HASH.matches(hash)) File(blobDir, hash).takeIf { it.exists() }?.readBytes()?.takeIf { sha256(it) == hash } else null

    private fun dropTornTail(f: File) = RandomAccessFile(f, "rw").use { r ->
        var end = r.length()
        if (end == 0L) return@use
        r.seek(end - 1)
        if (r.read() == NEWLINE) return@use
        while (end > 0) { r.seek(end - 1); if (r.read() == NEWLINE) break; end-- }
        r.setLength(end)
    }

    private fun replace(target: File, bytes: ByteArray) {
        val tmp = File.createTempFile("new", ".tmp", target.parentFile)
        FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
        Files.move(tmp.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    }

    private companion object {
        const val NEWLINE = '\n'.code
        val SAFE = Regex("[A-Za-z0-9_-]{1,64}")
        val HASH = Regex("[0-9a-f]{64}")
    }
}
