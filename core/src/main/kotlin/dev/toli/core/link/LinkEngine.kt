package dev.toli.core.link

import dev.toli.core.Hash
import dev.toli.core.NodeId
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.ServerSocket
import java.net.Socket

/** First version: signatures only, so that other modules can compile against them. */
class LinkEngine(
    override val identity: Identity,
    private val friends: FriendBook,
    /** A path that stays silent this long is dead. */
    private val silenceMs: Long = 2_000,
    /** A session with no path waits this long for a new one. */
    private val waitMs: Long = 90_000,
    /** Monotonic nanoseconds. */
    private val clock: () -> Long = System::nanoTime,
) : PathPort {
    override val self: NodeId get() = identity.node
    override val peers: StateFlow<Map<NodeId, PeerLink>> get() = TODO()
    override val inbox: SharedFlow<Inbound> get() = TODO()
    override val pairRequests: SharedFlow<PairRequest> get() = TODO()
    override suspend fun send(to: NodeId, msg: CrewMsg, blob: ByteArray?): Unit = TODO()
    override suspend fun ask(to: NodeId, msg: CrewMsg.Request, blob: ByteArray?, timeoutMs: Long): Inbound = TODO()
    override fun accept(server: ServerSocket, kind: PathKind): Job = TODO()
    override suspend fun connected(socket: Socket, kind: PathKind, expect: Hash, ticket: PairTicket?): NodeId = TODO()
    override fun offer(ticket: PairTicket?): Unit = TODO()
    override fun pairCode(ticket: PairTicket): String = TODO()
    override fun dropPath(node: NodeId, kind: PathKind): Unit = TODO()
    override fun close(node: NodeId, why: String): Unit = TODO()

    /** Says goodbye to every peer and ends the engine for good. */
    fun stop(): Unit = TODO()
}
