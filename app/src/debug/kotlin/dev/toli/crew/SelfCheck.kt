package dev.toli.crew

import dev.toli.core.crew.Role
import dev.toli.crew.ui.JobUi
import dev.toli.crew.ui.Phase
import dev.toli.crew.ui.Screen
import dev.toli.crew.ui.brokenAt
import dev.toli.crew.ui.bugsFixed
import dev.toli.crew.ui.finalProofs
import dev.toli.crew.ui.lastLines
import dev.toli.crew.ui.moves
import dev.toli.crew.ui.number
import dev.toli.crew.ui.plainId
import dev.toli.crew.ui.proven
import dev.toli.crew.ui.roleNow
import dev.toli.crew.ui.screenFor
import dev.toli.crew.ui.workers

/** Checks the rules in Derive.kt on the phone. Each line names the rule; the list of failures is what the gallery shows. */
fun selfCheck(): Pair<Int, List<String>> {
    val bad = mutableListOf<String>()
    var run = 0
    fun <T> same(rule: String, want: T, got: T) { run++; if (want != got) bad += "$rule: expected $want, got $got" }
    fun state(name: String) = Samples.all.getValue(name).state
    fun job(name: String): JobUi = state(name).job!!

    mapOf(
        "home" to Screen.HOME, "job_checks" to Screen.JOB, "job_solo" to Screen.JOB, "job_proving" to Screen.JOB, "job_fixing" to Screen.JOB, "job_follow" to Screen.JOB,
        "prover_solo" to Screen.PROVER, "prover_running" to Screen.PROVER, "stage_live" to Screen.STAGE, "stage_empty" to Screen.STAGE, "stage_proven" to Screen.STAGE,
        "card_proven" to Screen.CARD, "card_stopped" to Screen.CARD,
    ).forEach { (name, screen) -> same("screen for $name", screen, screenFor(state(name))) }
    same("a phone that shows and tests shows the app between tests", Screen.STAGE, screenFor(state("prover_running").run { copy(job = job!!.copy(phase = Phase.FIX)) }))

    same("the prover writes the checks", listOf(O), workers(state("job_checks")))
    same("the lead writes the code", listOf(A), workers(state("job_writing")))
    same("only lanes without a score still work", listOf(A), workers(state("job_fixing")))
    same("nobody works after the end", emptyList(), workers(state("card_proven")))
    same("one phone does everything", listOf(A), workers(state("prover_solo")))
    same("a solo phone is drawn as tester while it tests", Role.PROVER, roleNow(listOf(Role.LEAD, Role.STAGE, Role.PROVER), Phase.PROVE))

    same("work goes from lead to prover", listOf("L" to "P"), moves(listOf("L"), listOf("P"), "L"))
    same("a fix race starts at the prover and fans out", listOf("P" to "L", "P" to "H"), moves(listOf("P"), listOf("L", "H"), "L"))
    same("the last result goes back to the lead", listOf("P" to "L"), moves(listOf("P"), emptyList(), "L"))
    same("nothing moves when nothing changed", emptyList(), moves(listOf("L"), listOf("L"), "L"))
    same("nothing moves on one phone", emptyList(), moves(listOf("L"), emptyList(), "L"))

    same("a bug counts only when the final version passes that check", listOf("Each person owes an equal share"), bugsFixed(job("card_two")).map { it.title })
    same("a failed job fixed nothing", 0, bugsFixed(job("card_stopped")).size)
    same("only proofs of the final version count", listOf(O, A), finalProofs(job("card_two")).map { it.by })
    same("proven needs a passing proof of this version", true, proven(job("card_proven")))
    same("done without a proof is not proven", false, proven(job("card_proven").copy(proofs = emptyList())))
    same("a proof of another version proves nothing", false, proven(job("card_proven").copy(version = "another")))
    same("a whole log is whole", null, brokenAt(job("log").log))
    same("a missing line is found", 4, brokenAt(job("log_broken").log))
    same("a changed line is found", 4, brokenAt(job("log").log.toMutableList().also { it[3] = it[3].copy(at = 1) }))

    same("numbers lose empty decimals", listOf("750", "0.5", "1500", "0"), listOf(750.0, 0.5, 1500.0, 0.0).map(::number))
    same("ids read as words", "owes 2", plainId("owes#2"))
    same("the code tail keeps the last lines", "c\nd", lastLines("a\nb\nc\nd", 2))
    same("a short code tail is kept whole", "a\nb", lastLines("a\nb", 12))
    same("an empty code tail is empty", "", lastLines("", 12))
    return run to bad
}
