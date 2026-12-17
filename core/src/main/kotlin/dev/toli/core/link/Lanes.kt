package dev.toli.core.link

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import java.net.ProtocolException
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong

const val MAX_BLOB = 16 * 1024 * 1024
/** Largest message text (JSON) in bytes. */
const val MAX_JSON = 4 * 1024 * 1024

internal const val SMALL = 0
internal const val BULK = 1
/** Messages up to this size, header included, go through the small lane. */
internal const val SMALL_MAX = MAX_FRAME
/** Bytes one lane may send beyond what the receiver's collector has taken. */
internal const val CREDIT = 4L * 1024 * 1024
private const val WINDOW_MIN = 256L * 1024
private const val DATA_HEAD = 4 + 1 + 1 + 8
private const val MESSAGE_HEAD = 1 + 4 + 4

/** A message as it lies in a lane: type, length of the text, length of the blob (-1: none), text, blob. */
internal class Message(type: Byte, text: ByteArray, private val blob: ByteArray? = null) {
    private val front = ByteBuffer.allocate(MESSAGE_HEAD + text.size)
        .put(type).putInt(text.size).putInt(blob?.size ?: -1).put(text).array()
    val size = front.size + (blob?.size ?: 0)
    val lane = if (size <= SMALL_MAX) SMALL else BULK

    fun copy(at: Int, n: Int, to: ByteBuffer) {
        val fromFront = minOf(n, front.size - at).coerceAtLeast(0)
        if (fromFront > 0) to.put(front, at, fromFront)
        if (n > fromFront) to.put(blob!!, at + fromFront - front.size, n - fromFront)
    }
}

/**
 * The sending half of a lane. As in TCP, positions count bytes since the session began, so a resend may cut the bytes
 * into other frames than the first time. Guarded by the session's lock.
 */
internal class Outgoing(private val most: Long, private val delayNs: Long) {
    /** Held while a sender waits for room, so that waiting senders keep their order. */
    val turn = Mutex()
    val room = Channel<Unit>(Channel.CONFLATED)

    private val queue = ArrayDeque<Message>()
    private var start = 0L // position of queue[0]
    private var acked = 0L
    private var sent = 0L
    private var end = 0L
    private var limit = CREDIT
    // The message that holds position `sent`.
    private var at = 0
    private var atStart = 0L

    // Bytes in flight are held to what the path carries in about `delayNs`. Without this, a blob fills the socket
    // buffers and every small message waits behind megabytes.
    private var window = WINDOW_MIN
    private var probe = -1L
    private var probeTime = 0L
    private var probeBytes = 0L

    val waiting get() = minOf(end, limit, acked + window) - sent

    /** False when the queue is full. A single message always fits into an empty queue. */
    fun add(m: Message): Boolean {
        if (end > start && end - start + m.size > most) return false
        queue += m
        end += m.size
        return true
    }

    /** Adds one frame with up to [cap] bytes to [b]. */
    fun take(b: ByteBuffer, lane: Int, cap: Int, now: Long) {
        val n = minOf(waiting, (b.remaining() - DATA_HEAD).toLong(), cap.toLong()).toInt()
        if (n <= 0) return
        b.frame(Frame.DATA) {
            put(lane.toByte()).putLong(sent)
            var left = n
            while (left > 0) {
                val m = queue[at]
                val from = (sent - atStart).toInt()
                val k = minOf(left, m.size - from)
                m.copy(from, k, this)
                sent += k
                left -= k
                if (from + k == m.size) { atStart += m.size; at++ }
            }
        }
        if (probe < 0) { probe = sent; probeTime = now; probeBytes = sent - acked }
    }

    /** The peer has everything before [got] and takes bytes up to [newLimit]. */
    fun ack(got: Long, newLimit: Long, now: Long) {
        if (got > end) throw ProtocolException("Ack for bytes never sent")
        limit = maxOf(limit, newLimit)
        if (got <= acked) return
        acked = got
        if (probe in 0..acked) {
            val took = (now - probeTime).coerceAtLeast(1)
            val fits = (probeBytes.toDouble() * delayNs / took).toLong()
            // A quick answer to a few bytes says little about the path, so it never shrinks the window.
            window = (if (took > delayNs) fits else maxOf(window, fits)).coerceIn(WINDOW_MIN, CREDIT)
            probe = -1
        }
        while (queue.isNotEmpty() && start + queue.first().size <= acked) { start += queue.removeFirst().size; at-- }
        if (sent < acked) rewind()
        room.trySend(Unit)
    }

    /** Next bytes go out again from the last acknowledged one. Called on every change of path. */
    fun rewind() {
        sent = acked
        at = 0
        atStart = start
        probe = -1
        window = WINDOW_MIN
    }
}

/** The receiving half of a lane. Guarded by the session's receiving lock, except where noted. */
internal class Incoming {
    /** All bytes before this one have arrived. */
    @Volatile var got = 0L
        private set
    /** Bytes of whole messages that wait for the collector. */
    val unread = AtomicLong()
    /** The peer may send bytes before this position. Never goes back, because the peer may already have used it. */
    @Volatile private var granted = CREDIT

    private val head = ByteBuffer.allocate(MESSAGE_HEAD)
    private var type: Byte = 0
    private var text: ByteBuffer? = null
    private var blob: ByteBuffer? = null

    /** The limit to put into the next ack. Guarded by the session's lock. */
    fun grant(): Long = maxOf(granted, got - unread.get() + CREDIT).also { granted = it }

    /** Takes the new part of [b], which starts at [position], and calls [done] for each message it completes. */
    fun feed(position: Long, b: ByteBuffer, done: (type: Byte, text: ByteArray, blob: ByteArray?, size: Int) -> Unit) {
        val known = got - position
        if (position < 0 || known < 0) throw ProtocolException("Gap in a lane")
        if (position + b.remaining() > granted) throw ProtocolException("More than the agreed credit")
        if (known >= b.remaining()) return
        b.position(b.position() + known.toInt())
        val fresh = b.remaining()
        while (true) {
            val text = text ?: run {
                head.pour(b)
                if (head.hasRemaining()) null else open()
            } ?: break
            text.pour(b)
            blob?.pour(b)
            if (text.hasRemaining() || blob?.hasRemaining() == true) break
            val blob = blob
            this.text = null
            this.blob = null
            head.clear()
            done(type, text.array(), blob?.array(), MESSAGE_HEAD + text.capacity() + (blob?.capacity() ?: 0))
        }
        got += fresh
    }

    private fun open(): ByteBuffer {
        head.flip()
        type = head.get()
        val textSize = head.getInt()
        val blobSize = head.getInt()
        if (textSize !in 0..MAX_JSON || blobSize !in -1..MAX_BLOB) throw BadMessage("Message of $textSize and $blobSize bytes")
        blob = if (blobSize < 0) null else ByteBuffer.allocate(blobSize)
        return ByteBuffer.allocate(textSize).also { text = it }
    }
}

/** A frame was right but the stream of messages in it is not. Another path would only bring the same bytes again. */
internal class BadMessage(why: String) : Exception(why)

/** Moves as many bytes as both sides allow. */
private fun ByteBuffer.pour(from: ByteBuffer) {
    val n = minOf(remaining(), from.remaining())
    put(from.array(), from.position(), n)
    from.position(from.position() + n)
}
