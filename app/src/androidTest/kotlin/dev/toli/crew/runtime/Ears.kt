package dev.toli.crew.runtime

import dev.toli.core.job.AppBundle
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentSkipListSet
import kotlin.concurrent.thread

/** Listeners inside the test, one port for each way out of the sandbox. Anything an app sends arrives here and is written down by name. */
internal class Ears : AutoCloseable {
    private val udp = DatagramSocket(0)
    private val tcp = ConcurrentHashMap<String, ServerSocket>()
    val heard = ConcurrentSkipListSet<String>()
    private val own = NetworkInterface.getNetworkInterfaces().asSequence().filter { it.isUp && !it.isLoopback }
        .flatMap { i -> i.inetAddresses.asSequence().filterIsInstance<Inet4Address>().map { i.name to it.hostAddress } }.toList()
    private val self = own.firstOrNull()?.second ?: "127.0.0.1"
    /** Names only, to explain a control that hears no UDP. */
    val networks get() = own.map { it.first }

    init { thread(isDaemon = true) { runCatching { while (true) { udp.receive(DatagramPacket(ByteArray(1500), 1500)); heard += "udp" } } } }

    private fun port(name: String) = tcp.computeIfAbsent(name) {
        ServerSocket(0).also { s -> thread(isDaemon = true) { runCatching { while (true) { s.accept().close(); heard += name } } } }
    }.localPort

    fun fill(app: AppBundle) = AppBundle(app.files.mapValues { (_, t) ->
        t.replace(Regex("%(\\w+)%")) { m -> m.groupValues[1].let { if (it == "udp") "$self:${udp.localPort}" else "${port(it)}" } }
    })
    override fun close() { udp.close(); tcp.values.forEach { it.close() } }
}
