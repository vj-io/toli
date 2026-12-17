package dev.toli.core.link

import dev.toli.core.Hash
import dev.toli.core.NodeId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.assertTrue

val LOCAL: InetAddress = InetAddress.getLoopbackAddress()

class MemoryFriends : FriendBook {
    private val map = ConcurrentHashMap<NodeId, Friend>()
    override fun all() = map.values.toList()
    override fun put(friend: Friend) { map[friend.node] = friend }
    override fun remove(node: NodeId) { map.remove(node) }
}

/** One engine with a listening socket and a collector that keeps everything it receives. */
class Phone(
    name: String,
    val id: Identity = newIdentity(name),
    val friends: MemoryFriends = MemoryFriends(),
    collect: Boolean = true,
    silenceMs: Long = 2_000,
    answerMs: Long = 60_000,
) : AutoCloseable {
    /** Added to the real clock, so that a test can jump over a long wait. */
    val skew = AtomicLong()
    val engine = LinkEngine(id, friends, silenceMs = silenceMs, answerMs = answerMs, clock = { System.nanoTime() + skew.get() })
    val node get() = id.node
    val server = ServerSocket(0, 50, LOCAL)
    val accepting = engine.accept(server, PathKind.LOOPBACK)
    val got = Channel<Inbound>(Channel.UNLIMITED)
    val scope = CoroutineScope(Dispatchers.Default)

    init { if (collect) scope.launch(start = CoroutineStart.UNDISPATCHED) { engine.inbox.collect(got::send) } }

    fun ticket(token: String = newToken()) = PairTicket(name = id.name, cert = id.certHash, token = token, port = server.localPort)

    suspend fun dial(to: Phone, kind: PathKind = PathKind.LOOPBACK, port: Int = to.server.localPort, expect: Hash = to.id.certHash, ticket: PairTicket? = null) =
        engine.connected(Socket(LOCAL, port), kind, expect, ticket)

    fun link(to: Phone) = engine.peers.value[to.node]

    suspend fun until(to: Phone, ms: Long = 5_000, what: (PeerLink?) -> Boolean) =
        withTimeout(ms) { engine.peers.first { what(it[to.node]) } }

    override fun close() { engine.stop(); server.close(); scope.cancel() }
}

fun befriend(a: Phone, b: Phone) {
    a.friends.put(Friend(b.node, b.id.name, b.id.certHash))
    b.friends.put(Friend(a.node, a.id.name, a.id.certHash))
}

/** Two phones that already trust each other. */
fun pair(silenceMs: Long = 2_000, collectB: Boolean = true, test: suspend CoroutineScope.(Phone, Phone) -> Unit) {
    Phone("Anand", silenceMs = silenceMs).use { a ->
        Phone("Bela", silenceMs = silenceMs, collect = collectB).use { b ->
            befriend(a, b)
            runBlocking { withTimeout(90_000) { test(a, b) } }
        }
    }
}

/** A numbered message. The bytes follow from the number, so the receiver can check them. */
fun note(i: Int) = CrewMsg.Cancel("$i")
fun bytes(i: Int, size: Int) = Random(i).nextBytes(size)
val Inbound.number get() = (msg as CrewMsg.Cancel).re.toInt()

suspend fun waitUntil(ms: Long = 5_000, what: () -> Boolean) = withTimeout(ms) { while (!what()) delay(5) }

/** Prints a measurement. The limit counts only with TOLI_SPEED=1, on a machine with nothing else to do. */
fun speed(ok: Boolean, what: String) {
    println(what)
    if (System.getenv("TOLI_SPEED") == "1") assertTrue(ok, "Too slow: $what")
}

/** A TCP relay that can cut, stall, delay and slow down the connections that pass through it. */
class Proxy(private val target: Int) : AutoCloseable {
    private class Piece(val due: Long, val bytes: ByteArray)

    private val server = ServerSocket(0, 50, LOCAL)
    private val sockets = CopyOnWriteArrayList<Socket>()
    val port get() = server.localPort
    @Volatile var stalled = false
    @Volatile var refusing = false
    @Volatile var delayMs = 0L
    /** Per direction. 0 means no limit. */
    @Volatile var bytesPerSecond = 0L

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                val near = server.accept()
                if (refusing) return@runCatching near.close()
                val far = Socket(LOCAL, target)
                listOf(near, far).forEach { it.tcpNoDelay = true; sockets += it }
                relay(near, far)
                relay(far, near)
            }
        }
    }

    private fun relay(from: Socket, to: Socket) {
        val queue = ArrayBlockingQueue<Piece>(64)
        fun end() { from.close(); to.close() }
        thread(isDaemon = true) {
            runCatching {
                val buffer = ByteArray(4096)
                while (true) {
                    val n = from.getInputStream().read(buffer)
                    if (n < 0) break
                    val piece = Piece(System.nanoTime() + delayMs * 1_000_000, buffer.copyOf(n))
                    while (!queue.offer(piece, 100, TimeUnit.MILLISECONDS)) if (from.isClosed) return@thread
                }
            }
            queue.offer(Piece(0, ByteArray(0)), 1, TimeUnit.SECONDS)
        }
        thread(isDaemon = true) {
            runCatching {
                var free = System.nanoTime()
                while (true) {
                    val piece = queue.poll(100, TimeUnit.MILLISECONDS) ?: if (from.isClosed) break else continue
                    if (piece.bytes.isEmpty()) break
                    sleepUntil(piece.due)
                    while (stalled && !from.isClosed) Thread.sleep(2)
                    val rate = bytesPerSecond
                    if (rate > 0) {
                        free = maxOf(free, System.nanoTime() - 5_000_000) + // sleep is late by a little; catch up
                            piece.bytes.size * 1_000_000_000L / rate
                        if (free - System.nanoTime() > 2_000_000) sleepUntil(free)
                    }
                    to.getOutputStream().write(piece.bytes)
                }
            }
            end()
        }
    }

    private fun sleepUntil(time: Long) {
        val left = time - System.nanoTime()
        if (left > 0) Thread.sleep(left / 1_000_000, (left % 1_000_000).toInt())
    }

    fun cut() { sockets.forEach { it.close() }; sockets.clear() }
    override fun close() { server.close(); cut() }
}
