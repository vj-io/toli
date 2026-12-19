package dev.toli.core.job

import dev.toli.core.Hash
import dev.toli.core.NodeId
import dev.toli.core.ToliJson
import dev.toli.core.prove.A11y
import dev.toli.core.prove.Strength
import dev.toli.core.sha256
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A web app as Toli builds it: file name to text. Always has "index.html". Content-addressed by [hash]. */
@Serializable
data class AppBundle(val files: Map<String, String>) {
    val hash: Hash by lazy { sha256(ToliJson.encodeToString(serializer(), AppBundle(files.toSortedMap()))) }
}

/** How a shown app looks. Unknown [accent] or [mode] values mean the defaults, see [safe]. */
@Serializable
data class Theme(val accent: String = "teal", val mode: String = "auto", val large: Boolean = false, val square: Boolean = false) {
    fun safe() = copy(
        accent = if (accent in ACCENTS) accent else "teal",
        mode = if (mode in MODES) mode else "auto",
    )
}

/** An element the app must expose as data-testid="[id]". The Lead sees these, never the expected values. */
@Serializable
data class UiId(val id: String, val kind: String, val purpose: String)

/** One acceptance check. [why] quotes the part of the request it comes from. */
@Serializable
data class Check(
    val id: String,
    val title: String,
    val why: String = "",
    val steps: List<Step>,
    val source: String = "request", // "request" or "regression"
)

/** [target] is always a test id from the UI contract. "item#2" means the second element with that id: rows count from 1. */
@Serializable
sealed interface Step {
    @Serializable @SerialName("tap") data class Tap(val target: String) : Step
    @Serializable @SerialName("type") data class Type(val target: String, val text: String) : Step
    @Serializable @SerialName("select") data class Select(val target: String, val value: String) : Step
    @Serializable @SerialName("wait") data class Wait(val ms: Int) : Step
    /** Reloads the page and keeps its storage. Proves that data is saved. */
    @Serializable @SerialName("reload") data object Reload : Step
    @Serializable @SerialName("expectText") data class ExpectText(val target: String, val contains: String) : Step
    /** Reads the first number in the element (ignores currency signs and commas). */
    @Serializable @SerialName("expectNumber") data class ExpectNumber(val target: String, val value: Double, val tolerance: Double = 0.01) : Step
    @Serializable @SerialName("expectVisible") data class ExpectVisible(val target: String) : Step
    @Serializable @SerialName("expectHidden") data class ExpectHidden(val target: String) : Step
    @Serializable @SerialName("expectCount") data class ExpectCount(val target: String, val count: Int) : Step
}

/** [got] is what the phone measured when the check failed, [page] the words that stood on the app's page then. [shot] is the blob hash of a screenshot. */
@Serializable
data class CheckResult(
    val checkId: String,
    val pass: Boolean,
    val failedStep: Int? = null,
    val expected: String? = null,
    val got: String? = null,
    val ms: Long = 0,
    val shot: Hash? = null,
    val page: String? = null,
)

@Serializable
data class Metrics(
    val loadMs: Long,
    val jsHeapKb: Long? = null,
    val appPssKb: Long? = null,
    val slowFrames: Int? = null,
    val frames: Int? = null,
    val thermalStatus: Int? = null,
    val batteryTempC: Float? = null,
    val widthPx: Int = 0,
    val heightPx: Int = 0,
    val density: Float = 1f,
)

/** One phone's verdict on one version of the app. */
@Serializable
data class Proof(
    val version: Hash,
    val by: NodeId,
    val device: String,
    val results: List<CheckResult>,
    val metrics: Metrics,
    val consoleErrors: List<String> = emptyList(),
    val shot: Hash? = null,
    /** The accessibility rules on the app's first screen; null when not measured, and then left out, so older lines keep their hash. Advisory: [pass] ignores it. */
    val a11y: A11y? = null,
    /** How many deliberately broken copies of a passing app the checks caught. Null is never written, so older proofs keep their hash. */
    val strength: Strength? = null,
) {
    val pass: Boolean get() = results.isNotEmpty() && results.all { it.pass } && consoleErrors.isEmpty()
}

@Serializable
sealed interface JobEvent {
    /** The original words, hashed. Every phone can show that the checks came from this text. */
    @Serializable @SerialName("pinned") data class Pinned(
        val request: String, val hash: Hash, val lang: String = "en",
        /** The user's house rules. Left out of the stored entry when empty, so entries written before this field keep their hash. */
        @OptIn(ExperimentalSerializationApi::class) @EncodeDefault(EncodeDefault.Mode.NEVER) val rules: String = "",
    ) : JobEvent
    @Serializable @SerialName("checks") data class ChecksReady(val by: NodeId, val ui: List<UiId>, val checks: List<Check>, val model: String, val ms: Long) : JobEvent
    @Serializable @SerialName("planned") data class Planned(val title: String, val steps: List<String>, val model: String, val ms: Long) : JobEvent
    /** [bundle] travels inside the log so that any phone can take over. Apps are small (under 200 KB). */
    @Serializable @SerialName("built") data class Built(val version: Hash, val bundle: AppBundle, val by: NodeId, val note: String, val model: String, val ms: Long, val round: Int = 0, val lane: Int = 0) : JobEvent
    @Serializable @SerialName("proved") data class Proved(val proof: Proof) : JobEvent
    @Serializable @SerialName("race") data class RaceStarted(val round: Int, val from: Hash, val lanes: List<Lane>) : JobEvent
    @Serializable @SerialName("kept") data class FixKept(val round: Int, val version: Hash, val lane: Int, val by: NodeId) : JobEvent
    @Serializable @SerialName("disputed") data class Disputed(val checkId: String, val reason: String, val by: NodeId) : JobEvent
    @Serializable @SerialName("lead") data class LeadChanged(val from: NodeId, val to: NodeId, val why: String) : JobEvent
    @Serializable @SerialName("done") data class Done(val version: Hash) : JobEvent
    @Serializable @SerialName("stopped") data class Stopped(val why: String) : JobEvent
    /** A wish for how the app looks. It touches no code, proof or phase, so it may come at any time, also after the end. */
    @Serializable @SerialName("styled") data class Styled(val theme: Theme, val by: NodeId) : JobEvent
    /** A hand edit, or a restore of an older version, as a new current version. The crew tests it and never rewrites it. [version] is [bundle]'s hash. */
    @Serializable @SerialName("edited") data class Edited(val version: Hash, val bundle: AppBundle, val by: NodeId, val note: String,
        /** The GitHub commit this edit came from. Never written when empty: ToliJson writes defaults, which would change the hash of every older Edited entry. */
        @OptIn(ExperimentalSerializationApi::class) @EncodeDefault(EncodeDefault.Mode.NEVER) val from: String = "",
    ) : JobEvent
    /** A person replaced the checks of a finished job by hand. The old proofs no longer count; the crew fixes the app to meet the new checks. */
    @Serializable @SerialName("checksSet") data class ChecksSet(val by: NodeId, val ui: List<UiId>, val checks: List<Check>, val note: String) : JobEvent
    /** The job is linked to GitHub repo [repo] ("owner/name") by [by], whose phone talks to GitHub. [base] is GitHub's initial commit, counted as known. */
    @Serializable @SerialName("linked") data class Linked(val repo: String, val by: NodeId, val base: String = "") : JobEvent
    /** The job is no longer linked. Pushed commits and the page address stay known. */
    @Serializable @SerialName("unlinked") data class Unlinked(val by: NodeId) : JobEvent
    /** History row [n] ([version]) is on GitHub as [commit]. */
    @Serializable @SerialName("pushed") data class Pushed(val n: Int, val version: Hash, val commit: String) : JobEvent
    /** The app is published as a web page at [url]. */
    @Serializable @SerialName("published") data class Published(val url: String) : JobEvent
    /**
     * The Lead's model judged [old], a check every fix failed the same way. [checkWrong]: the check was wrong, and [new] (same id, title and why)
     * takes its place, or null takes it out; the same app is then tested again, or fixed first when [ui] adds elements. Otherwise nothing changes and the crew stops as before.
     * At most one per check in a job. A Toli build from before this event cannot read it: see README, "Known limits".
     */
    @Serializable @SerialName("reviewed") data class CheckReviewed(
        val old: Check, val new: Check?, val checkWrong: Boolean, val reason: String, val by: NodeId, val model: String,
        /** Elements [new] needs that the job's list lacked; they join it, and a fix round builds them. Left out when empty, so older entries hash the same. */
        @OptIn(ExperimentalSerializationApi::class) @EncodeDefault(EncodeDefault.Mode.NEVER) val ui: List<UiId> = emptyList(),
    ) : JobEvent
}

@Serializable
data class Lane(val lane: Int, val node: NodeId, val strategy: String)

/** One line of the job log. [prev] is the hash of the line before it, so a changed or missing line is visible. */
@Serializable
data class LogEntry(
    val job: String,
    val seq: Int,
    val term: Int,
    val at: Long,
    val node: NodeId,
    val prev: Hash,
    val event: JobEvent,
) {
    val hash: Hash by lazy { sha256(ToliJson.encodeToString(serializer(), this)) }
}
