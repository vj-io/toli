package dev.toli.core.link

import dev.toli.core.NodeId
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

enum class PathKind { LAN, WIFI_DIRECT, HOTSPOT, LOOPBACK }

/** What we know about one peer's link right now. [path] is null while the session waits for a new path. */
data class PeerLink(
    val node: NodeId,
    val name: String,
    val path: PathKind?,
    val rttMs: Int? = null,
    val lastHeardAt: Long = 0,
    val sentBytes: Long = 0,
    val receivedBytes: Long = 0,
    /** Times this session moved to another path without losing a message. */
    val moves: Int = 0,
) { val up: Boolean get() = path != null }

class Inbound(val from: NodeId, val msg: CrewMsg, val blob: ByteArray?)

class PeerGone(val node: NodeId) : Exception("Phone $node left the crew")

/**
 * The crew's phone-to-phone link. One session per pair of phones. A session outlives its sockets:
 * when a path drops, unacknowledged messages are sent again on the next path, once and in order.
 */
interface CrewLink {
    val self: NodeId
    val peers: StateFlow<Map<NodeId, PeerLink>>
    val inbox: SharedFlow<Inbound>

    /** Queues a message. Delivered once and in order, across path changes. Throws [PeerGone] if the peer's session has ended. */
    suspend fun send(to: NodeId, msg: CrewMsg, blob: ByteArray? = null)

    /** Sends a request and waits for the message that answers it ([CrewMsg.Reply.re] equals the request's id). */
    suspend fun ask(to: NodeId, msg: CrewMsg.Request, blob: ByteArray? = null, timeoutMs: Long = 60_000): Inbound
}

suspend fun CrewLink.broadcast(msg: CrewMsg, blob: ByteArray? = null) =
    peers.value.values.filter { it.up }.forEach { p -> runCatching { send(p.node, msg, blob) } }
