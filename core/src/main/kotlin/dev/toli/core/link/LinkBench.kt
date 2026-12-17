package dev.toli.core.link

import dev.toli.core.NodeId
import dev.toli.core.ToliJson
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

data class LatencyStats(val count: Int, val minUs: Long, val medianUs: Long, val p95Us: Long, val maxUs: Long)

/**
 * Measures the link to a peer. The other phone only needs a running engine. Both tests use the lanes that real messages
 * use, and the echo includes writing and reading the JSON of a small request on both phones. [CrewLink.inbox] sees nothing of it.
 */
class LinkBench(private val engine: LinkEngine) {
    /** Round trips, one after the other. */
    suspend fun echo(peer: NodeId, count: Int): LatencyStats {
        require(count > 0)
        val times = LongArray(count) { roundTrip(peer, SMALL) / 1_000 }.apply { sort() }
        return LatencyStats(count, times[0], times[(count - 1) / 2], times[(count * 95 + 99) / 100 - 1], times[count - 1])
    }

    /** Megabits per second, from the first byte sent until the peer says that it has them all. One megabyte is 1,000,000 bytes. */
    suspend fun throughput(peer: NodeId, megabytes: Int): Double {
        require(megabytes > 0)
        val s = engine.session(peer)
        val fill = Message(Type.FILL, ByteArray(0), Random.nextBytes(1_000_000))
        val start = System.nanoTime()
        repeat(megabytes) { s.enqueue(fill) }
        roundTrip(peer, BULK) // in the same lane, so the answer comes after all the data
        return megabytes * 8e9 / (System.nanoTime() - start)
    }

    private suspend fun roundTrip(peer: NodeId, lane: Int): Long {
        val s = engine.session(peer)
        val id = ids.incrementAndGet()
        val answer = s.expect("bench $id")
        try {
            val start = System.nanoTime()
            s.enqueue(Message(Type.ECHO, pack(id, CrewMsg.LogWant("bench", id.toInt()))), lane)
            answer.await()
            return System.nanoTime() - start
        } finally {
            s.forget("bench $id")
        }
    }

    internal companion object {
        private val ids = AtomicLong()

        private fun pack(id: Long, msg: CrewMsg): ByteArray {
            val json = ToliJson.encodeToString(CrewMsg.serializer(), msg).encodeToByteArray()
            return ByteBuffer.allocate(8 + json.size).putLong(id).put(json).array()
        }
        fun answer(text: ByteArray) = pack(ByteBuffer.wrap(text).getLong(), read(text))
        fun idOf(text: ByteArray): String { read(text); return "bench ${ByteBuffer.wrap(text).getLong()}" }
        private fun read(text: ByteArray) = ToliJson.decodeFromString(CrewMsg.serializer(), text.decodeToString(8, text.size))
    }
}
