package dev.toli.core.crew

import dev.toli.core.crew.Role.HELPER
import dev.toli.core.crew.Role.LEAD
import dev.toli.core.crew.Role.PROVER
import dev.toli.core.crew.Role.STAGE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private fun phone(id: String, ram: Int = 8_000, brain: String? = "m", local: Boolean = false, battery: Int = 80, charging: Boolean = false, thermal: Int = 0, foreground: Boolean = true, headroom: Float? = null) =
    NodeStatus(id, "Phone $id", "X", ram, ram / 2, battery, charging, thermal, headroom, brain = brain, brainIsLocal = local, foreground = foreground)

class RolesTest {
    private class Row(val name: String, val now: List<NodeStatus>, val before: Map<String, List<Role>>, val want: Map<String, List<Role>>, val resting: Set<String> = emptySet())

    private val ab = mapOf("a" to listOf(LEAD), "b" to listOf(STAGE, PROVER))
    private val abc = mapOf("a" to listOf(LEAD), "b" to listOf(PROVER), "c" to listOf(STAGE))

    private val rows = listOf(
        Row("one phone does everything", listOf(phone("a", brain = null)), emptyMap(), mapOf("a" to listOf(LEAD, STAGE, PROVER))),
        Row("one tired phone still does everything", listOf(phone("a", thermal = 5, battery = 3)), emptyMap(), mapOf("a" to listOf(LEAD, STAGE, PROVER))),
        Row("the stronger of two leads", listOf(phone("a", 8_000), phone("b", 6_000)), emptyMap(), ab),
        Row("a model beats memory", listOf(phone("a", 6_000), phone("b", 16_000, brain = null)), emptyMap(), ab),
        Row("a cloud model beats a local one", listOf(phone("a", 6_000), phone("b", 16_000, local = true)), emptyMap(), ab),
        Row("a cool phone beats a hot one", listOf(phone("a", 6_000), phone("b", 16_000, thermal = 3)), emptyMap(), ab),
        Row("a third phone shows the app", listOf(phone("a", 12_000), phone("b", 8_000), phone("c", 6_000)), emptyMap(), abc),
        Row("a fourth phone helps", listOf(phone("a", 12_000), phone("b", 8_000), phone("c", 6_000), phone("d", 4_000)), emptyMap(), abc + ("d" to listOf(HELPER))),
        Row("a fourth, hot phone rests", listOf(phone("a", 12_000), phone("b", 8_000), phone("c", 6_000), phone("d", 4_000, thermal = 3)), emptyMap(), abc + ("d" to emptyList())),
        Row("a stronger phone that joins does not take the lead", listOf(phone("a", 8_000), phone("b", 6_000), phone("c", 16_000)), ab, abc),
        Row("the only model takes the lead", listOf(phone("a", brain = null), phone("b")), ab, mapOf("a" to listOf(STAGE, PROVER), "b" to listOf(LEAD))),
        Row("a cloud model takes the lead from a local one", listOf(phone("a", local = true), phone("c")), ab, mapOf("a" to listOf(STAGE, PROVER), "c" to listOf(LEAD))),
        Row("a tired phone with a cloud model waits until it has recovered", listOf(phone("a", local = true), phone("b", thermal = 2)), ab, ab, resting = setOf("b")),
        Row("a warm phone with a cloud model that never rested takes the lead", listOf(phone("a", local = true), phone("b", thermal = 2)), ab, mapOf("a" to listOf(STAGE, PROVER), "b" to listOf(LEAD))),
        Row("a hot Lead hands over", listOf(phone("a", thermal = 3), phone("b")), ab, mapOf("a" to listOf(STAGE, PROVER), "b" to listOf(LEAD))),
        Row("a hot Lead with the only model stays", listOf(phone("a", thermal = 4), phone("b", brain = null)), ab, ab),
        Row("a low Lead on a charger stays", listOf(phone("a", battery = 5, charging = true), phone("b")), ab, ab),
        Row("a Lead that gives no battery reading is not low", listOf(phone("a", battery = -1), phone("b")), ab, ab),
        Row("both hot: nothing moves", listOf(phone("a", thermal = 3), phone("b", thermal = 3)), ab, ab),
        Row("a hot second phone still tests", listOf(phone("a"), phone("b", thermal = 4)), ab, ab),
        Row("a hot Prover swaps with the Stage", listOf(phone("a"), phone("b", thermal = 3), phone("c")), abc, mapOf("a" to listOf(LEAD), "b" to emptyList(), "c" to listOf(STAGE, PROVER))),
        Row("a Stage in the background gives way", listOf(phone("a"), phone("b"), phone("c", foreground = false)), abc, mapOf("a" to listOf(LEAD), "b" to listOf(STAGE, PROVER), "c" to listOf(HELPER))),
        Row("a second phone in the background does not test while the Lead is in front", listOf(phone("a", 12_000), phone("b", 8_000, foreground = false)), emptyMap(), mapOf("a" to listOf(LEAD, STAGE, PROVER), "b" to listOf(HELPER))),
        Row("with the Lead in the background too, the second phone still tests", listOf(phone("a", 12_000, foreground = false), phone("b", 8_000, foreground = false)), emptyMap(), mapOf("a" to listOf(LEAD), "b" to listOf(STAGE, PROVER))),
        Row("the Prover left", listOf(phone("a"), phone("c")), abc, mapOf("a" to listOf(LEAD), "c" to listOf(STAGE, PROVER))),
        Row("a Lead that will soon be hot hands over", listOf(phone("a", headroom = 0.95f), phone("b")), ab, mapOf("a" to listOf(STAGE, PROVER), "b" to listOf(LEAD))),
        Row("a Lead with room below the limit stays", listOf(phone("a", headroom = 0.85f), phone("b")), ab, ab),
        Row("a phone that will soon be hot does not lead a new crew", listOf(phone("a", 16_000, headroom = 0.95f), phone("b", 6_000)), emptyMap(), mapOf("a" to listOf(STAGE, PROVER), "b" to listOf(LEAD))),
        Row("a hot Lead hands over to a warm phone that never rested", listOf(phone("a", thermal = 3), phone("b", headroom = 0.8f)), ab, mapOf("a" to listOf(STAGE, PROVER), "b" to listOf(LEAD))),
        Row("a phone that cooled a little does not win the lead back", listOf(phone("a", headroom = 0.8f), phone("b", thermal = 3)), mapOf("a" to listOf(STAGE, PROVER), "b" to listOf(LEAD)), mapOf("a" to listOf(STAGE, PROVER), "b" to listOf(LEAD)), resting = setOf("a")),
        Row("a phone that cooled well wins the lead back", listOf(phone("a", headroom = 0.6f), phone("b", thermal = 3)), mapOf("a" to listOf(STAGE, PROVER), "b" to listOf(LEAD)), ab, resting = setOf("a")),
    )

    @Test fun table() = rows.forEach { assertEquals(it.want, assignRoles(it.now, it.before, it.resting), it.name) }

    @Test fun `a phone rests after it lost a role while tired, until it is fresh`() {
        val moved = mapOf("a" to listOf(STAGE, PROVER), "b" to listOf(LEAD))
        fun of(vararg s: NodeStatus) = s.associateBy { it.node }
        assertEquals(setOf("a"), restingAfter(emptySet(), of(phone("a", thermal = 3), phone("b")), ab, moved), "lost the lead while hot")
        assertEquals(setOf("a"), restingAfter(emptySet(), of(phone("a", headroom = 0.95f), phone("b")), ab, moved), "lost it while soon hot")
        assertEquals(emptySet(), restingAfter(emptySet(), of(phone("a"), phone("b")), ab, moved), "lost it for another reason")
        assertEquals(emptySet(), restingAfter(emptySet(), of(phone("a", thermal = 3), phone("b")), ab, ab), "hot, but kept its role")
        assertEquals(setOf("a"), restingAfter(setOf("a"), of(phone("a", headroom = 0.8f), phone("b")), moved, moved), "cooled a little")
        assertEquals(emptySet(), restingAfter(setOf("a"), of(phone("a", headroom = 0.6f), phone("b")), moved, moved), "cooled well")
        assertEquals(emptySet(), restingAfter(setOf("a"), of(phone("a", battery = -1, headroom = 0.6f), phone("b")), moved, moved), "no battery reading does not keep it resting")
    }

    @Test fun `roles do not swing when heat hovers at the limit`() {
        var roles = assignRoles(listOf(phone("a", 12_000), phone("b", 8_000), phone("c", 6_000)))
        val leads = ArrayList<String>()
        val seen = HashSet<Map<String, List<Role>>>()
        var resting = emptySet<String>()
        for (heat in listOf(2, 3, 2, 3, 2, 3, 2, 3)) {
            val now = listOf(phone("a", 12_000, thermal = heat), phone("b", 8_000, thermal = heat), phone("c", 6_000))
            val next = assignRoles(now, roles, resting)
            resting = restingAfter(resting, now.associateBy { it.node }, roles, next)
            roles = next
            leads += roles.entries.first { LEAD in it.value }.key
            seen += roles
        }
        assertEquals(listOf("a") + List(7) { "c" }, leads)
        assertTrue(seen.size <= 2, "roles moved ${seen.size - 1} times")
    }

    @Test fun `roles do not swing when the forecast hovers at the limit`() {
        var roles = assignRoles(listOf(phone("a", 12_000), phone("b", 8_000), phone("c", 6_000)))
        val leads = ArrayList<String>()
        val seen = HashSet<Map<String, List<Role>>>()
        var resting = emptySet<String>()
        for (h in listOf(0.85f, 0.95f, 0.85f, 0.95f, 0.85f, 0.95f, 0.85f, 0.95f)) {
            val now = listOf(phone("a", 12_000, headroom = h), phone("b", 8_000, headroom = h), phone("c", 6_000))
            val next = assignRoles(now, roles, resting)
            resting = restingAfter(resting, now.associateBy { it.node }, roles, next)
            roles = next
            leads += roles.entries.first { LEAD in it.value }.key
            seen += roles
        }
        assertEquals(listOf("a") + List(7) { "c" }, leads)
        assertTrue(seen.size <= 2, "roles moved ${seen.size - 1} times")
    }

    @Test fun `steady input gives steady roles`() {
        val crew = listOf(phone("a"), phone("b"), phone("c"), phone("d"))
        val first = assignRoles(crew)
        assertEquals(first, assignRoles(crew.shuffled(), first))
    }

    @Test fun `exactly one of two Leads outranks the other`() {
        val all = listOf(phone("a"), phone("b"), phone("c", brain = null), phone("d", thermal = 4), phone("e", local = true))
        for (x in all) for (y in all) if (x !== y) assertTrue(outranks(x, y) != outranks(y, x))
    }
}
