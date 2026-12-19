package dev.toli.core.crew

import dev.toli.core.NodeId
import dev.toli.core.job.Learned
import kotlinx.serialization.Serializable

@Serializable enum class Role { LEAD, STAGE, PROVER, HELPER }

/** Sent every few seconds. Null means the phone does not report that value. */
@Serializable
data class NodeStatus(
    val node: NodeId,
    val name: String,
    val model: String,
    val ramMb: Int,
    val freeMb: Int,
    /** 0 to 100, or -1 when the phone gives no reading. */
    val batteryPct: Int,
    val charging: Boolean,
    /** PowerManager thermal status, 0 (none) to 6 (shutdown). */
    val thermal: Int,
    /** PowerManager.getThermalHeadroom(10): 1.0 means throttling is near. */
    val headroom: Float? = null,
    /** A model this phone can run itself. Null when it must borrow the Lead's. */
    val brain: String? = null,
    val brainIsLocal: Boolean = false,
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val density: Float = 1f,
    val foreground: Boolean = true,
    /**
     * What this phone knows the crew learned about fix strategies: per origin phone, counts only (federated aggregation of the
     * bandit's statistics, see job/Learn.kt). Rides the status every beat, so a phone that pairs or links hears it at once.
     * Left out when null; a Toli build from before it ignores the field (unknown keys are skipped), so the protocol stays 5.
     */
    val learned: Learned? = null,
    // Measurements for the role score (Fit.kt). Read by the shadow score only, never by assignRoles. A phone that does not send them
    // (an older build) reads as null or empty: the link ignores unknown fields and fills missing ones, so PROTOCOL stays as it is.
    /** Tokens per second this phone's own model wrote in its last call. Null before its first call, and for a cloud model. */
    val tps: Float? = null,
    /** The write speed this phone's speed test stored for its model, known before any call. */
    val storedTps: Float? = null,
    /** Milliseconds from asking this phone's own model to its first words, last call. */
    val firstTokenMs: Int? = null,
    /** The last [headroom] readings, oldest first, one per refresh (about 5 s apart, at most 6). */
    val headroomTrend: List<Float> = emptyList(),
    /** Smoothed round trip from this phone to the Lead. Null on the Lead and before the first ping. */
    val leadRttMs: Int? = null,
) {
    /** How a proof names the phone that ran it. */
    val device get() = "$name ($model)"
}
