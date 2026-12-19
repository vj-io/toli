package dev.toli.core.prove

import dev.toli.core.NodeId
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
    /** The accessibility rules on a fresh load of the app. Null when the driver cannot measure them. */
    suspend fun a11y(): A11y? = null
}

/**
 * Toli is not in front on this phone, so nothing it measures would be true. Says nothing about the app: the test waits, or runs on another phone.
 * [node] is the phone that said so, when it is not this one.
 */
class NoScreen(val node: NodeId? = null) : Exception(WORDS) {
    companion object { const val WORDS = "Toli is not on this phone's screen, so it cannot test the app." }
}

data class LoadReport(val loadMs: Long, val consoleErrors: List<String>)
class Outcome(val result: CheckResult, val shot: ByteArray?, val consoleErrors: List<String>)
