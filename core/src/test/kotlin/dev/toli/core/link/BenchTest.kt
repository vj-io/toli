package dev.toli.core.link

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BenchTest {
    @Test fun `bench measures a running pair`() = pair { a, b ->
        a.dial(b)
        val bench = LinkBench(a.engine)
        bench.echo(b.node, 500) // warm up
        val echo = bench.echo(b.node, 1_000)
        val mbps = bench.throughput(b.node, 100)
        println("loopback echo $echo, throughput ${mbps.toInt()} Mbit/s")
        assertEquals(1_000, echo.count)
        assertTrue(echo.minUs in 1..echo.medianUs && echo.medianUs <= echo.p95Us && echo.p95Us <= echo.maxUs)
        assertTrue(mbps > 100)
        assertTrue(b.got.tryReceive().isFailure, "bench traffic must not reach the inbox")
    }

    @Test fun `bench reports the delay and the rate of the path`() = pair { a, b ->
        Proxy(b.server.localPort).use { proxy ->
            proxy.delayMs = 10
            a.dial(b, port = proxy.port)
            val echo = LinkBench(a.engine).echo(b.node, 20)
            assertTrue(echo.minUs in 20_000..40_000, "$echo")
            proxy.delayMs = 0
            proxy.bytesPerSecond = 10_000_000
            val mbps = LinkBench(a.engine).throughput(b.node, 10)
            // A busy build machine makes it slower. Faster than the path would mean that the clock stops too early.
            assertTrue(mbps in 30.0..81.0, "$mbps Mbit/s through an 80 Mbit/s path")
        }
    }
}
