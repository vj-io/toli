package dev.toli.core.agent

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CalcTest {
    @Test fun arithmetic() = mapOf(
        "750" to 750.0, "840+840*15/100" to 966.0, "(900 + 300) / 4" to 300.0, "-5+2" to -3.0, "1,25,000.50 × 2" to 250001.0,
        "10-2-3" to 5.0, "100/10/2" to 5.0, "2*-3" to -6.0, "₹1,200 ÷ 3" to 400.0, "((1))" to 1.0,
    ).forEach { (text, want) -> assertEquals(want, calculate(text)!!, 1e-9, text) }

    @Test fun `anything else is refused`() =
        listOf("", "abc", "1/0", "2+", "(1", "1)", "1 2x", "alert(1)", "1..2", "(".repeat(150) + "1", "9".repeat(400)).forEach { assertNull(calculate(it), it) }
}
