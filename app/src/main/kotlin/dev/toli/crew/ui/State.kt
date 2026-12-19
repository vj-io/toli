package dev.toli.crew.ui

import dev.toli.core.Hash
import dev.toli.core.NodeId
import dev.toli.core.crew.Factor
import dev.toli.core.crew.NodeStatus
import dev.toli.core.crew.Role
import dev.toli.core.job.CHECKS_WHILE_RUNNING
import dev.toli.core.job.Best
import dev.toli.core.job.Check
import dev.toli.core.job.CheckResult
import dev.toli.core.job.EDIT_WHILE_RUNNING
import dev.toli.core.job.Lane
import dev.toli.core.job.Theme
import dev.toli.core.job.LogEntry
import dev.toli.core.job.Proof
import dev.toli.core.link.PathKind

/** Everything the screens draw. One immutable value; the controller emits a new one on every change. */
data class CrewUiState(
    val self: NodeId = "",
    val selfName: String = "",
    val phones: List<PhoneUi> = emptyList(),      // this phone first
    val lead: NodeId? = null,
    val brain: BrainUi = BrainUi.None,
    val pairing: PairingUi = PairingUi.Idle,
    val job: JobUi? = null,                        // open job
    val history: List<JobRow> = emptyList(),
    val voice: VoiceUi = VoiceUi(),
    val notice: String? = null,                    // one line, plain words, dismissible
    val permissionAsk: PermissionAsk? = null,      // a generated app wants camera, microphone or sensors
    val rules: String = "",                        // the house rules, as saved on this phone
    val github: GitHubUi = GitHubUi(),             // sign-in to GitHub on this phone
    val photo: PhotoUi = PhotoUi(),
    val webView: String? = null,                   // why this phone's WebView refuses every job until it is updated; null when it does not
    val learned: Best? = null,                     // the fix strategy with the best record so far, crew counts merged; null before any race
)

/**
 * [login] is who is signed in ("" when nobody). [code] is the code to type on GitHub while a sign-in with a code waits.
 * [waiting] is true while a token is checked or while GitHub waits for the person. [problem] is one sentence for the sheet.
 * [deviceFlow] is whether "Sign in with GitHub" is offered at all (this build knows the client id of Toli's GitHub app).
 * [notes] says, by job, why a linked job is not mirrored (only this phone's sync knows).
 */
data class GitHubUi(val login: String = "", val code: String = "", val waiting: Boolean = false, val problem: String = "", val deviceFlow: Boolean = false, val notes: Map<String, String> = emptyMap())

/** [why] is, for each role the phone holds, the factor that adds most to its role score. [wouldBe] is what the score would give it, only when that differs. */
data class PhoneUi(
    val node: NodeId, val name: String, val isSelf: Boolean, val roles: List<Role>,
    val status: NodeStatus?, val path: PathKind?, val rttMs: Int?, val moves: Int, val doing: String,
    val why: Map<Role, Factor> = emptyMap(), val wouldBe: List<Role>? = null,
)

sealed interface BrainUi {
    data object None : BrainUi
    data class Ready(val name: String, val local: Boolean, val borrowedFrom: String? = null) : BrainUi
    data class Downloading(val name: String, val doneMb: Int, val totalMb: Int, val paused: Boolean = false) : BrainUi
    data class Loading(val name: String) : BrainUi
    data class Failed(val why: String) : BrainUi
}

sealed interface PairingUi {
    data object Idle : PairingUi
    data object Starting : PairingUi
    data class Showing(val qr: String, val code: String, val joined: List<String>) : PairingUi
    data object Scanning : PairingUi
    /** [code] is shown large: the owner of [host] compares it with the one on that phone. */
    data class Joining(val host: String, val step: String, val code: String? = null) : PairingUi
    /** Both screens show the same four digits. The user confirms they match. */
    data class Confirm(val name: String, val code: String) : PairingUi
    data class Failed(val why: String) : PairingUi
}

enum class Phase { CHECKS, PLAN, BUILD, PROVE, FIX, DONE, STOPPED }

data class JobUi(
    val id: String,
    val request: String,
    val requestHash: Hash,
    val title: String,
    val phase: Phase,
    val plan: List<String> = emptyList(),
    /** Tail of the code as the model writes it. Empty when nothing is being written. */
    val writing: String = "",
    val writingFile: String = "",
    val checks: List<CheckRow> = emptyList(),
    val version: Hash? = null,
    val round: Int = 0,
    val lanes: List<LaneUi> = emptyList(),
    val proofs: List<Proof> = emptyList(),
    val log: List<LogEntry> = emptyList(),
    val why: String? = null,                       // reason when STOPPED
    val startedAt: Long = 0,
    val endedAt: Long? = null,
    /** Set while the user drags back through the job: the board shows the job as it was after this many log entries. */
    val replay: Int? = null,
    /** The newest version that was proven, also after a change or test run that failed. Null when none ever was. Equal to [version] when that is it. */
    val proven: Hash? = null,
    /** How the app looks: what the sheet shows and what run, share and pin carry. */
    val theme: Theme = Theme(),
    /** Main versions, oldest first, with their files for the comparison. */
    val history: List<VersionUi> = emptyList(),
    /** The files of the current version, as the crew wrote them (no base style). */
    val files: Map<String, String> = emptyMap(),
    /** Index of the first proof that counts for the checks as they are now. */
    val freshFrom: Int = 0,
    /** The ui ids the checks refer to: the editor of the checks writes them back. */
    val ui: List<dev.toli.core.job.UiId> = emptyList(),
    /** The GitHub repository, owner/name, "" when not linked. */
    val repo: String = "",
    /** History row number to its GitHub commit. Stays after an unlink. */
    val commits: Map<Int, String> = emptyMap(),
    /** The app's GitHub Pages address, "" before it is published. Stays after an unlink. */
    val pageUrl: String = "",
    /** Linked, not published yet, and the newest version is proved and on GitHub. */
    val canPublish: Boolean = false,
    /** A person may save a hand edit of the code, or restore a version, now. False while the crew works and on a stopped job whose last request was never built. */
    val changeable: Boolean = true,
    /** The same for the checks. */
    val checksChangeable: Boolean = true,
    /** The owner's answer when the app asked to remind and vibrate; null while it never asked. Kept on this phone only. */
    val phone: Boolean? = null,
    /** What this phone's cloud calls for the app cost; null when it made none. */
    val cost: dev.toli.core.model.AppCost? = null,
    /** What the job cost this phone, sampled on this phone; null when it was not sampled here. */
    val load: LoadTrack? = null,
    /** What waits to be improved in the app, kept on this phone only, with the last outcome; null when nothing was ever noted. */
    val improve: dev.toli.core.job.ImproveQueue? = null,
)

const val EDIT_FINISH_FIRST = "Tap Try again so the crew finishes your last request, then change the code."
const val CHECKS_FINISH_FIRST = "Tap Try again so the crew finishes your last request, then change the checks."

/** Why a hand change of the code, or with [checks] of the checks, cannot be saved now; null when it can. */
fun JobUi.handEditRefusal(checks: Boolean = false): String? = when {
    if (checks) checksChangeable else changeable -> null
    phase.ended -> if (checks) CHECKS_FINISH_FIRST else EDIT_FINISH_FIRST
    else -> if (checks) CHECKS_WHILE_RUNNING else EDIT_WHILE_RUNNING
}

/** One row of the Versions sheet. [passed] of [of] is null when the version was never tested. [model] is empty for a hand edit. */
data class VersionUi(val n: Int, val version: Hash, val note: String, val model: String, val at: Long, val passed: Int?, val of: Int?, val files: Map<String, String>)

data class CheckRow(val check: Check, val running: Boolean = false, val result: CheckResult? = null, val by: String? = null)
data class LaneUi(val lane: Lane, val phone: String, val state: String, val passed: Int? = null, val of: Int? = null, val kept: Boolean = false)
data class JobRow(val id: String, val title: String, val phase: Phase, val at: Long, val passed: Int, val of: Int, /** Came with the app. */ val example: Boolean = false)
data class VoiceUi(val listening: Boolean = false, val heard: String = "", val lang: String = "en-IN", val error: String? = null)
data class PermissionAsk(val appTitle: String, val what: String)
/** A photo of a register or sketch read into a request: [text] is the request of read number [n], which goes into the request field once. */
data class PhotoUi(val reading: Boolean = false, val text: String = "", val n: Int = 0)

/** Everything a screen can ask for. Implemented by the controller; screens hold no logic. */
interface CrewActions {
    fun ask(request: String)
    fun openJob(id: String)
    fun closeJob()
    fun stopJob()
    fun retryJob()
    fun changeJob(request: String)                 // follow-up request on the open job
    fun replay(step: Int?)                         // drag through the finished job; null returns to now
    fun proveAgain()                               // run every check of the finished app again, without a model
    fun setTheme(theme: Theme)                     // open job: the look of its app
    fun editApp(files: Map<String, String>, note: String) // open job: a hand edit of the finished app's code; the crew tests it
    fun restore(version: Hash, n: Int)             // open job: an earlier version becomes the current one again
    fun exportZip()                                // open job: the current version and its checks as a zip, to share
    fun exportSteps(html: Boolean)                 // open job: the readable record of its agent steps, as one HTML page or as plain text, to share
    fun dropCheck(checkId: String, reason: String) // user disputes a check; recorded in the log
    fun addCheck(text: String)                     // open job: a new check in plain words; the crew writes it, tests the app and fixes it
    fun setChecksJson(text: String)                // open job: the checks as edited by hand; refused text is said in a notice
    fun githubSignIn()                             // sign in with a code (only when this build has the client id)
    fun githubToken(token: String)                 // sign in with a pasted token: GitHub checks it first, then it is kept encrypted on this phone
    fun githubSignOut()                            // forget the token on this phone
    fun linkGitHub()                               // open job: a new private repository named after the app, which gets every version
    fun unlinkGitHub()                             // open job: nothing more is sent to its repository
    fun publishGitHub()                            // open job: after the person's yes, a GitHub Pages address for the proved app
    fun setRules(text: String)                     // the house rules: saved on this phone and sent with every build, change and retry
    fun runApp(id: String, version: Hash?)         // full screen, outside a job; null is the current version
    fun shareApp(id: String, version: Hash?)
    fun pinApp(id: String, version: Hash?)         // home-screen shortcut
    fun allowPhone(id: String, allow: Boolean)     // the app's reminders and vibration, on or off
    fun improveNow()                               // open job: send its improvement queue now, as the nightly job does
    fun dropImprovement(text: String)              // open job: take an item out of its improvement queue
    fun hostCrew()
    fun scanToJoin()
    fun joinWith(payload: String)                  // from the scanner or a pasted link
    fun confirmPair(matches: Boolean)
    fun cancelPairing()                            // the pairing screen was closed: no more invitations, scanning or joining
    fun leaveCrew()
    fun setCloudModel(baseUrl: String, model: String, key: String)
    fun setCheapModel(model: String)               // a cheaper model on the same address and key for checks and first versions; empty: one model
    fun downloadLocalModel()
    fun pauseDownload()
    fun useLocalModel()
    fun importLocalModel()                         // the model file from the phone's storage, when a download or an adb copy is not possible
    fun listen(lang: String)
    fun stopListening()
    fun readPhoto(lang: String)                    // photograph a register or sketch; the phone's model writes a request from it into the field
    fun answerPermission(allow: Boolean)
    fun dismissNotice()
}
