package dev.toli.crew.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The battery settings a phone needs depend on its maker, which Android names in Build.MANUFACTURER or Build.BRAND. */
class MakerTest {
    @Test fun anIqooPhoneIsAVivoPhone() {
        assertEquals("vivo", makerOf("vivo", "iQOO"))
        assertEquals("a phone that names only its brand", "vivo", makerOf("iQOO", "iQOO"))
        assertEquals("vivo", makerOf("vivo", "vivo"))
        assertEquals("oplus", makerOf("OnePlus", "OnePlus"))
        assertEquals("samsung", makerOf("samsung", "samsung"))
        assertNull(makerOf("Google", "google"))
    }
}
