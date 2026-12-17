package dev.toli.core.link

import dev.toli.core.NodeId
import dev.toli.core.ToliJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.net.ProtocolException
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.Condition
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** What a [Message] is. Everything but CREW belongs to [LinkBench]. */
internal object Type {
    const val CREW: Byte = 0
    const val ECHO: Byte = 1
    const val ECHOED: Byte = 2
    const val FILL: Byte = 3
}

private const val SMALL_QUEUE = 4L * 1024 * 1024
private const val BULK_QUEUE = 32L * 1024 * 1024
private const val ACK_EVERY = 64 * 1024
private const val PATHS_PER_KIND = 2
/** How long a closed session keeps its socket, so that the peer can read the goodbye. */
internal const val LINGER_MS = 1_000L
private const val MS = 1_000_000L
private val BEST_FIRST = listOf(PathKind.WIFI_DIRECT, PathKind.LAN, PathKind.HOTSPOT, PathKind.LOOPBACK)

/** One socket of a session. Fields are guarded by the session's lock, except [heardAt]. */
internal class Path(val wire: Wire, val kind: PathKind, val wake: Condition, now: Long, pingEvery: Long) {
    @Volatile var heardAt = now
    var pingAt = now - 4 * pingEvery // the first ping goes out at once
    var pingDue = true
    var pong: Long? = null
    var rtt = 0L
    var lost = false
}

/**
 * One peer, for as long as both processes live. Two locks: `receiving` guards the incoming lanes, `lock` guards the rest.
 * `receiving` is always taken first.
 *
 * Any path may deliver data; the position in the lane tells what is new. On every change of path the sender starts
 * again from the last acknowledged byte. So both sides never need to agree on the active path.
 */
internal class Session(val node: NodeId, private var name: String, private val engine: LinkEngine) {
    private val epoch = SecureRandom().nextLong() or 1 // never 0
    private var peerEpoch = 0L

    private val lock = ReentrantLock()
    private val receiving = ReentrantLock()
    private val outs = listOf(Outgoing(SMALL_QUEUE, engine.bulkDelayNs), Outgoing(BULK_QUEUE, engine.bulkDelayNs))
    private val ins = listOf(Incoming(), Incoming())
    private val asks = HashMap<String, CompletableDeferred<Inbound?>>()

    private val paths = ArrayList<Path>()
    private var active: Path? = null
    private var used = false
    private var ended = false
    private var goodbye = ""
    private var moves = 0
    private var downSince = engine.clock()
    private var shownAt = downSince
    private var unacked = 0
    private var ackDue = false
    private var sentBytes = 0L
    private val receivedBytes = AtomicLong()

    private class Mail(val inbound: Inbound, val lane: Incoming, val size: Int)
    private val mail = Channel<Mail>(Channel.UNLIMITED) // bounded by CREDIT

    init {
        engine.scope.launch {
            for (m in mail) {
                engine.post(m.inbound)
                m.lane.unread.addAndGet(-m.size.toLong())
                received(m.size)
            }
        }
    }

    // Joining a path to this session

    fun hello(kind: PathKind) = lock.withLock { Hello(kind, epoch, peerEpoch, LongArray(2) { ins[it].got }, engine.identity.name) }

    /** True when [h] belongs to this session. With [first] the peer may still be unaware of our half. */
    fun fits(h: Hello, first: Boolean): Boolean = lock.withLock {
        if (ended || h.epoch == 0L || (peerEpoch != 0L && peerEpoch != h.epoch)) return false
        if (h.seen != epoch && !(first && h.seen == 0L)) return false
        peerEpoch = h.epoch
        true
    }

    /** False when the session has ended meanwhile. */
    fun attach(wire: Wire, h: Hello, kind: PathKind): Boolean {
        val p = lock.withLock {
            if (ended) return false
            val now = engine.clock()
            outs.forEachIndexed { i, out -> out.ack(h.got[i], 0, now) }
            name = h.name
            val twins = paths.filter { it.kind == kind }
            if (twins.size >= PATHS_PER_KIND) lose(twins.minBy { it.heardAt })
            Path(wire, kind, lock.newCondition(), now, engine.pingNs).also { paths += it; choose() }
        }
        engine.scope.launch(engine.io) { read(p) }
        engine.scope.launch(engine.io) { write(p) }
        return true
    }

    val known get() = lock.withLock { used && !ended }

    // Sending

    suspend fun enqueue(m: Message, lane: Int = m.lane) {
        val out = outs[lane]
        out.turn.withLock { while (!offer(m, lane)) out.room.receive() }
    }

    /** False when the lane is full. */
    fun offer(m: Message, lane: Int = m.lane): Boolean = lock.withLock {
        if (ended) throw PeerGone(node)
        outs[lane].add(m).also { if (it) active?.wake?.signal() }
    }

    fun expect(id: String): CompletableDeferred<Inbound?> = lock.withLock {
        if (ended) throw PeerGone(node)
        require(id !in asks) { "Request $id is already waiting for its answer" }
        CompletableDeferred<Inbound?>().also { asks[id] = it }
    }

    /** True when [id] was still waiting. */
    fun forget(id: String): Boolean = lock.withLock { asks.remove(id) != null }

    private fun write(p: Path) {
        val b = ByteBuffer.allocate(MAX_FRAME)
        try {
            while (true) {
                var last = false
                lock.withLock {
                    while (true) {
                        if (p.lost) return
                        last = fill(p, b)
                        if (b.position() > 0) break
                        p.wake.awaitUninterruptibly()
                    }
                    sentBytes += b.position()
                }
                p.wire.write(b)
                if (last) return
            }
        } catch (_: Exception) {
            lock.withLock { lose(p) }
        }
    }

    /**
     * Puts what [p] has to say into [b], at most one record: heartbeat first, then small messages, then a piece of a
     * large one. True when nothing may follow.
     */
    private fun fill(p: Path, b: ByteBuffer): Boolean {
        val now = engine.clock()
        p.pong?.let { b.frame(Frame.PONG) { putLong(it) }; p.pong = null }
        if (p.pingDue) { b.frame(Frame.PING) { putLong(now) }; p.pingDue = false; p.pingAt = now }
        if (p !== active) return false
        val (small, bulk) = outs
        val bulkWaits = !ended && bulk.waiting > 0
        if (ackDue || (unacked > 0 && (bulkWaits || small.waiting > 0))) {
            b.frame(Frame.ACK) { ins.forEach { putLong(it.got).putLong(it.grant()) } }
            ackDue = false
            unacked = 0
        }
        // A flood of small messages leaves a quarter of each record to the bulk lane.
        small.take(b, SMALL, if (bulkWaits) MAX_FRAME * 3 / 4 else MAX_FRAME, now)
        if (!ended) { bulk.take(b, BULK, MAX_FRAME, now); return false }
        if (small.waiting > 0 || b.remaining() < 256) return false
        b.frame(Frame.BYE) { putText(goodbye) }
        return true
    }

    // Receiving

    private fun read(p: Path) {
        val b = ByteBuffer.allocate(MAX_FRAME)
        try {
            while (true) {
                val kind = p.wire.read(b)
                val now = engine.clock()
                p.heardAt = now
                receivedBytes.addAndGet(b.limit() + 5L)
                when (kind) {
                    Frame.DATA -> data(b)
                    Frame.ACK -> lock.withLock {
                        outs.forEach { it.ack(b.getLong(), b.getLong(), now) }
                        active?.wake?.signal()
                    }
                    Frame.PING -> lock.withLock { p.pong = b.getLong(); p.wake.signal() }
                    Frame.PONG -> lock.withLock {
                        val took = (now - b.getLong()).coerceAtLeast(0)
                        p.rtt = if (p.rtt == 0L) took else (7 * p.rtt + took) / 8
                    }
                    Frame.BYE -> return end(b.restAsText())
                    else -> throw ProtocolException("Frame kind $kind")
                }
            }
        } catch (e: BadMessage) {
            end(e.message!!)
        } catch (_: Exception) {
            // Closed, cut off or not following the protocol: this path is over, the session goes on.
        } finally {
            lock.withLock { lose(p) }
            p.wire.free()
        }
    }

    private fun data(b: ByteBuffer) {
        val lane = b.get().toInt()
        val position = b.getLong()
        val n = b.remaining()
        val into = ins.getOrNull(lane) ?: throw ProtocolException("Lane $lane")
        var whole = false
        receiving.withLock {
            if (lock.withLock { ended }) return
            into.feed(position, b) { type, text, blob, size -> whole = true; deliver(type, text, blob, into, size) }
        }
        received(n, now = whole && lane == BULK)
    }

    /** Counts bytes towards the next ack. Small amounts wait for the ticker or ride with the next data. */
    private fun received(n: Int, now: Boolean = false) = lock.withLock {
        unacked += n
        if (now || unacked >= ACK_EVERY) { ackDue = true; active?.wake?.signal() }
    }

    private fun deliver(type: Byte, text: ByteArray, blob: ByteArray?, lane: Incoming, size: Int) {
        when (type) {
            Type.CREW -> {
                // Not readable means a newer version's message or nonsense. Both are skipped.
                val msg = runCatching { ToliJson.decodeFromString(CrewMsg.serializer(), text.decodeToString()) }.getOrNull() ?: return
                val inbound = Inbound(node, msg, blob)
                val asker = (msg as? CrewMsg.Reply)?.let { lock.withLock { asks.remove(it.re) } }
                if (asker != null) { asker.complete(inbound); return }
                lane.unread.addAndGet(size.toLong())
                mail.trySend(Mail(inbound, lane, size))
            }
            Type.ECHO -> runCatching { offer(Message(Type.ECHOED, LinkBench.answer(text))) }
            Type.ECHOED -> lock.withLock { asks.remove(LinkBench.idOf(text)) }?.complete(null)
        }
    }

    // Paths

    /** Moves data to the best live path. A path that has gone quiet counts as worse long before it is declared dead. */
    private fun choose() {
        val now = engine.clock()
        val best = paths.minWithOrNull(compareBy({ now - it.heardAt > engine.silenceNs / 2 }, { BEST_FIRST.indexOf(it.kind) }, { it !== active }))
        if (best === active) return
        active = best
        if (best == null) downSince = now else {
            if (used) moves++
            used = true
            outs.forEach { it.rewind() }
            ackDue = true // the last ack may have died with the old path
            best.wake.signal()
        }
        show(now)
    }

    private fun lose(p: Path) {
        if (!paths.remove(p)) return
        p.lost = true
        p.wire.close()
        p.wake.signal()
        if (!ended) choose()
    }

    fun drop(kind: PathKind) = lock.withLock { paths.filter { it.kind == kind }.forEach(::lose) }

    fun tick() {
        lock.withLock {
            if (ended) return
            val now = engine.clock()
            paths.filter { now - it.heardAt > engine.silenceNs }.forEach(::lose)
            for (p in paths) {
                val quiet = minOf(now - p.heardAt, now - p.pingAt) > engine.pingNs
                if (quiet || now - p.pingAt > 4 * engine.pingNs) { p.pingDue = true; p.wake.signal() }
            }
            if (unacked > 0) { ackDue = true; active?.wake?.signal() }
            choose()
            if (active == null && now - downSince > engine.waitNs) end("no path")
            else if (now - shownAt > 500 * MS) show(now)
        }
    }

    private fun show(now: Long) {
        if (!used) return
        shownAt = now
        val heard = paths.maxOfOrNull { it.heardAt } ?: downSince
        engine.show(
            PeerLink(
                node, name, active?.kind,
                rttMs = active?.rtt?.takeIf { it > 0 }?.let { ((it + MS / 2) / MS).toInt() },
                lastHeardAt = System.currentTimeMillis() - (now - heard) / MS,
                sentBytes, receivedBytes.get(), moves,
            ),
        )
    }

    /** Ends the session. With [bye] the active path still carries the waiting small messages and a goodbye. */
    fun end(why: String, bye: Boolean = false) {
        val waiting = lock.withLock {
            if (ended) return
            ended = true
            goodbye = why
            engine.forget(this)
            val last = active.takeIf { bye }
            paths.filter { it !== last }.forEach(::lose)
            if (last != null) {
                last.wake.signal()
                engine.scope.launch { delay(LINGER_MS); lock.withLock { lose(last) } }
            }
            outs.forEach { it.room.trySend(Unit) }
            asks.values.toList().also { asks.clear() }
        }
        mail.close()
        waiting.forEach { it.completeExceptionally(PeerGone(node)) }
    }
}
