package dev.toli.core.crew

import dev.toli.core.NodeId

/**
 * A score per phone and role, 0 to 1, from fixed limits, so a phone scores the same on every phone and whoever else is in the crew.
 * Shadow only: [assignRoles] still decides every role. The weights are starting guesses, not tuned on data (briefs/features/roles-plan.md in the project folder, section 1.3).
 */
enum class Factor { SPEED, START, MEMORY, COOL, POWER, SCREEN, LINK, LUCK, INDEPENDENCE }

/** A phone's score for a role, and the factor that added the most to it: the "why" a screen can put in words. */
data class Fit(val score: Float, val top: Factor)

private val WEIGHTS: Map<Role, Map<Factor, Float>> = mapOf(
    Role.LEAD to mapOf(Factor.SPEED to 0.35f, Factor.START to 0.10f, Factor.MEMORY to 0.15f, Factor.COOL to 0.20f, Factor.POWER to 0.10f, Factor.LUCK to 0.10f),
    Role.PROVER to mapOf(Factor.INDEPENDENCE to 0.30f, Factor.LINK to 0.20f, Factor.MEMORY to 0.15f, Factor.COOL to 0.15f, Factor.START to 0.10f, Factor.LUCK to 0.10f),
    Role.STAGE to mapOf(Factor.SCREEN to 0.40f, Factor.LINK to 0.20f, Factor.POWER to 0.15f, Factor.COOL to 0.15f, Factor.MEMORY to 0.10f),
    Role.HELPER to mapOf(Factor.SPEED to 0.40f, Factor.COOL to 0.20f, Factor.MEMORY to 0.15f, Factor.START to 0.10f, Factor.LUCK to 0.15f),
)

/** About the best write speed measured on a OnePlus GPU with speculative decoding (docs/bench/model.md). */
private const val FAST_TPS = 20f
private const val SLOW_START_MS = 10_000f
/** The E4B peak memory. */
private const val ENOUGH_MB = 3_000f
private const val SLOW_LINK_MS = 200f
/** A 411 by 890 dp phone. */
private const val BIG_SCREEN_DP2 = 411f * 890f
/** Not measured. Luck (kept fixes per phone) waits for the learning race; until then every phone has the same. */
private const val UNKNOWN = 0.5f
/** Within this the score calls it a tie. */
private const val TIE = 0.05f
/** A phone must beat the holder of a role by this much to take it. */
private const val MARGIN = 0.15f

/** How much the headroom rose over [trend], oldest first; 0 when it fell or there are fewer than two readings. */
fun rise(trend: List<Float>): Float = if (trend.size < 2) 0f else (trend.last() - trend.first()).coerceAtLeast(0f)

private fun Float.unit() = coerceIn(0f, 1f)
private val NodeStatus.cloud get() = brain != null && !brainIsLocal
/** "gemma-4-E2B on this phone" and "gemma-4-E4B on this phone" are one family: the name before the size. */
private fun family(model: String) = model.substringBefore(' ').split('-').take(2).joinToString("-")

/** Every factor of [s], 0 (bad) to 1 (good). [lead] is the Lead's status, for the link and the tester's independence. */
fun factors(s: NodeStatus, lead: NodeStatus?): Map<Factor, Float> {
    val speed = when { s.brain == null -> 0f; s.cloud -> 1f; else -> (s.tps ?: s.storedTps)?.let { it / FAST_TPS } ?: UNKNOWN }
    val start = when { s.brain == null -> 0f; s.cloud -> 1f; else -> s.firstTokenMs?.let { 1f - it / SLOW_START_MS } ?: UNKNOWN }
    val cool = (s.headroom?.let { 1f - it } ?: (1f - s.thermal / 3f)) - 0.5f * rise(s.headroomTrend)
    val power = if (s.charging) 1f else if (s.batteryPct < 0) UNKNOWN else s.batteryPct / 100f
    val screen = if (s.widthPx <= 0 || s.heightPx <= 0) UNKNOWN else (s.widthPx / s.density) * (s.heightPx / s.density) / BIG_SCREEN_DP2
    val link = if (lead == null || s.node == lead.node) 1f else s.leadRttMs?.let { 1f - it / SLOW_LINK_MS } ?: UNKNOWN
    val mine = s.brain.takeIf { s.brainIsLocal || s.cloud }
    val independence = when {
        mine == null || lead?.brain == null -> 0f
        mine == lead.brain -> 0f
        family(mine) == family(lead.brain) -> 0.5f
        else -> 1f
    }
    return mapOf(
        Factor.SPEED to speed, Factor.START to start, Factor.MEMORY to s.freeMb / ENOUGH_MB, Factor.COOL to cool, Factor.POWER to power,
        Factor.SCREEN to screen, Factor.LINK to link, Factor.LUCK to UNKNOWN, Factor.INDEPENDENCE to independence,
    ).mapValues { it.value.unit() }
}

fun fit(role: Role, s: NodeStatus, lead: NodeStatus?): Fit {
    val f = factors(s, lead)
    val parts = WEIGHTS.getValue(role).map { (factor, w) -> factor to w * f.getValue(factor) }
    return Fit(parts.sumOf { it.second.toDouble() }.toFloat().unit(), parts.maxBy { it.second }.first) // maxBy keeps the first of equals
}

/** Who each role would go to under the score ([roles], shaped like [assignRoles]'s answer), with every phone's [fits]. */
data class Shadow(val roles: Map<NodeId, List<Role>>, val fits: Map<NodeId, Map<Role, Fit>>) {
    /** True when the score would give some phone other roles than [real]. */
    fun differs(real: Map<NodeId, List<Role>>): Boolean = roles.keys.union(real.keys).any { roles[it].orEmpty().toSet() != real[it].orEmpty().toSet() }
}

/**
 * The roles the score would give. Decides nothing. The hard rules of [assignRoles] stay: the Lead needs a model (a cloud model first,
 * because a weak writer costs the most), a tired phone does not lead, show or help, and only a phone in the foreground tests or shows.
 * A phone in [resting] (it lost a role while tired) must be clearly fresh to win a role it does not hold, as in [assignRoles].
 * Among the phones that pass them the best score wins; the holder of a role ([previous]) keeps it unless beaten by [MARGIN];
 * scores within [TIE] go to more free memory, then the lower id. Pure: the same statuses in any order give the same answer.
 */
fun shadowRoles(statuses: Collection<NodeStatus>, previous: Map<NodeId, List<Role>>, resting: Set<NodeId> = emptySet()): Shadow {
    if (statuses.isEmpty()) return Shadow(emptyMap(), emptyMap())
    val all = statuses.sortedBy { it.node }
    fun able(s: NodeStatus, role: Role) = if (s.node in resting && role !in previous[s.node].orEmpty()) s.fresh else !s.tired
    fun best(role: Role, from: List<NodeStatus>, lead: NodeStatus?): NodeStatus? {
        if (from.isEmpty()) return null
        val scored = from.map { it to fit(role, it, lead).score }
        val top = scored.maxOf { it.second }
        scored.firstOrNull { role in previous[it.first.node].orEmpty() && it.second >= top - MARGIN }?.let { return it.first }
        return scored.filter { it.second >= top - TIE }.map { it.first }.sortedWith(compareByDescending<NodeStatus> { it.freeMb }.thenBy { it.node }).first()
    }
    fun <T> List<T>.preferring(test: (T) -> Boolean) = filter(test).ifEmpty { this }

    val lead = best(Role.LEAD, all.preferring { it.brain != null }.preferring { able(it, Role.LEAD) }.preferring { it.cloud }, null)!!
    val others = all.filter { it.node != lead.node }
    val prover = best(Role.PROVER, others.filter { it.foreground || !lead.foreground }.preferring { able(it, Role.PROVER) && it.foreground }, lead) ?: lead
    val stage = best(Role.STAGE, others.filter { it.node != prover.node && able(it, Role.STAGE) && it.foreground }, lead) ?: prover
    val canThink = lead.brain != null
    val roles = all.associate { s ->
        s.node to buildList {
            if (s.node == lead.node) add(Role.LEAD)
            if (s.node == stage.node) add(Role.STAGE)
            if (s.node == prover.node) add(Role.PROVER)
            if (isEmpty() && able(s, Role.HELPER) && (s.brain != null || canThink)) add(Role.HELPER)
        }
    }
    return Shadow(roles, all.associate { s -> s.node to Role.entries.associateWith { fit(it, s, lead) } })
}
