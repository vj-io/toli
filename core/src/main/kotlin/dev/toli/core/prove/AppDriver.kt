package dev.toli.core.prove

import dev.toli.core.job.AppBundle
import dev.toli.core.job.Check
import dev.toli.core.job.CheckResult
import dev.toli.core.job.Metrics

/** Runs a generated app in a sandbox on a real screen and operates it. The Android side implements this with a WebView. */
interface AppDriver {
    /** Loads a fresh copy with empty storage. Throws if the page never finishes loading. */
    suspend fun load(bundle: AppBundle): LoadReport
    /** Runs one check from a fresh load. Never throws for a failed expectation; that is a failed result. */
    suspend fun run(check: Check): Outcome
    suspend fun screenshot(): ByteArray
    suspend fun metrics(): Metrics
}

data class LoadReport(val loadMs: Long, val consoleErrors: List<String>)
class Outcome(val result: CheckResult, val shot: ByteArray?, val consoleErrors: List<String>)
