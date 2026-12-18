package dev.toli.core.model

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch

sealed interface DownloadEvent {
    data class Progress(val done: Long, val total: Long) : DownloadEvent
    data object Paused : DownloadEvent
    data class Done(val file: File) : DownloadEvent
}

/**
 * Downloads [spec] into [dir] as `<name>.part`, resuming with HTTP range, hashing while it writes, and renaming to `<name>` only
 * after size and SHA-256 match. A file already in [dir] under the final name (pushed with adb) is hashed once and accepted if it
 * matches; a marker file remembers that so later starts do not hash 2 GB again. Errors keep the partial file so a retry resumes.
 */
class ModelDownload(
    private val spec: ModelSpec,
    private val dir: File,
    private val freeSpace: (File) -> Long = { it.usableSpace },
    private val openOut: (File, Boolean) -> OutputStream = { f, append -> FileOutputStream(f, append) },
    private val stallMs: Int = 30_000,
) {
    val file = File(dir, spec.fileName)
    private val part = File(dir, spec.fileName + ".part")
    private val mark = File(dir, spec.fileName + ".ok")
    private val active = AtomicReference<HttpURLConnection?>()
    @Volatile private var paused = false

    init {
        val u = URI(spec.url)
        require(u.scheme == "https" || u.scheme == "http" && (u.host == "127.0.0.1" || u.host == "localhost")) { "model address must be https" }
    }

    /** Stops the running [run] after the current read. The partial file stays; call [run] again to resume. */
    fun pause() { paused = true; active.get()?.disconnect() }

    fun run(): Flow<DownloadEvent> = channelFlow {
        val worker = launch(Dispatchers.IO) { download { send(it) } }
        try { worker.join() } finally { active.get()?.disconnect() }
    }

    private suspend fun download(emit: suspend (DownloadEvent) -> Unit) {
        paused = false
        dir.mkdirs()
        if (file.exists()) {
            if (file.length() == spec.bytes && (markValid() || sha256(file) == spec.sha256)) {
                mark.writeText(stamp(file)); emit(DownloadEvent.Done(file)); return
            }
            file.delete(); mark.delete()
        }
        var have = part.length()
        if (have > spec.bytes) { part.delete(); have = 0 }
        val digest = MessageDigest.getInstance("SHA-256")
        if (have > 0) hashInto(digest, part)
        val need = spec.bytes - have + RESERVE
        if (freeSpace(dir) < need) {
            throw ModelError("Not enough free space for the model: about ${(need + (1 shl 29)) shr 30} GB is needed.", retryable = false)
        }
        if (have < spec.bytes) {
            var conn = connect(have)
            if (conn.responseCode == 416 || conn.responseCode == 200 && have > 0) { // server ignored or refused the range: start over
                conn.disconnect(); part.delete(); digest.reset(); have = 0; conn = connect(0)
            }
            have = transfer(conn, have, digest, emit)
            if (paused) { emit(DownloadEvent.Paused); return }
            if (have < spec.bytes) throw ModelError("The connection was lost. Progress is kept; try again to resume.", retryable = true)
        }
        if (part.length() != spec.bytes || digest.digest().hex() != spec.sha256) {
            part.delete()
            throw ModelError("The downloaded model is damaged (size or checksum differs). It was deleted; download it again.", retryable = false)
        }
        check(part.renameTo(file)) { "cannot move the model into place" }
        mark.writeText(stamp(file))
        emit(DownloadEvent.Done(file))
    }

    /**
     * Copies a model file the person picked into place instead of downloading it, for a phone that cannot download or take an adb copy.
     * It is checked like a download before it gets the model's name: a file of another size or SHA-256 is deleted and nothing else changes.
     */
    fun import(input: InputStream) {
        dir.mkdirs()
        val need = spec.bytes + RESERVE
        if (freeSpace(dir) < need) throw ModelError("Not enough free space for the model: about ${(need + (1 shl 29)) shr 30} GB is needed.", retryable = false)
        val copy = File(dir, spec.fileName + ".import")
        try {
            openOut(copy, false).use { out ->
                val buf = ByteArray(1 shl 20)
                var n = 0L
                while (n <= spec.bytes) { val r = input.read(buf); if (r < 0) break; out.write(buf, 0, r); n += r } // a far larger file is not copied whole
            }
            if (copy.length() != spec.bytes || sha256(copy) != spec.sha256) {
                throw ModelError("This is not the file ${spec.fileName}: its size or checksum differs. Nothing was changed.", retryable = false)
            }
            check(copy.renameTo(file)) { "cannot move the model into place" }
            mark.writeText(stamp(file))
            part.delete()
        } finally {
            copy.delete()
        }
    }

    private fun connect(from: Long): HttpURLConnection {
        val c = URL(spec.url).openConnection() as HttpURLConnection
        active.set(c)
        try {
            c.connectTimeout = 15_000
            c.readTimeout = stallMs
            if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
            val code = c.responseCode
            when {
                code == 200 || code == 206 || code == 416 -> {}
                code == 401 || code == 403 -> throw ModelError("The download address refused access.", retryable = false)
                code == 404 -> throw ModelError("The model file was not found at the download address.", retryable = false)
                code == 429 || code in 500..599 -> throw ModelError("The download server is busy. Try again soon.", retryable = true)
                else -> throw ModelError("The download failed (HTTP $code).", retryable = false)
            }
            if (code == 206) {
                // Content-Range: bytes <from>-<end>/<total>; resuming at the wrong place would corrupt the file.
                val r = c.getHeaderField("Content-Range")?.removePrefix("bytes ")?.split('-', '/')
                if (r == null || r.size < 3 || r[0].toLongOrNull() != from || r[2].toLongOrNull() != spec.bytes) {
                    throw ModelError("The server sent a different file than expected.", retryable = false)
                }
            } else if (code == 200 && c.contentLengthLong.let { it >= 0 && it != spec.bytes }) {
                throw ModelError("The server sent a different file than expected.", retryable = false)
            }
            return c
        } catch (e: SocketTimeoutException) {
            c.disconnect(); throw ModelError("The download server did not answer in time.", retryable = true)
        } catch (e: IOException) {
            c.disconnect(); throw ModelError("No network connection for the download.", retryable = true)
        } catch (e: ModelError) {
            c.disconnect(); throw e
        }
    }

    /** Writes the body to the part file and returns how many bytes it now holds. */
    private suspend fun transfer(c: HttpURLConnection, from: Long, digest: MessageDigest, emit: suspend (DownloadEvent) -> Unit): Long {
        var have = from
        val buf = ByteArray(256 * 1024)
        var sinceEmit = 0L
        try {
            c.inputStream.use { input ->
                openOut(part, from > 0 && c.responseCode == 206).use { out ->
                    while (true) {
                        val n = try { input.read(buf) } catch (e: IOException) {
                            if (paused) return have
                            throw if (e is SocketTimeoutException) ModelError("The download stalled. Progress is kept; try again to resume.", retryable = true)
                            else ModelError("The connection was lost. Progress is kept; try again to resume.", retryable = true)
                        }
                        if (n < 0) break
                        if (have + n > spec.bytes) throw ModelError("The server sent more data than the model's size.", retryable = false)
                        try { out.write(buf, 0, n) } catch (e: IOException) {
                            throw ModelError("The phone ran out of storage space. Free some space and try again to resume.", retryable = true)
                        }
                        digest.update(buf, 0, n)
                        have += n; sinceEmit += n
                        if (sinceEmit >= EMIT_EVERY) { sinceEmit = 0; emit(DownloadEvent.Progress(have, spec.bytes)) }
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        emit(DownloadEvent.Progress(have, spec.bytes))
        return have
    }

    private fun markValid() = mark.exists() && mark.readText() == stamp(file)
    private fun stamp(f: File) = "${f.length()}:${f.lastModified()}"

    companion object {
        /** True when [spec]'s file in [dir] passed the size and hash check (here or in an earlier run) and has not changed since. */
        fun verified(spec: ModelSpec, dir: File): Boolean {
            val f = File(dir, spec.fileName); val m = File(dir, spec.fileName + ".ok")
            return f.exists() && f.length() == spec.bytes && m.exists() && m.readText() == "${f.length()}:${f.lastModified()}"
        }
        private const val RESERVE = 64L shl 20
        private const val EMIT_EVERY = 1L shl 20
        fun sha256(f: File): String = MessageDigest.getInstance("SHA-256").also { hashInto(it, f) }.digest().hex()
        private fun hashInto(d: MessageDigest, f: File) = FileInputStream(f).use { i ->
            val b = ByteArray(1 shl 20)
            while (true) { val n = i.read(b); if (n < 0) break; d.update(b, 0, n) }
        }
        private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
    }
}
