package dev.toli.core.store

import dev.toli.core.ToliJson
import dev.toli.core.job.LearnMemory
import dev.toli.core.job.LearnStore
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** What this phone learned about fix strategies, as one small JSON file, replaced whole on each save. */
class FileLearnStore(root: File) : LearnStore {
    private val file = File(root.apply { mkdirs() }, "learned.json")

    override fun load(): LearnMemory? = synchronized(this) {
        runCatching { ToliJson.decodeFromString(LearnMemory.serializer(), file.readText()) }.getOrNull()
    }

    override fun save(memory: LearnMemory): Unit = synchronized(this) {
        val tmp = File.createTempFile("learned", ".tmp", file.parentFile)
        FileOutputStream(tmp).use { it.write(ToliJson.encodeToString(LearnMemory.serializer(), memory).encodeToByteArray()); it.fd.sync() }
        Files.move(tmp.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    }
}
