package dev.toli.core.crew

import dev.toli.core.NodeId

/**
 * [NodeStatus.headroom] is Android's forecast for 10 s ahead, where 1.0 is severe throttling (thermal status 3). A Lead step runs for
 * minutes and roles move only between steps, so a phone counts as hot a little before 1.0. Not yet measured on the contest phones.
 */
private const val HOT_HEADROOM = 0.9f
/** Well clear of [HOT_HEADROOM], as status 1 is well clear of 3: a phone that cooled only a little does not win a role back. */
private const val COOL_HEADROOM = 0.7f

/** Severe throttling now, or forecast within 10 s. No forecast says nothing. */
val NodeStatus.hot: Boolean get() = thermal >= 3 || (headroom ?: 0f) >= HOT_HEADROOM
/** A phone that gives no battery reading (-1) is not low. */
val NodeStatus.lowBattery: Boolean get() = batteryPct in 0 until 15 && !charging

/** Too hot or too empty for heavy work. */
val NodeStatus.tired: Boolean get() = hot || lowBattery

/**
 * The [prover] writes the checks with its own model on the phone, because the [lead]'s model is in the cloud: the checks then come from
 * another model than the code, and the phone's own model does work. With both models on phones the Lead's leads because it is the stronger one.
 * From models only, which every phone knows of every other. The Lead counts the checks from what it lent, not from this: a model can come up or go away while they are written.
 */
fun ownChecks(prover: NodeStatus?, lead: NodeStatus?): Boolean = prover?.brainIsLocal == true && lead?.brain != null && !lead.brainIsLocal

/** Clearly recovered. A phone that lost a role must get here to win it back, so roles do not swing at the limit. */
internal val NodeStatus.fresh get() = thermal <= 1 && (headroom ?: 0f) <= COOL_HEADROOM && (batteryPct !in 0 until 20 || charging)

private val leadOrder = compareBy<NodeStatus>(
    { it.brain != null }, { !it.tired }, { it.brain != null && !it.brainIsLocal }, { it.ramMb }, { it.node },
)

/** Who should lead when two phones both do. Both compute the same answer from the same two statuses. */
fun outranks(a: NodeStatus, b: NodeStatus): Boolean = leadOrder.compare(a, b) > 0

/**
 * Who does what. Pure. [previous] keeps every role where it is unless its phone left, got tired or lacks what the role needs.
 * A phone in [resting] lost a role while tired and wins one back only when fresh, so roles do not swing at the limit. Any other phone only has to be not tired.
 */
fun assignRoles(statuses: Collection<NodeStatus>, previous: Map<NodeId, List<Role>> = emptyMap(), resting: Set<NodeId> = emptySet()): Map<NodeId, List<Role>> {
    if (statuses.isEmpty()) return emptyMap()
    fun held(s: NodeStatus, role: Role) = role in previous[s.node].orEmpty()
    fun fit(s: NodeStatus, role: Role) = if (s.node in resting && !held(s, role)) s.fresh else !s.tired

    val old = statuses.firstOrNull { held(it, Role.LEAD) }
    val lead = if (old == null) statuses.maxWith(leadOrder) else statuses.filter {
        (it.brain != null && old.brain == null) ||
            (it.brain != null && !it.brainIsLocal && old.brainIsLocal && fit(it, Role.LEAD)) ||
            (old.tired && fit(it, Role.LEAD) && (it.brain != null) == (old.brain != null))
    }.maxWithOrNull(leadOrder) ?: old

    // A tired second phone still tests: an independent Prover is worth more, and testing is light work. One in the background cannot test at all.
    val others = statuses.filter { it.node != lead.node }
    val prover = others.filter { it.foreground || !lead.foreground }.maxWithOrNull(compareBy({ fit(it, Role.PROVER) && it.foreground }, { held(it, Role.PROVER) }, { it.ramMb }, { it.node })) ?: lead
    val stage = others.filter { it.node != prover.node && fit(it, Role.STAGE) && it.foreground }
        .maxWithOrNull(compareBy({ held(it, Role.STAGE) }, { it.ramMb }, { it.node })) ?: prover

    return statuses.associate { s ->
        val roles = buildList {
            if (s.node == lead.node) add(Role.LEAD)
            if (s.node == stage.node) add(Role.STAGE)
            if (s.node == prover.node) add(Role.PROVER)
            if (isEmpty() && fit(s, Role.HELPER)) add(Role.HELPER)
        }
        s.node to roles
    }
}

/** [resting] after the roles went from [old] to [new]: a phone that lost a role while tired joins, and leaves once it is fresh. */
fun restingAfter(resting: Set<NodeId>, statuses: Map<NodeId, NodeStatus>, old: Map<NodeId, List<Role>>, new: Map<NodeId, List<Role>>): Set<NodeId> =
    (resting + old.filter { (node, had) -> statuses[node]?.tired == true && !new[node].orEmpty().containsAll(had) }.keys).filterTo(HashSet()) { statuses[it]?.fresh != true }

/** Who is here and what each one does, as the Lead sees it. Input to the pure decisions. */
data class Crew(val lead: NodeId, val roles: Map<NodeId, List<Role>>, val phones: Map<NodeId, NodeStatus>) {
    fun holder(role: Role): NodeId = roles.entries.firstOrNull { role in it.value }?.key?.takeIf { it in phones } ?: lead
    /** With its own model, or with the Lead's. */
    fun canThink(node: NodeId): Boolean = phones[node]?.brain != null || phones[lead]?.brain != null
}
