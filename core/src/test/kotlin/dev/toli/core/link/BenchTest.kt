package dev.toli.core.link

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BenchTest {
    @Test fun `bench returns a delay and a rate, and all its bytes arrive`() = pair { a, b ->
        a.dial(b)
        val bench = LinkBench(a.engine)
        val echo = bench.echo(b.node, 1_000)
        assertEquals(1_000, echo.count)
        assertTrue(echo.minUs in 1..echo.medianUs && echo.medianUs <= echo.p95Us && echo.p95Us <= echo.maxUs, "$echo")
        val mbps = bench.throughput(b.node, 100)
        assertTrue(mbps > 0 && mbps.isFinite())
        // The answer comes after the data in the same lane, so by now B has every byte.
        b.until(a) { it!!.receivedBytes >= 100_000_000 }
        assertTrue(b.got.tryReceive().isFailure, "bench traffic must not reach the inbox")
        speed(mbps > 100, "loopback echo $echo, throughput ${mbps.toInt()} Mbit/s")
    }

    @Test fun `bench never reports a path as better than it is`() = pair { a, b ->
        Proxy(b.server.localPort).use { proxy ->
            proxy.delayMs = 10
            a.dial(b, port = proxy.port)
            val echo = LinkBench(a.engine).echo(b.node, 20)
            assertTrue(echo.minUs >= 20_000, "$echo on a path with 10 ms each way")
            proxy.delayMs = 0
            proxy.bytesPerSecond = 10_000_000
            val mbps = LinkBench(a.engine).throughput(b.node, 10)
            assertTrue(mbps > 0 && mbps < 81, "$mbps Mbit/s through an 80 Mbit/s path")
            speed(echo.minUs < 40_000 && mbps > 60, "20 ms path: ${echo.minUs} us, 80 Mbit/s path: ${mbps.toInt()} Mbit/s")
        }
    }
}
