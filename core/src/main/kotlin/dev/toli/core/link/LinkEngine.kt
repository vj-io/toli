package dev.toli.core.link

import dev.toli.core.Hash
import dev.toli.core.NodeId
import dev.toli.core.ToliJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.EOFException
import java.io.IOException
import java.net.ProtocolException
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeoutException

private const val HANDSHAKE_MS = 5_000L
/** Connections that have not shown who they are. One more closes the oldest, so silent strangers cannot lock friends out. */
private const val MAX_STRANGERS = 16

/**
 * The link between paired phones. See [CrewLink] and [PathPort] for the promises; what they leave open is this:
 *
 * - **Order.** Messages of up to [SMALL_MAX] bytes (text and blob together) keep their order among themselves, and so
 *   do larger ones. A small message may overtake a large one. The answer to an [ask] may overtake messages that wait
 *   in [inbox].
 * - **inbox** does not replay. Messages wait for the first collector, and a slow collector slows the senders down, not
 *   the heartbeats. An answer that meets its [ask] does not appear here; a late one does.
 * - **ask** throws [TimeoutException] when the time is up and [PeerGone] when the peer left or restarted. If the caller
 *   stops waiting, the peer receives [CrewMsg.Cancel].
 * - **send** may wait while the queue is full. The blob must not change afterwards.
 * - **Path kind.** The dialler knows which network it used, so its kind counts on both sides.
 * - [PeerLink.lastHeardAt] is wall-clock time in milliseconds.
 * - **Leave.** A peer that sends [CrewMsg.Leave] is no longer a friend. Its session stays until one side closes it.
 */
class LinkEngine(
    override val identity: Identity,
    private val friends: FriendBook,
    /** A path that stays silent this long is dead. Data leaves it after half the time if another path is alive. */
    silenceMs: Long = 2_000,
    /** A session without a path waits this long for a new one. */
    waitMs: Long = 90_000,
    /** Time the owner has to answer a [PairRequest]. */
    private val answerMs: Long = 60_000,
    /** Delay a large transfer may add to small messages on a busy path. Higher values allow more throughput on paths with a long round trip. */
    bulkDelayMs: Long = 30,
    /** Monotonic nanoseconds. */
    internal val clock: () -> Long = System::nanoTime,
) : PathPort {
    internal val silenceNs = silenceMs * 1_000_000
    internal val pingNs = silenceNs / 4
    internal val waitNs = waitMs * 1_000_000
    internal val bulkDelayNs = bulkDelayMs * 1_000_000

    /** For blocking sockets: two threads per path and one per unfinished handshake. */
    internal val io = Dispatchers.IO.limitedParallelism(256)
    /** Strangers never hold more threads than this, however fast they come. */
    private val lobby = io.limitedParallelism(MAX_STRANGERS)
    /** For heartbeats, time limits and delivery. Not [io], which sockets may fill, and not Dispatchers.Default, which the app may fill. */
    private val calm = Dispatchers.IO.limitedParallelism(8)
    internal val scope = CoroutineScope(SupervisorJob() + calm)
    private val doors = CoroutineScope(SupervisorJob(scope.coroutineContext[Job]) + io)
    private val tls = Tls(identity)
    private val sessions = ConcurrentHashMap<NodeId, Session>()
    private val strangers = ArrayDeque<Socket>()

    private val _peers = MutableStateFlow(emptyMap<NodeId, PeerLink>())
    private val _inbox = MutableSharedFlow<Inbound>()
    // Replayed, so that a screen that opens late or is rebuilt still shows the request.
    private val _pairRequests = MutableSharedFlow<PairRequest>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    override val self: NodeId get() = identity.node
    override val peers: StateFlow<Map<NodeId, PeerLink>> = _peers.asStateFlow()
    override val inbox: SharedFlow<Inbound> = _inbox.asSharedFlow()
    override val pairRequests: SharedFlow<PairRequest> = _pairRequests.asSharedFlow()

    init {
        scope.launch { while (true) { delay(silenceMs / 20); sessions.values.forEach(Session::tick) } }
    }

    // Messages

    override suspend fun send(to: NodeId, msg: CrewMsg, blob: ByteArray?) = session(to).enqueue(message(msg, blob))

    override suspend fun ask(to: NodeId, msg: CrewMsg.Request, blob: ByteArray?, timeoutMs: Long): Inbound {
        val s = session(to)
        val m = message(msg, blob)
        val answer = s.expect(msg.id)
        var queued = false
        try {
            return withTimeoutOrNull(timeoutMs) { s.enqueue(m); queued = true; answer.await() }
                ?: throw TimeoutException("No answer from $to within $timeoutMs ms")
        } finally {
            // In the request's own lane, so that the cancel cannot arrive first.
            if (s.forget(msg.id) && queued) scope.launch { runCatching { s.enqueue(message(CrewMsg.Cancel(msg.id), null), m.lane) } }
        }
    }

    private fun message(msg: CrewMsg, blob: ByteArray?): Message {
        val text = ToliJson.encodeToString(CrewMsg.serializer(), msg).encodeToByteArray()
        require(text.size <= MAX_JSON) { "Message text of ${text.size} bytes is over the limit" }
        require(blob == null || blob.size <= MAX_BLOB) { "Blob of ${blob?.size} bytes is over the limit" }
        return Message(Type.CREW, text, blob)
    }

    internal fun session(node: NodeId): Session = sessions[node]?.takeIf { it.known } ?: throw PeerGone(node)

    internal suspend fun post(m: Inbound) {
        if (m.msg is CrewMsg.Leave) friends.remove(m.from) // A phone that said goodbye needs a new code to come back.
        _inbox.subscriptionCount.first { it > 0 }
        _inbox.emit(m)
    }

    internal fun show(p: PeerLink) = _peers.update { it + (p.node to p) }
    internal fun forget(s: Session) {
        _peers.update { it - s.node }
        sessions.remove(s.node, s)
    }

    // Paths

    /** Cancelling the returned job closes [server]. */
    override fun accept(server: ServerSocket, kind: PathKind): Job = doors.launch {
        val closer = launch(calm, CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { server.close() } }
        while (isActive && !server.isClosed) {
            val raw = try { server.accept() } catch (_: IOException) { delay(50); continue } // closed, or out of file handles for now
            synchronized(strangers) {
                strangers += raw
                if (strangers.size > MAX_STRANGERS) strangers.removeFirst().close()
            }
            scope.launch { runCatching { welcome(raw) } }
        }
        closer.cancel()
    }

    private suspend fun welcome(raw: Socket) {
        val b = ByteBuffer.allocate(MAX_FRAME)
        var wire: Wire? = null
        var added: NodeId? = null // the friend this JOIN made, taken back if its hello fails
        try {
            var kind: Byte = 0
            val w = limited(raw, HANDSHAKE_MS, lobby) { tls.open(raw, null).also { wire = it; kind = it.read(b) } }
            synchronized(strangers) { strangers.remove(raw) } // newcomers must not push out a friend or a joiner who waits for the owner
            if (kind == Frame.JOIN) {
                val proof = ByteArray(32).also(b::get)
                val yes = admit(w.peer, proof, b.restAsText()) { added = it } ?: return w.free()
                limited(raw, HANDSHAKE_MS) {
                    w.send(Frame.JOINED) { put(if (yes) 1 else 0) }
                    if (yes) kind = w.read(b)
                }
                if (!yes) return w.free()
            }
            if (kind != Frame.HELLO || friends.all().none { it.certHash == w.peer }) return w.free()
            limited(raw, HANDSHAKE_MS) { answerHello(w, b) }
        } catch (e: Exception) {
            if (e is HelloRefused || e is EOFException) added?.let(friends::remove) // before the close, which the joiner waits for
            wire?.free() ?: raw.close()
            throw e
        } finally {
            synchronized(strangers) { strangers.remove(raw) }
        }
    }

    private fun answerHello(wire: Wire, b: ByteBuffer) {
        val node = wire.peer.take(16)
        repeat(3) {
            val h = try { Hello.from(b) } catch (e: HelloRefused) {
                // This phone's version and no session: the other phone's own check then says why.
                wire.send(Frame.HELLO) { Hello(PathKind.LAN, 0, 0, longArrayOf(0, 0), identity.name).put(this) }
                throw e
            }
            if (h.epoch == 0L) throw ProtocolException("Hello without a session")
            val s = synchronized(sessions) {
                val old = sessions[node]
                when {
                    old != null && old.fits(h, first = true) -> old
                    h.seen != 0L -> null // it continues a session that this process does not have
                    else -> {
                        old?.end("restarted")
                        newSession(node, h.name).also { it.fits(h, first = true) }
                    }
                }
            }
            val reply = s?.hello(h.kind) ?: Hello(h.kind, 0, 0, longArrayOf(0, 0), identity.name)
            wire.send(Frame.HELLO) { reply.put(this) }
            if (s != null) { if (!s.attach(wire, h, h.kind)) wire.free(); return }
            if (wire.read(b) != Frame.HELLO) throw ProtocolException("Hello expected")
        }
        wire.free()
    }

    override suspend fun connected(socket: Socket, kind: PathKind, expect: Hash, ticket: PairTicket?): NodeId {
        require(expect != identity.certHash) { "This phone cannot link to itself" }
        require(ticket == null || ticket.cert == expect) { "The ticket belongs to another phone" }
        val node = expect.take(16)
        var wire: Wire? = null
        var added = false // the friend this JOIN made, taken back if its hello fails
        try {
            limited(socket, if (ticket == null) HANDSHAKE_MS else answerMs + 2 * HANDSHAKE_MS) {
                val w = tls.open(socket, expect).also { wire = it }
                val b = ByteBuffer.allocate(MAX_FRAME)
                if (ticket != null) {
                    w.send(Frame.JOIN) { put(pairProof(ticket.token, expect, identity.certHash)); putText(identity.name) }
                    if (w.read(b) != Frame.JOINED || b.get().toInt() != 1) throw IOException("The other phone said no")
                    added = friends.all().none { it.certHash == expect }
                    friends.put(Friend(node, tidy(ticket.name), expect))
                }
                sayHello(w, b, node, kind)
            }
        } catch (e: Exception) {
            if (added && e is HelloRefused) friends.remove(node)
            wire?.free() ?: socket.close()
            throw if (e is EOFException) IOException("The other phone refused the connection", e) else e
        }
        return node
    }

    private fun sayHello(wire: Wire, b: ByteBuffer, node: NodeId, kind: PathKind) {
        repeat(3) {
            val s = synchronized(sessions) { sessions[node] ?: newSession(node, "") }
            wire.send(Frame.HELLO) { s.hello(kind).put(this) }
            // An owner older than this answer (Toli 0.1.0) closes without a word when the versions differ.
            val got = try { wire.read(b) } catch (e: EOFException) {
                throw HelloRefused("The other phone refused the connection. If it has another version of Toli, install the same version on both phones.", e)
            }
            if (got != Frame.HELLO) throw ProtocolException("Hello expected")
            val h = Hello.from(b)
            if (s.fits(h, first = false)) {
                if (!s.attach(wire, h, kind)) throw IOException("The session has just ended")
                return
            }
            s.end("restarted") // the peer does not have its half any more
        }
        throw IOException("No common session")
    }

    private fun newSession(node: NodeId, name: String): Session {
        if (!doors.isActive) throw IOException("The link has stopped")
        return Session(node, name, this).also { sessions[node] = it }
    }

    /** Runs blocking socket work. Closes the socket when time is up or the caller is cancelled, which ends the work. */
    private suspend fun <T> limited(raw: Socket, ms: Long, on: CoroutineDispatcher = io, work: () -> T): T = withContext(on) {
        var done = false
        var late = false
        val guard = launch(calm, CoroutineStart.UNDISPATCHED) { try { delay(ms); late = true } finally { if (!done) raw.close() } }
        try { work().also { done = true } } catch (e: IOException) {
            ensureActive() // a cancelled caller sees its cancellation, not the closed socket
            throw if (late) SocketTimeoutException("The other phone did not answer in time") else e
        } finally { guard.cancel() }
    }

    override fun dropPath(node: NodeId, kind: PathKind) { sessions[node]?.drop(kind) }

    /** Small messages sent before this call still go out if the path works. The peer learns of the end at once. */
    override fun close(node: NodeId, why: String) { sessions[node]?.end(why, bye = true) }

    /** Closes every session and door, for good. */
    fun stop() {
        doors.cancel()
        sessions.values.forEach { it.end("stopped", bye = true) }
        scope.launch { delay(2 * LINGER_MS); scope.cancel() }
    }

    // Pairing

    private class Offer(val ticket: PairTicket)
    private class Joining(val token: String, val cert: Hash) { val done = CompletableDeferred<Boolean>() }
    private val pairing = Any()
    private var offer: Offer? = null
    private var joining: Joining? = null

    override fun offer(ticket: PairTicket?) {
        ticket?.let(::pairCode) // throws now if the token is malformed
        synchronized(pairing) { offer = ticket?.let(::Offer) }
    }

    override fun pairCode(ticket: PairTicket): String = pairDigits(ticket.token, ticket.cert, identity.certHash)

    /** Null: the proof is wrong. Otherwise the owner's answer. [added] hears of a friend that this call stored and that was none before. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun admit(cert: Hash, proof: ByteArray, name: String, added: (NodeId) -> Unit): Boolean? {
        fun right(token: String) = MessageDigest.isEqual(proof, pairProof(token, identity.certHash, cert))
        var first = false
        val join = synchronized(pairing) {
            val o = offer
            val last = joining
            if (o != null && right(o.ticket.token)) {
                first = true
                offer = null
                Joining(o.ticket.token, cert).also { joining = it }
            } else if (last != null && last.cert == cert && right(last.token)) last // the same phone on a second path
            else return null // The token has 128 bits. Wrong guesses cost nothing, so they do not burn the ticket for the phone that holds it.
        }
        // A later visit with the burnt ticket changes nothing: it only counts if the owner's yes still stands.
        if (!first) return withTimeoutOrNull(answerMs) { join.done.await() } == true && friends.all().any { it.certHash == cert }

        val friend = Friend(cert.take(16), name, cert)
        val answer = CompletableDeferred<Boolean>()
        val request = PairRequest(friend, pairDigits(join.token, identity.certHash, cert)) { answer.complete(it) }
        _pairRequests.emit(request)
        val yes = withTimeoutOrNull(answerMs) { answer.await() } == true
        if (_pairRequests.replayCache.lastOrNull() === request) _pairRequests.resetReplayCache()
        if (yes) {
            if (friends.all().none { it.certHash == cert }) added(friend.node)
            friends.put(friend)
        }
        join.done.complete(yes)
        return yes
    }
}
