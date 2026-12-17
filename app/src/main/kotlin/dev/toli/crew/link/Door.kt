package dev.toli.crew.link

import java.io.IOException
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/**
 * One listening port on all interfaces, seen by the engine as two server sockets, because it wants to know over which
 * kind of path each phone came in. The port stays the same across restarts when it is free, so saved addresses keep working.
 */
internal class Door(preferredPort: Int = PORT, private val isDirect: (InetAddress) -> Boolean = ::onWifiDirect) {
    private val real = try { ServerSocket(preferredPort) } catch (_: IOException) { ServerSocket(0) }
    val port: Int get() = real.localPort
    val lan: ServerSocket = Side()
    val direct: ServerSocket = Side()

    init {
        thread(name = "toli-door", isDaemon = true) {
            while (!real.isClosed) {
                val socket = try {
                    real.accept()
                } catch (_: IOException) {
                    // Also a passing lack of file descriptors. Without the pause that would spin.
                    if (!real.isClosed) Thread.sleep(100)
                    continue
                }
                ((if (isDirect(socket.localAddress)) direct else lan) as Side).give(socket)
            }
        }
    }

    fun close() {
        real.close(); lan.close(); direct.close()
    }

    private inner class Side : ServerSocket() {
        private val waiting = LinkedBlockingQueue<Any>(BACKLOG)

        fun give(s: Socket) { if (isClosed || !waiting.offer(s)) s.close() }

        override fun accept(): Socket {
            if (isClosed) throw SocketException("closed")
            return waiting.take() as? Socket ?: throw SocketException("closed")
        }

        override fun close() {
            super.close()
            while (true) (waiting.poll() as? Socket ?: break).close()
            waiting.offer(Unit) // wakes accept()
        }

        override fun getLocalPort() = real.localPort
    }

    companion object {
        const val PORT = 47_800
        private const val BACKLOG = 16

        private fun onWifiDirect(local: InetAddress) =
            runCatching { NetworkInterface.getByInetAddress(local)?.name?.startsWith("p2p") }.getOrNull() ?: false
    }
}
