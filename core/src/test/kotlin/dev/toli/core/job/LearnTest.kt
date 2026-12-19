package dev.toli.core.job

import dev.toli.core.agent.Prompts
import dev.toli.core.crew.Crew
import dev.toli.core.crew.NodeStatus
import dev.toli.core.crew.Role
import dev.toli.core.crew.assignRoles
import dev.toli.core.ToliJson
import dev.toli.core.link.CrewMsg
import dev.toli.core.sha256
import dev.toli.core.store.FileLearnStore
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun status(id: String) = NodeStatus(id, id, "X", 8_000, 4_000, 80, false, 0, brain = "m")
private fun crew(vararg ids: String): Crew = assignRoles(ids.map(::status)).let { roles ->
    Crew(roles.entries.first { Role.LEAD in it.value }.key, roles, ids.associateWith(::status))
}
private val S = Prompts.STRATEGIES
private const val MAX_COUNT_FOR_TEST = 1_000_000
/** The link refuses message text over MAX_JSON (link/Lanes.kt, 4 MiB); a full table must stay well below it. */
private const val MAX_MESSAGE_FOR_TEST = 60_000

class LearnTest {
    // ---- The bandit ----

    @Test fun `the same seed and counts give the same order, on any phone`() {
        val prior = mapOf(S[0] to Arm(3, 1), S[2] to Arm(0, 4))
        assertEquals(thompson(S, prior, 42), thompson(S, prior, 42))
        assertEquals(S.toSet(), thompson(S, prior, 42).toSet(), "every strategy once")
        assertTrue((1L..50L).map { thompson(S, prior, it) }.toSet().size > 1, "other seeds give other orders")
        val two = crew("a", "b")
        assertEquals(lanes(two, 2, prior, "j1|2|v"), lanes(two, 2, prior, "j1|2|v"), "lanes are a pure function of crew, round, seed and counts")
        assertEquals(seedOf("j1|2|v", prior), seedOf("j1|2|v", prior.toList().reversed().toMap()), "map order does not change the seed")
        assertNotEquals(seedOf("j1|2|v", prior), seedOf("j1|2|v", prior + (S[1] to Arm(1, 0))), "new counts give a new draw")
    }

    @Test fun `lanes get distinct strategies, and without learning the old round robin`() {
        val prior = mapOf(S[1] to Arm(5, 0))
        repeat(50) { seed -> lanes(crew("a", "b", "c"), 1, prior, "j$seed").let { l -> assertEquals(3, l.map { it.strategy }.distinct().size) } }
        assertEquals(listOf(S[1], S[2]), lanes(crew("a"), 2).map { it.strategy }, "no counts given: round robin, as before")
    }

    @Test fun `a strategy that keeps winning leads most races`() {
        val prior = mapOf(S[3] to Arm(12, 1), S[0] to Arm(1, 12), S[1] to Arm(1, 12), S[2] to Arm(1, 12))
        val first = (1..1_000).count { lanes(crew("a"), 1, prior, "j$it")[0].strategy == S[3] }
        assertTrue(first > 900, "the winner went first in $first of 1000")
    }

    @Test fun `a strategy that never won is still tried sometimes`() {
        val prior = mapOf(S[0] to Arm(0, 10), S[1] to Arm(3, 3), S[2] to Arm(3, 3), S[3] to Arm(3, 3))
        val tried = (1..2_000).count { seed -> lanes(crew("a"), 1, prior, "j$seed").any { it.strategy == S[0] } }
        assertTrue(tried in 1..1_000, "the loser was in a lane in $tried of 2000 races")
        val rng = java.util.Random(7) // one generator: java.util.Random seeded 1, 2, 3... gives correlated first draws, which is why lanes seed from a hash
        val beta = (1..20_000).map { beta(rng, 1.0, 11.0) }
        assertTrue(beta.all { it > 0.0 && it < 1.0 } && beta.average() in 0.078..0.089, "Beta(1, 11) has mean 1/12: ${beta.average()}")
    }

    // ---- Rewards from the log ----

    private val c1 = Check("c1", "one", steps = listOf(Step.ExpectVisible("a")))
    private fun app(text: String) = AppBundle(mapOf("index.html" to text))
    private val v0 = app("zero"); private val v1 = app("one"); private val v2 = app("two")
    private fun proof(b: AppBundle, pass: Boolean) = JobEvent.Proved(Proof(b.hash, "a", "X", listOf(CheckResult("c1", pass)), Metrics(1)))
    private fun built(b: AppBundle, round: Int, lane: Int) = JobEvent.Built(b.hash, b, "a", "", "m", 1, round, lane)

    /** One job with two rounds: in round 1 both lanes fail and the better is kept, in round 2 lane 1 passes and wins. [lead] writes every line. */
    private fun log(lead: String = "a", job: String = "j1"): List<LogEntry> {
        val events = listOf(
            JobEvent.Pinned("make it", sha256("make it")), JobEvent.ChecksReady(lead, emptyList(), listOf(c1), "m", 1),
            JobEvent.Built(v0.hash, v0, lead, "", "m", 1), proof(v0, false),
            JobEvent.RaceStarted(1, v0.hash, listOf(Lane(0, lead, S[0]), Lane(1, lead, S[1]))),
            built(v1, 1, 0), proof(v1, false), built(v2, 1, 1), proof(v2, false),
            JobEvent.FixKept(1, v0.hash, -1, lead),
            JobEvent.RaceStarted(2, v0.hash, listOf(Lane(0, lead, S[1]), Lane(1, lead, S[2]), Lane(2, lead, S[3]))),
            built(v1, 2, 0), proof(v1, false), built(v2, 2, 1), proof(v2, true),
            JobEvent.FixKept(2, v2.hash, 1, lead),
        )
        return events.fold(emptyList()) { l, ev -> l + LogEntry(job, l.size, 0, 5, lead, l.lastOrNull()?.hash ?: genesis(job), ev) }
    }

    @Test fun `a kept passing fix wins, tested fixes lose, untested lanes count nothing`() {
        val races = raceOutcomes(log(), "a")
        assertEquals(2, races.size)
        assertEquals(listOf(S[0] to false, S[1] to false), races[0].second, "round 1: nothing passed, so the kept version won nothing")
        assertEquals(listOf(S[1] to false, S[2] to true), races[1].second, "round 2: lane 2 was never tested")
        val m = LearnMemory().record("a", races)
        assertEquals(Tally(2, mapOf(S[0] to Arm(0, 1), S[1] to Arm(0, 2), S[2] to Arm(1, 0))), m.learned.by["a"])
        assertEquals(mapOf(S[0] to Arm(0, 1), S[1] to Arm(0, 2), S[2] to Arm(1, 0)), m.learned.prior())
    }

    @Test fun `replaying a log counts each race once`() {
        val once = LearnMemory().record("a", raceOutcomes(log(), "a"))
        assertEquals(once, once.record("a", raceOutcomes(log(), "a")), "the same log again")
        assertEquals(once, once.record("a", raceOutcomes(log().take(10), "a")), "a shorter copy of it")
        val twoJobs = once.record("a", raceOutcomes(log(job = "j2"), "a"))
        assertEquals(4, twoJobs.learned.races, "another job's races count")
    }

    @Test fun `only the phone that closed a race counts it, so a shared log is not counted twice`() {
        assertEquals(emptyList(), raceOutcomes(log(lead = "a"), "b"))
        val retry = log() + LogEntry("j1", 16, 0, 5, "a", log().last().hash, JobEvent.Stopped("x"))
        assertEquals(2, raceOutcomes(retry, "a").size)
    }

    // ---- Federated merge ----

    private val a = Learned(mapOf("a" to Tally(3, mapOf(S[0] to Arm(2, 1)))))
    private val b = Learned(mapOf("b" to Tally(1, mapOf(S[0] to Arm(0, 1), S[1] to Arm(1, 0)))))
    private val aLater = Learned(mapOf("a" to Tally(4, mapOf(S[0] to Arm(2, 2)))))

    @Test fun `the merge is commutative, associative and idempotent`() {
        assertEquals(a.merge(b), b.merge(a))
        assertEquals(a.merge(b).merge(aLater), a.merge(b.merge(aLater)))
        assertEquals(a.merge(b), a.merge(b).merge(b).merge(a))
        assertEquals(aLater, a.merge(aLater), "a newer row of the same phone replaces the older, never adds to it")
    }

    @Test fun `exchanging counts again and again never counts a race twice`() {
        var onA = a; var onB = b
        repeat(5) { onA = onA.merge(onB, "a"); onB = onB.merge(onA, "b") }
        assertEquals(onA, onB)
        assertEquals(4, onA.races)
        assertEquals(mapOf(S[0] to Arm(2, 2), S[1] to Arm(1, 0)), onA.prior())
        val viaC = Learned().merge(onA, "c").merge(onB, "c")
        assertEquals(onA, viaC, "a third phone that hears both gets the same, not double")
    }

    @Test fun `a phone keeps its own row and refuses unusable counts from others`() {
        val forged = Learned(mapOf("a" to Tally(99, mapOf(S[0] to Arm(99, 0)))))
        assertEquals(a, a.merge(forged, "a"), "nobody else writes this phone's row")
        val junk = Learned(mapOf("b" to Tally(-5, mapOf(S[0] to Arm(-1, 2), "rm -rf" to Arm(9, 0)))))
        assertEquals(Learned(mapOf("b" to Tally(0, mapOf(S[0] to Arm(0, 2))))), junk.clean(S.toSet()))
        val many = Learned((1..100).associate { "p$it" to Tally(1) })
        assertEquals(MAX_ORIGINS, many.clean(S.toSet()).by.size)
    }

    @Test fun `new phones join the table only while it has room, so a peer cannot grow it beat after beat`() {
        var table = a
        repeat(10) { beat -> table = table.merge(Learned((1..MAX_ORIGINS).associate { "p$beat-$it" to Tally(1) }).clean(S.toSet()), "a") }
        assertEquals(MAX_ORIGINS, table.by.size)
        assertEquals(a.by["a"], table.by["a"], "this phone's own row stays")
        val known = table.by.keys.first { it != "a" }
        assertEquals(5, table.merge(Learned(mapOf(known to Tally(5))), "a").by.getValue(known).races, "a known phone's row still updates")
    }

    @Test fun `the counts ride the status message, which an older build reads by skipping the field`() {
        val full = Learned((1..MAX_ORIGINS).associate { "%016x".format(it) to Tally(MAX_COUNT_FOR_TEST, S.associateWith { Arm(MAX_COUNT_FOR_TEST, MAX_COUNT_FOR_TEST) }) })
        val status = NodeStatus("a", "a", "X", 1, 1, 80, false, 0, learned = full)
        val wire = ToliJson.encodeToString(CrewMsg.serializer(), CrewMsg.Status(status))
        println("status with a full table: ${wire.length} characters") // reported in the hand-back
        assertTrue(wire.length < MAX_MESSAGE_FOR_TEST, "${wire.length}")
        assertEquals(CrewMsg.Status(status), ToliJson.decodeFromString(CrewMsg.serializer(), wire))
        val plain = ToliJson.encodeToString(CrewMsg.serializer(), CrewMsg.Status(status.copy(learned = null)))
        assertTrue("learned" !in plain, "a phone that does not learn sends what it sent before")
        val future = plain.replace("\"node\":\"a\"", "\"node\":\"a\",\"somethingNew\":{\"x\":1}")
        assertTrue("somethingNew" in future)
        assertEquals(CrewMsg.Status(status.copy(learned = null)), ToliJson.decodeFromString(CrewMsg.serializer(), future), "a field this build does not know is skipped, as an older build skips learned")
    }

    @Test fun `the card names the strategy with the best record`() {
        val l = a.merge(b)
        val best = assertIs<Best>(l.best(S))
        assertEquals(Best(4, S[1], 1, 1), best, "1 of 1 has the higher Beta mean (2/3) than 2 of 4 (1/2)")
        assertNull(Learned().best(S), "nothing learned yet")
    }

    // ---- Store ----

    @Test fun `the file store keeps the counts and the ledger, and a broken file means nothing learned`() {
        val dir = Files.createTempDirectory("learn").toFile()
        val m = LearnMemory().record("a", raceOutcomes(log(), "a")).copy(learned = LearnMemory().record("a", raceOutcomes(log(), "a")).learned.merge(b, "a"))
        FileLearnStore(dir).save(m)
        assertEquals(m, FileLearnStore(dir).load())
        dir.resolve("learned.json").writeText("{not json")
        assertNull(FileLearnStore(dir).load())
        assertNull(FileLearnStore(Files.createTempDirectory("none").toFile()).load())
    }

    @Test fun `nextStep draws its lanes from the counts it is given`() {
        val failed = log().take(4).fold(JobView("j1")) { v, e -> v + e }
        val prior = mapOf(S[3] to Arm(40, 0))
        val race = assertIs<Next.StartRace>(nextStep(failed, crew("a"), prior = prior))
        assertEquals(S[3], race.lanes[0].strategy)
        assertEquals(race, nextStep(failed, crew("a"), prior = prior), "and the same again on any phone with the same counts")
    }
}
