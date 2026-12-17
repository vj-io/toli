package dev.toli.core.link

import dev.toli.core.NodeId

data class LatencyStats(val count: Int, val minUs: Long, val medianUs: Long, val p95Us: Long, val maxUs: Long)

/** Measures the link to [LinkEngine] peers. The other phone only needs a running engine. */
class LinkBench(private val engine: LinkEngine) {
    suspend fun echo(peer: NodeId, count: Int): LatencyStats = TODO()

    /** Megabits per second. */
    suspend fun throughput(peer: NodeId, megabytes: Int): Double = TODO()
}
