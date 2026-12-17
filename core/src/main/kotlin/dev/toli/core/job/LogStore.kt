package dev.toli.core.job

/** Append-only storage for job logs on this phone. Implementations must survive a crash between two appends. */
interface LogStore {
    fun jobs(): List<String>
    fun read(job: String): List<LogEntry>
    /** Appends in order. The caller has already checked the hash chain. */
    fun append(job: String, entries: List<LogEntry>)
    /** Drops entries from [fromSeq] on. Used only when this phone's tail lost to a newer term. */
    fun truncate(job: String, fromSeq: Int)
    fun delete(job: String)
    fun putBlob(bytes: ByteArray): String
    fun blob(hash: String): ByteArray?
}
