package dev.toli.core.prove

import dev.toli.core.Hash
import dev.toli.core.NodeId
import dev.toli.core.job.AppBundle
import dev.toli.core.job.Check
import dev.toli.core.job.CheckResult
import dev.toli.core.job.Metrics
import dev.toli.core.job.Proof
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

/**
 * Runs [checks] on this phone and returns what happened. Never throws for anything the app does.
 * Without checks it only opens the app; such a proof can never pass, but it carries the start-up errors.
 * [version] is what the proof names; [bundle] may carry the built-in stylesheet and so hash differently.
 * [keep] stores a screenshot and returns its hash. [onResult] hears of each finished check.
 */
suspend fun AppDriver.prove(
    bundle: AppBundle, checks: List<Check>, by: NodeId, device: String, version: Hash,
    keep: (ByteArray) -> String, onResult: suspend (CheckResult, ByteArray?) -> Unit,
): Proof {
    val errors = LinkedHashSet<String>()
    val load = attempt { load(bundle) }.getOrElse { e ->
        val why = e.message?.take(200) ?: "The app did not open."
        val results = checks.map { CheckResult(it.id, false, 0, "the app opens", why) }
        results.forEach { onResult(it, null) }
        return Proof(version, by, device, results, attempt { metrics() }.getOrElse { Metrics(0) }, listOf(why))
    }
    errors += load.consoleErrors
    val results = checks.map { check ->
        val outcome = attempt { run(check) }.getOrElse { e ->
            Outcome(CheckResult(check.id, false, 0, "the check runs", e.message?.take(200) ?: "it could not run"), null, emptyList())
        }
        errors += outcome.consoleErrors
        val result = outcome.result.copy(checkId = check.id, shot = outcome.shot?.let { attempt { keep(it) }.getOrNull() } ?: outcome.result.shot)
        onResult(result, outcome.shot)
        result
    }
    val shot = if (checks.isEmpty()) null else attempt { keep(screenshot()) }.getOrNull()
    val metrics = attempt { metrics() }.getOrElse { Metrics(load.loadMs) }
    val a11y = attempt { a11y() }.getOrNull() // last, so that it cannot change anything above
    return Proof(version, by, device, results, metrics, errors.map { it.take(500) }.take(20), shot, a11y)
}

/** A driver's own time limit is a failure of the app. Every other cancellation is ours and goes on, and so does a missing screen. */
private inline fun <T> attempt(block: () -> T): Result<T> =
    runCatching(block).onFailure { if (it is NoScreen || it is CancellationException && it !is TimeoutCancellationException) throw it }
