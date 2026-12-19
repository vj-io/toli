package dev.toli.core.crew

import dev.toli.core.Hash
import dev.toli.core.NodeId
import dev.toli.core.job.Check
import dev.toli.core.job.CheckResult
import dev.toli.core.job.JobView
import dev.toli.core.job.Lane
import dev.toli.core.job.Learned
import dev.toli.core.link.Member
import dev.toli.core.link.PeerLink

/** What a phone is doing. [text] is the English wording; screens may translate by name. */
enum class Doing(val text: String) {
    READY("Ready"), CHECKS("Writing the checks"), CODE("Writing the app"), SHOW("Showing the app"),
    TEST("Testing the app"), FIX("Trying a fix"), WAIT("Waiting"), AWAY("Not reachable"),
}

data class PhoneState(val node: NodeId, val name: String, val roles: List<Role>, val status: NodeStatus?, val link: PeerLink?, val doing: Doing)

/** The end of what this phone's model is writing right now. */
data class LiveCode(val job: String, val file: String, val tail: String)

/** The version the Stage shows. [partial] means it is still being written. */
data class Shown(val job: String, val version: Hash, val partial: Boolean)

data class CheckLine(val check: Check, val running: Boolean, val result: CheckResult?, val by: NodeId?)

enum class LaneState { THINKING, TESTING, FAILED, PASSED, CANCELLED }
data class LaneLine(val lane: Lane, val state: LaneState, val passed: Int?, val of: Int, val kept: Boolean)

/** Everything the screens need from the engine. One immutable value, the same on every phone except for what only that phone sees. */
data class EngineState(
    val self: NodeId,
    val lead: NodeId,
    val term: Int = 0,
    /** This phone first. */
    val phones: List<PhoneState> = emptyList(),
    /** How to reach each phone, as the Lead last told. For joining again without a new QR code. */
    val members: List<Member> = emptyList(),
    val jobs: Map<String, JobView> = emptyMap(),
    /** Why a job is not moving, for example because no phone has a model. */
    val waiting: Map<String, String> = emptyMap(),
    val code: LiveCode? = null,
    val showing: Shown? = null,
    /** Proofs that are running now: the phone that runs each one and the checks it has finished, by version. */
    val partial: Map<Hash, Pair<NodeId, List<CheckResult>>> = emptyMap(),
    /** What this phone and the phones it heard learned about fix strategies. Null when this engine does not learn. */
    val learned: Learned? = null,
    /** Which phone each role would go to under the role score, and why ([shadowRoles]). It decides nothing. */
    val shadow: Shadow? = null,
    /** How many times since this phone started the score would have given the roles differently. */
    val shadowDiffers: Int = 0,
) {
    fun checks(job: String): List<CheckLine> {
        val view = jobs[job] ?: return emptyList()
        val version = view.current
        val running = version?.let { partial[it] } // also while a finished app is tested again
        val proof = if (running == null) version?.let { view.proofOf(it) } else null
        val results = (proof?.results ?: running?.second.orEmpty()).associateBy { it.checkId }
        val next = if (running != null) view.live.firstOrNull { it.id !in results }?.id else null
        return view.live.map { CheckLine(it, it.id == next, results[it.id], proof?.by ?: running?.first) }
    }

    /** The phones here by name, as their proofs name them ([NodeStatus.device]), for the trace of a phone that never tested. */
    fun names(): Map<NodeId, String> = phones.mapNotNull { p -> (p.status?.device ?: p.link?.name)?.let { p.node to it } }.toMap()

    /** The lanes of the newest round. */
    fun lanes(job: String): List<LaneLine> {
        val view = jobs[job] ?: return emptyList()
        val race = view.races.lastOrNull() ?: return emptyList()
        return race.lanes.map { lane ->
            val proof = race.proofs[lane.lane]
            val built = race.built[lane.lane]
            val results = proof?.results ?: built?.let { partial[it.version]?.second }
            val state = when {
                proof != null -> if (proof.pass) LaneState.PASSED else LaneState.FAILED
                race.kept != null || view.over -> LaneState.CANCELLED
                built != null -> LaneState.TESTING
                else -> LaneState.THINKING
            }
            LaneLine(lane, state, results?.count { it.pass }, view.live.size, race.kept?.lane == lane.lane)
        }
    }
}
