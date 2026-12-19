package dev.toli.core.crew

import dev.toli.core.ToliJson
import dev.toli.core.crew.Role.HELPER
import dev.toli.core.crew.Role.LEAD
import dev.toli.core.crew.Role.PROVER
import dev.toli.core.crew.Role.STAGE
import dev.toli.core.link.CrewMsg
import kotlinx.serialization.encodeToString
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val E2B = "gemma-4-E2B on this phone"
private const val E4B = "gemma-4-E4B on this phone"

private fun phone(
    id: String, brain: String? = "codex", local: Boolean = false, free: Int = 3_000, battery: Int = 80, charging: Boolean = false,
    thermal: Int = 0, headroom: Float? = 0.2f, foreground: Boolean = true, tps: Float? = null, firstMs: Int? = null,
    trend: List<Float> = emptyList(), rtt: Int? = null, w: Int = 1080, h: Int = 2400, density: Float = 2.625f,
) = NodeStatus(
    id, "Phone $id", "X", 8_000, free, battery, charging, thermal, headroom, brain, local, w, h, density, foreground,
    tps = tps, firstTokenMs = firstMs, headroomTrend = trend, leadRttMs = rtt,
)

class FitTest {
    private val cloudLead = phone("lead")

    /** Each row: the role, a phone, and the same phone made better in one factor. The better one must score higher. */
    private val better = listOf(
        Triple(LEAD, phone("a", local = true, brain = E2B, tps = 5f), phone("a", local = true, brain = E2B, tps = 15f)),
        Triple(LEAD, phone("a", local = true, brain = E2B, firstMs = 8_000), phone("a", local = true, brain = E2B, firstMs = 1_000)),
        Triple(LEAD, phone("a", free = 500), phone("a", free = 2_500)),
        Triple(LEAD, phone("a", headroom = 0.8f), phone("a", headroom = 0.2f)),
        Triple(LEAD, phone("a", headroom = 0.5f, trend = listOf(0.2f, 0.5f)), phone("a", headroom = 0.5f, trend = listOf(0.5f, 0.5f))),
        Triple(LEAD, phone("a", battery = 20), phone("a", battery = 90)),
        Triple(LEAD, phone("a", battery = 20), phone("a", battery = 20, charging = true)),
        Triple(PROVER, phone("a", brain = null), phone("a", brain = E2B, local = true)),
        Triple(PROVER, phone("a", brain = E4B, local = true), phone("a", brain = "qwen-3 on this phone", local = true)),
        Triple(PROVER, phone("a", rtt = 150), phone("a", rtt = 20)),
        Triple(PROVER, phone("a", free = 300), phone("a", free = 3_000)),
        Triple(STAGE, phone("a", w = 720, h = 1600, density = 2.625f), phone("a", w = 1080, h = 2400, density = 2.625f)),
        Triple(STAGE, phone("a", rtt = 190), phone("a", rtt = 10)),
        Triple(STAGE, phone("a", battery = 10), phone("a", battery = 90)),
        Triple(HELPER, phone("a", local = true, brain = E2B, tps = 4f), phone("a", local = true, brain = E2B, tps = 18f)),
        Triple(HELPER, phone("a", thermal = 2, headroom = null), phone("a", thermal = 0, headroom = null)),
    )

    @Test fun eachFactorMovesItsRoleTheRightWay() {
        val lead = phone("lead", brain = E4B, local = true) // the prover's independence is measured against this model
        for ((role, worse, good) in better) {
            val a = fit(role, worse, lead).score; val b = fit(role, good, lead).score
            assertTrue(b > a, "$role: $good should beat $worse, got $b against $a")
        }
    }

    @Test fun everyScoreIsBetweenZeroAndOne() {
        val extremes = listOf(
            phone("a", brain = null, free = 0, battery = 0, thermal = 6, headroom = 3f, trend = listOf(0f, 3f), rtt = 5_000, w = 0, h = 0),
            phone("b", free = 99_999, battery = 100, charging = true, headroom = 0f, tps = 999f, firstMs = 0, rtt = 0, w = 4000, h = 9000, density = 1f),
        )
        for (s in extremes) for (role in Role.entries) assertTrue(fit(role, s, cloudLead).score in 0f..1f, "$role $s")
    }

    @Test fun theSameInputGivesTheSameAnswer() {
        val crew = listOf(phone("a", local = true, brain = E2B, tps = 9f), phone("b", headroom = 0.6f), phone("c", rtt = 40, foreground = false))
        val once = shadowRoles(crew, emptyMap())
        assertEquals(once, shadowRoles(crew, emptyMap()))
        assertEquals(once, shadowRoles(crew.reversed(), emptyMap()), "every phone must reach the same answer whatever order it heard the statuses in")
    }

    @Test fun theWhyNamesTheTopFactor() {
        assertEquals(Factor.SCREEN, fit(STAGE, phone("a", w = 1440, h = 3200, density = 3.5f, battery = 30, free = 500), cloudLead).top)
        assertEquals(Factor.SPEED, fit(LEAD, phone("a"), cloudLead).top) // a cloud model counts as fast until measured
        assertEquals(Factor.INDEPENDENCE, fit(PROVER, phone("a", brain = E2B, local = true), cloudLead).top)
        assertEquals(Factor.COOL, fit(HELPER, phone("a", brain = E2B, local = true, tps = 2f, free = 300, firstMs = 9_000, headroom = 0f), cloudLead).top)
    }

    @Test fun aRisingHeadroomIsAPositiveTrend() {
        assertTrue(rise(listOf(0.2f, 0.3f, 0.5f)) > 0f)
        assertEquals(0f, rise(listOf(0.5f, 0.3f)))
        assertEquals(0f, rise(listOf(0.4f)))
        assertEquals(0f, rise(emptyList()))
    }

    // ---- Shadow picks ----

    @Test fun onePhoneGetsEveryRole() {
        assertEquals(mapOf("a" to listOf(LEAD, STAGE, PROVER)), shadowRoles(listOf(phone("a", brain = null)), emptyMap()).roles)
    }

    @Test fun aHotPhoneLosesTheLeadAndACoolCloudPhoneTakesIt() {
        val s = shadowRoles(listOf(phone("a", headroom = 0.95f), phone("b", headroom = 0.1f)), mapOf("a" to listOf(LEAD), "b" to listOf(STAGE, PROVER)))
        assertEquals(listOf(LEAD), s.roles["b"])
    }

    @Test fun aCloudModelLeadsBeforeAFasterPhoneModel() {
        val s = shadowRoles(listOf(phone("a", brain = E2B, local = true, tps = 20f, firstMs = 500), phone("b", headroom = 0.6f, free = 800)), emptyMap())
        assertEquals(listOf(LEAD), s.roles["b"])
    }

    @Test fun aChallengerNeedsAClearMargin() {
        val now = mapOf("a" to listOf(LEAD), "b" to listOf(STAGE, PROVER))
        // b is cooler than the holder, beyond a tie (0.08 better) but not by the margin: not enough to take the lead.
        assertEquals(listOf(LEAD), shadowRoles(listOf(phone("a", headroom = 0.5f), phone("b", headroom = 0.1f)), now).roles["a"])
        // Much better: b takes it.
        assertEquals(listOf(LEAD), shadowRoles(listOf(phone("a", headroom = 0.85f, free = 500, battery = 20), phone("b", headroom = 0f)), now).roles["b"])
    }

    @Test fun aTieWithNoHolderGoesToMoreFreeMemoryThenTheLowerId() {
        assertEquals(listOf(LEAD), shadowRoles(listOf(phone("a", free = 2_000), phone("b", free = 2_100)), emptyMap()).roles["b"])
        assertEquals(listOf(LEAD), shadowRoles(listOf(phone("b"), phone("a")), emptyMap()).roles["a"])
    }

    @Test fun theHardRulesStay() {
        // A phone in the background neither tests nor shows; a tired phone neither leads, shows nor helps.
        val s = shadowRoles(listOf(phone("a"), phone("b", foreground = false, w = 1440, h = 3200), phone("c"), phone("d", thermal = 3)), emptyMap())
        assertTrue(s.roles.getValue("b").none { it == PROVER || it == STAGE })
        assertEquals(emptyList(), s.roles["d"])
        assertTrue(LEAD !in s.roles.getValue("d"))
        // The only phone with a model leads, however poor its score.
        assertEquals(listOf(LEAD), shadowRoles(listOf(phone("a", brain = null), phone("b", headroom = 0.85f, free = 100, battery = 20)), emptyMap()).roles["b"])
    }

    @Test fun aRestingPhoneMustBeFreshToWinARoleBack() {
        // b lost the lead while hot. It now scores far better than a, but its thermal status is still 2: like assignRoles, it waits.
        val now = mapOf("a" to listOf(LEAD), "b" to listOf(STAGE, PROVER))
        val crew = listOf(phone("a", headroom = 0.85f, free = 500, battery = 20), phone("b", thermal = 2, headroom = 0f))
        assertEquals(listOf(LEAD), shadowRoles(crew, now).roles["b"], "not resting: the better score takes the lead")
        assertEquals(listOf(STAGE, PROVER), shadowRoles(crew, now, setOf("b")).roles["b"])
        // Clearly fresh again (status 1 or less): it may.
        assertEquals(listOf(LEAD), shadowRoles(crew.map { if (it.node == "b") it.copy(thermal = 1) else it }, now, setOf("b")).roles["b"])
    }

    @Test fun theProverPrefersADifferentModelFromTheLead() {
        val s = shadowRoles(listOf(phone("lead"), phone("b", brain = null), phone("c", brain = E2B, local = true)), emptyMap())
        assertEquals(listOf(PROVER), s.roles["c"])
        assertEquals(listOf(STAGE), s.roles["b"])
    }

    @Test fun differsComparesWithTheRealRoles() {
        val statuses = listOf(phone("a", headroom = 0.95f), phone("b", headroom = 0.1f))
        val real = assignRoles(statuses) // a is hot, so b leads under both rules
        assertEquals(false, shadowRoles(statuses, emptyMap()).differs(real))
        assertEquals(true, shadowRoles(statuses, emptyMap()).differs(mapOf("a" to listOf(LEAD), "b" to listOf(STAGE, PROVER))))
    }

    /** The new measurements reach the shadow score only: today's roles must not move because of them. */
    @Test fun theNewMeasurementsDoNotChangeTodaysRoles() {
        val r = Random(19)
        repeat(50) {
            val crew = (0 until r.nextInt(1, 5)).map { i ->
                NodeStatus(
                    "n$i", "P$i", "X", r.nextInt(3_000, 16_000), r.nextInt(0, 6_000), r.nextInt(-1, 101), r.nextBoolean(), r.nextInt(0, 5),
                    if (r.nextBoolean()) r.nextFloat() else null, listOf(null, "codex", E2B).random(r), r.nextBoolean(), foreground = r.nextInt(4) > 0,
                )
            }
            val filled = crew.map {
                it.copy(tps = r.nextFloat() * 30, storedTps = r.nextFloat() * 30, firstTokenMs = r.nextInt(20_000),
                    headroomTrend = List(6) { r.nextFloat() }, leadRttMs = r.nextInt(300))
            }
            val before = crew.associate { it.node to listOf(LEAD, PROVER, STAGE, HELPER).filter { _ -> r.nextInt(3) == 0 } }
            assertEquals(assignRoles(crew, before), assignRoles(filled, before))
            assertEquals(assignRoles(crew), assignRoles(filled))
        }
    }

    // ---- On the wire: no PROTOCOL change ----

    @Test fun aStatusFromAnOlderPhoneStillReads() {
        val old = """{"t":"status","status":{"node":"a","name":"A","model":"X","ramMb":8000,"freeMb":3000,"batteryPct":50,"charging":false,"thermal":0}}"""
        val s = (ToliJson.decodeFromString<CrewMsg>(old) as CrewMsg.Status).status
        assertEquals(null, s.tps); assertEquals(emptyList(), s.headroomTrend); assertEquals(null, s.leadRttMs)
        assertEquals(0.5f, factors(s.copy(brain = E2B, brainIsLocal = true), null).getValue(Factor.SPEED), "a phone model of unknown speed counts as middling")
    }

    @Test fun aStatusWithFieldsThisPhoneDoesNotKnowStillReads() {
        val sent = ToliJson.encodeToString<CrewMsg>(CrewMsg.Status(phone("a", tps = 12f, trend = listOf(0.1f, 0.2f), rtt = 30)))
        val newer = sent.replace("\"node\":", "\"comesLater\":1,\"node\":")
        assertEquals(phone("a", tps = 12f, trend = listOf(0.1f, 0.2f), rtt = 30), (ToliJson.decodeFromString<CrewMsg>(newer) as CrewMsg.Status).status)
    }
}
