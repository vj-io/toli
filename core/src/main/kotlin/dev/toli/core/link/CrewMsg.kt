package dev.toli.core.link

import dev.toli.core.Hash
import dev.toli.core.NodeId
import dev.toli.core.crew.NodeStatus
import dev.toli.core.crew.Role
import dev.toli.core.job.AppBundle
import dev.toli.core.job.Check
import dev.toli.core.job.CheckResult
import dev.toli.core.job.LogEntry
import dev.toli.core.job.Proof
import dev.toli.core.job.Theme
import dev.toli.core.job.UiId
import dev.toli.core.model.ModelMessage
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Every message phones exchange. Link control frames (heartbeat, ack, path probes) are not here; the link owns them. */
@Serializable
sealed interface CrewMsg {
    sealed interface Request : CrewMsg { val id: String }
    sealed interface Reply : CrewMsg { val re: String }

    // Crew
    @Serializable @SerialName("status") data class Status(val status: NodeStatus) : CrewMsg
    /** Sent by the Lead. [spare] lets phones regroup without a new QR scan when the Lead leaves. */
    @Serializable @SerialName("roster") data class Roster(val term: Int, val lead: NodeId, val members: List<Member>, val roles: Map<NodeId, List<Role>>) : CrewMsg
    @Serializable @SerialName("leave") data class Leave(val why: String = "") : CrewMsg

    // Job log
    @Serializable @SerialName("log") data class Log(val entries: List<LogEntry>) : CrewMsg
    @Serializable @SerialName("logWant") data class LogWant(val job: String, val fromSeq: Int) : CrewMsg

    // Work
    @Serializable @SerialName("writeChecks") data class WriteChecks(override val id: String, val job: String, val request: String, val lang: String) : Request
    @Serializable @SerialName("checksWritten") data class ChecksWritten(override val re: String, val ui: List<UiId> = emptyList(), val checks: List<Check> = emptyList(), val model: String = "", val ms: Long = 0, val error: String? = null) : Reply
    /** Show this version live. Sent to the Stage on every change. */
    @Serializable @SerialName("show") data class Show(val job: String, val version: Hash, val bundle: AppBundle, val partial: Boolean = false, val theme: Theme = Theme()) : CrewMsg
    @Serializable @SerialName("prove") data class Prove(override val id: String, val job: String, val version: Hash, val bundle: AppBundle, val checks: List<Check>, val theme: Theme = Theme()) : Request
    /** Live progress, one per finished check. Screenshot bytes ride as the blob. */
    @Serializable @SerialName("checked") data class Checked(val job: String, val version: Hash, val result: CheckResult) : CrewMsg
    @Serializable @SerialName("proofMade") data class ProofMade(override val re: String, val proof: Proof? = null, val error: String? = null) : Reply
    @Serializable @SerialName("tryFix") data class TryFix(override val id: String, val job: String, val round: Int, val lane: Int, val strategy: String, val request: String, val ui: List<UiId>, val bundle: AppBundle, val failure: Proof, val checks: List<Check>, val rules: String = "") : Request
    @Serializable @SerialName("fixTried") data class FixTried(override val re: String, val bundle: AppBundle? = null, val note: String = "", val model: String = "", val ms: Long = 0, val error: String? = null) : Reply
    @Serializable @SerialName("cancel") data class Cancel(val re: String) : CrewMsg

    // Borrowing the Lead's model. The key never leaves the Lead.
    @Serializable @SerialName("think") data class Think(override val id: String, val system: String, val messages: List<ModelMessage>, val temperature: Double, val maxTokens: Int, val json: Boolean) : Request
    @Serializable @SerialName("thought") data class Thought(override val re: String, val text: String = "", val model: String = "", val error: String? = null) : Reply

    /** A blob asked for by hash, for example a screenshot named in a proof. */
    @Serializable @SerialName("blobWant") data class BlobWant(override val id: String, val hash: Hash) : Request
    @Serializable @SerialName("blobHere") data class BlobHere(override val re: String, val hash: Hash, val found: Boolean) : Reply
}

/**
 * How to reach and trust one phone. [certHash] pins its TLS certificate.
 * [direct] is the Wi-Fi Direct group this phone would raise if it had to lead.
 */
@Serializable
data class Member(
    val node: NodeId,
    val name: String,
    val certHash: Hash,
    val addrs: List<String> = emptyList(),
    val port: Int = 0,
    val direct: DirectGroup? = null,
)

@Serializable
data class DirectGroup(val ssid: String, val pass: String)
