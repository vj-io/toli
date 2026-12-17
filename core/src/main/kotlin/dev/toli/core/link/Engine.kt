package dev.toli.core.link

import dev.toli.core.Hash
import dev.toli.core.NodeId
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.serialization.Serializable
import java.net.ServerSocket
import java.net.Socket
import java.security.PrivateKey
import java.security.cert.X509Certificate

/** This phone's long-lived identity. The node id is the first 16 hex characters of the certificate's SHA-256. */
class Identity(val name: String, val key: PrivateKey, val cert: X509Certificate) {
    val certHash: Hash = dev.toli.core.sha256(cert.encoded)
    val node: NodeId = certHash.take(16)
}

/** What the host's QR code carries. [token] is 16 random bytes in base64url, valid for one join. */
@Serializable
data class PairTicket(
    val v: Int = 1,
    val name: String,
    val cert: Hash,
    val token: String,
    val port: Int,
    val addrs: List<String> = emptyList(),
    val direct: DirectGroup? = null,
)

/** A phone this one has paired with. Survives restarts. */
@Serializable
data class Friend(val node: NodeId, val name: String, val certHash: Hash)

interface FriendBook {
    fun all(): List<Friend>
    fun put(friend: Friend)
    fun remove(node: NodeId)
}

/** A new phone holds a valid ticket. Both screens show [code]; the owner of the host confirms. */
class PairRequest(val friend: Friend, val code: String, val answer: (Boolean) -> Unit)

/**
 * The seam between the JVM link engine and Android. Android finds ways to open TCP sockets between two phones;
 * the engine authenticates them with mutual TLS 1.3 and attaches each one to the right session as a path.
 */
interface PathPort : CrewLink {
    val identity: Identity

    /** Accepts sockets until the returned job is cancelled or the server socket closes. Both known friends and ticket holders may connect. */
    fun accept(server: ServerSocket, kind: PathKind): Job

    /**
     * Adds an already connected socket as a path to [expect]. Returns once the peer is authenticated and the session can use it.
     * Throws when the certificate does not match or the peer refuses. Safe to call while other paths to the same peer are alive.
     */
    suspend fun connected(socket: Socket, kind: PathKind, expect: Hash, ticket: PairTicket? = null): NodeId

    /** Opens (or with null closes) pairing. A ticket is burnt by the first successful join; offer a new one for the next phone. */
    fun offer(ticket: PairTicket?)
    /** Host side: phones waiting for a yes. */
    val pairRequests: SharedFlow<PairRequest>
    /** The four digits for a ticket and a joiner, for the joiner's own screen. */
    fun pairCode(ticket: PairTicket): String

    /** Closes one path on purpose. The session moves to another path or waits for one. */
    fun dropPath(node: NodeId, kind: PathKind)
    /** Ends the session and forgets nothing. A friend may connect again later. */
    fun close(node: NodeId, why: String)
}
