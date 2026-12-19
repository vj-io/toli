package dev.toli.core.job

import dev.toli.core.NodeId
import dev.toli.core.sha256
import kotlinx.serialization.Serializable
import java.util.Random
import kotlin.math.ln
import kotlin.math.sqrt

/*
 * Which fix strategy to give each lane of a race, learned from the races this crew has run.
 *
 * Reinforcement learning as a multi-armed bandit: each strategy in Prompts.STRATEGIES is an arm. A lane whose fix passed and was
 * kept wins (reward 1); a lane whose fix was tested and did not win loses (reward 0). No partial credit. Lanes are handed out by
 * Thompson sampling: draw once from each arm's Beta(wins + 1, losses + 1), best draws first. The Beta prior never reaches zero,
 * so an arm that never won is still drawn now and then.
 *
 * Across the crew this is federated aggregation of the bandit's statistics, not training of model weights: each phone counts only
 * the races it closed itself, shares its counts (never requests, code or app data), and every phone merges the rows of the others
 * by origin phone, taking the larger number of each counter (a grow-only CRDT), so hearing the same row twice changes nothing.
 */

/** Wins and losses of one fix strategy. */
@Serializable data class Arm(val wins: Int = 0, val losses: Int = 0)

/** What one phone counted itself: the fix races it closed, and per strategy its wins and losses. Every counter only grows. */
@Serializable data class Tally(val races: Int = 0, val arms: Map<String, Arm> = emptyMap())

/** The most origin phones a table keeps, in one message and after any number of merges, so a peer cannot grow it without bound. */
const val MAX_ORIGINS = 32
private const val MAX_COUNT = 1_000_000

/** Per origin phone, its own tally. The table every phone shares with its crew. */
@Serializable data class Learned(val by: Map<NodeId, Tally> = emptyMap()) {
    /**
     * Every phone's row, the larger of each counter. [self]'s own row is never taken from [other]: only this phone writes it.
     * Rows of phones already known always update; a new phone's row joins only while the table holds fewer than [MAX_ORIGINS]
     * (this phone's own row, added by [LearnMemory.record], may make one more).
     */
    fun merge(other: Learned, self: NodeId? = null): Learned = Learned((by.keys + other.by.keys.filterNot { it in by }.sorted().take((MAX_ORIGINS - by.size).coerceAtLeast(0))).mapNotNull { o ->
        val mine = by[o]; val theirs = other.by[o]
        o to when {
            o == self -> mine ?: return@mapNotNull null
            mine == null -> theirs!!
            theirs == null -> mine
            else -> Tally(maxOf(mine.races, theirs.races), (mine.arms.keys + theirs.arms.keys).associateWith { s ->
                val x = mine.arms[s] ?: Arm(); val y = theirs.arms[s] ?: Arm()
                Arm(maxOf(x.wins, y.wins), maxOf(x.losses, y.losses))
            })
        }
    }.toMap())

    /** What a peer sent, made safe: known strategies only, counts not negative and bounded, at most [MAX_ORIGINS] phones. */
    fun clean(known: Set<String>): Learned = Learned(by.entries.filter { it.key.length <= 64 }.sortedBy { it.key }.take(MAX_ORIGINS).associate { (o, t) ->
        o to Tally(t.races.coerceIn(0, MAX_COUNT), t.arms.filterKeys { it in known }.mapValues { (_, a) -> Arm(a.wins.coerceIn(0, MAX_COUNT), a.losses.coerceIn(0, MAX_COUNT)) })
    })

    /** The sum over origin phones: the prior every lane is drawn from. */
    fun prior(): Map<String, Arm> = by.values.flatMap { it.arms.entries }.groupBy({ it.key }, { it.value })
        .mapValues { (_, arms) -> Arm(arms.sumOf { it.wins }, arms.sumOf { it.losses }) }

    val races: Int get() = by.values.sumOf { it.races }

    /** The strategy with the highest Beta mean among [strategies] tried at least once, or null before any was. */
    fun best(strategies: List<String>): Best? {
        val p = prior()
        val s = strategies.filter { (p[it]?.let { a -> a.wins + a.losses } ?: 0) > 0 }
            .maxByOrNull { p.getValue(it).let { a -> (a.wins + 1.0) / (a.wins + a.losses + 2.0) } } ?: return null
        return p.getValue(s).let { Best(races, s, it.wins, it.wins + it.losses) }
    }
}

/** For the card: "learned from [races] races: best fix approach now [strategy] (wins [wins] of [tried])". */
data class Best(val races: Int, val strategy: String, val wins: Int, val tried: Int)

/** What this phone keeps: the shared table, and the races it already counted (the hash of each FixKept line), so a replay counts nothing twice. */
@Serializable data class LearnMemory(val seen: Set<String> = emptySet(), val learned: Learned = Learned()) {
    // ponytail: [seen] grows by one hash per race for ever; a few KB per hundred jobs. Drop old keys if a phone ever runs thousands.
    fun record(self: NodeId, races: List<Pair<String, List<Pair<String, Boolean>>>>): LearnMemory = races.fold(this) { m, (key, lanes) ->
        if (key in m.seen) m else {
            val own = m.learned.by[self] ?: Tally()
            val arms = lanes.fold(own.arms) { arms, (s, won) -> (arms[s] ?: Arm()).let { a -> arms + (s to if (won) a.copy(wins = a.wins + 1) else a.copy(losses = a.losses + 1)) } }
            LearnMemory(m.seen + key, Learned(m.learned.by + (self to Tally(own.races + 1, arms))))
        }
    }
}

/** Where a phone keeps its [LearnMemory] between jobs and restarts. */
interface LearnStore {
    /** Null when nothing is stored or what is stored cannot be read. */
    fun load(): LearnMemory?
    fun save(memory: LearnMemory)
}

/**
 * The fix races [self] closed in [log]: for each, the hash of its FixKept line and, per lane that was tested, its strategy and
 * whether it won. A lane wins only when its fix passed and was kept; when no fix passed, the kept one (or the old version) wins nothing.
 * Lanes never tested (cancelled once another won) count nothing. Only the phone that wrote the FixKept line counts that race,
 * because every phone of the crew holds the same log.
 */
fun raceOutcomes(log: List<LogEntry>, self: NodeId): List<Pair<String, List<Pair<String, Boolean>>>> {
    var view = JobView(log.firstOrNull()?.job ?: return emptyList())
    val out = ArrayList<Pair<String, List<Pair<String, Boolean>>>>()
    for (e in log) {
        val kept = e.event as? JobEvent.FixKept
        val race = view.race
        if (kept != null && e.node == self && race != null) {
            val won = view.winner(race)?.lane?.takeIf { it == kept.lane }
            out += e.hash to race.lanes.filter { it.lane in race.proofs }.map { it.strategy to (it.lane == won) }
        }
        view += e
    }
    return out
}

/** Strategies in the order to hand them to lanes: one Thompson draw each from Beta(wins + 1, losses + 1), highest first. */
fun thompson(strategies: List<String>, prior: Map<String, Arm>, seed: Long): List<String> {
    val rng = Random(seed) // java.util.Random: its algorithm is fixed by the Java spec, so every phone draws the same numbers
    return strategies.map { s -> s to (prior[s] ?: Arm()).let { beta(rng, it.wins + 1.0, it.losses + 1.0) } }.sortedByDescending { it.second }.map { it.first }
}

/** A seed from [what] (job, round, version) and the counts, the same on every phone that has the same of each. */
fun seedOf(what: String, prior: Map<String, Arm>): Long =
    sha256(what + "|" + prior.toSortedMap().entries.joinToString(";") { "${it.key}=${it.value.wins}/${it.value.losses}" }).take(16).toULong(16).toLong()

/** Beta(a, b) as X / (X + Y) with X ~ Gamma(a), Y ~ Gamma(b). */
fun beta(rng: Random, a: Double, b: Double): Double { val x = gamma(rng, a); return x / (x + gamma(rng, b)) }

/** Marsaglia and Tsang (2000), for shape >= 1, which is all a Beta prior with +1 needs. */
private fun gamma(rng: Random, shape: Double): Double {
    require(shape >= 1.0)
    val d = shape - 1.0 / 3.0
    val c = 1.0 / sqrt(9.0 * d)
    while (true) {
        val x = rng.nextGaussian()
        val v = (1.0 + c * x).let { it * it * it }
        if (v <= 0.0) continue
        val u = rng.nextDouble()
        if (u < 1.0 - 0.0331 * x * x * x * x || ln(u) < 0.5 * x * x + d * (1.0 - v + ln(v))) return d * v
    }
}
