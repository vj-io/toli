package dev.toli.core.agent

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PhotoRequestTest {
    @Test fun `the prompt asks for the request in the language of the app`() {
        val en = PhotoRequest.prompt(hindi = false)
        val hi = PhotoRequest.prompt(hindi = true)
        assertContains(en, "in English")
        assertFalse("Hindi" in en)
        assertContains(hi, "in Hindi")
        assertTrue(hi.any { it in 'ऀ'..'ॿ' }, "the Hindi prompt shows a Hindi example")
        for (p in listOf(en, hi)) {
            assertContains(p, "NONE")
            assertContains(p, "names")  // never copy people's names from the page
        }
    }

    @Test fun `vision never runs on the GPU, whatever the model file names`() {
        val kinds = listOf("CPU", "GPU", "NPU")
        val named = listOf(null) + (0 until (1 shl kinds.size)).map { bits -> kinds.filterIndexed { i, _ -> bits shr i and 1 == 1 } }
        assertEquals(9, named.size)
        for (n in named) PhotoRequest.visionBackend(n).let { assertTrue(it == null || it == "CPU", "$n gave $it") }
        assertEquals("CPU", PhotoRequest.visionBackend(null))
        assertEquals("CPU", PhotoRequest.visionBackend(listOf("GPU", "CPU")))
        assertNull(PhotoRequest.visionBackend(listOf("GPU")))
        assertNull(PhotoRequest.visionBackend(listOf("GPU", "NPU")))
    }

    @Test fun `a plain answer is trimmed and kept`() {
        assertEquals("A milk register. Show the total.", PhotoRequest.clean("  \nA milk register. Show the total.\n  "))
    }

    @Test fun `labels, quotes, fences and bullets are taken off and lines joined`() {
        assertEquals("A milk register. Show the total.", PhotoRequest.clean("Request: \"A milk register. Show the total.\""))
        assertEquals("A milk register. Show the total.", PhotoRequest.clean("```\nA milk register.\nShow the total.\n```"))
        assertEquals("A milk register. Show the total.", PhotoRequest.clean("- A milk register.\n- Show the total."))
        assertEquals("A milk register.", PhotoRequest.clean("**A milk register.**"))
    }

    @Test fun `no register in the photo gives nothing`() {
        for (none in listOf("NONE", "none.", " NONE\n", "NONE. The photo shows a cat.", "", "  ", "\"NONE\"")) assertNull(PhotoRequest.clean(none), none)
        assertEquals("Nonetheless a milk register.", PhotoRequest.clean("Nonetheless a milk register."))
    }

    @Test fun `a long answer is cut at the end of a sentence within the limit`() {
        val sentence = "Show the total for each day of the month. "
        val long = sentence.repeat(40)
        val cut = PhotoRequest.clean(long)!!
        assertTrue(cut.length <= PhotoRequest.MAX_CHARS, "${cut.length}")
        assertTrue(cut.endsWith("month."), cut)
        assertTrue(cut.length > PhotoRequest.MAX_CHARS - sentence.length, "cut too early: ${cut.length}")
    }

    @Test fun `a long answer without sentence ends is cut between words`() {
        val cut = PhotoRequest.clean("milk ".repeat(200))!!
        assertTrue(cut.length <= PhotoRequest.MAX_CHARS, "${cut.length}")
        assertTrue(cut.endsWith("milk…"), cut)
    }

    @Test fun `numbers as long as a phone number are dropped and small ones kept`() {
        assertEquals("Each customer, with a phone number like. Show 10 students and 250 rupees.", PhotoRequest.clean("Each customer, with a phone number like 9876543210. Show 10 students and 250 rupees."))
        assertEquals("Call to remind.", PhotoRequest.clean("Call +919876543210 to remind."))
        assertEquals("फ़ोन नंबर लिखूँ।", PhotoRequest.clean("फ़ोन नंबर ९८७६५४३२१० लिखूँ।"))
        assertEquals("Order 123456789 stays.", PhotoRequest.clean("Order 123456789 stays."))
    }

    @Test fun `Hindi survives whole and is cut at the Hindi full stop`() {
        val hindi = "दूध का हिसाब रखने वाला ऐप। हर दिन कितने लीटर आए, लिखूँ।"
        assertEquals(hindi, PhotoRequest.clean("माँग: $hindi"))
        val cut = PhotoRequest.clean("हर दिन का कुल दूध दिखाओ। ".repeat(40))!!
        assertTrue(cut.length <= PhotoRequest.MAX_CHARS, "${cut.length}")
        assertTrue(cut.endsWith("दिखाओ।"), cut)
    }
}
