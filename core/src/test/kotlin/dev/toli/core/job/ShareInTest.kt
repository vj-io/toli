package dev.toli.core.job

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ShareInTest {
    private val send = "android.intent.action.SEND"

    @Test fun `only a send of plain text or one image is taken, and the branch follows the type`() {
        assertEquals(ShareIn.Branch.TEXT, ShareIn.branch(send, "text/plain", hasText = true, hasStream = false))
        assertEquals(ShareIn.Branch.TEXT, ShareIn.branch(send, "TEXT/Plain; charset=utf-8", hasText = true, hasStream = true))
        assertEquals(ShareIn.Branch.IMAGE, ShareIn.branch(send, "image/jpeg", hasText = false, hasStream = true))
        assertEquals(ShareIn.Branch.IMAGE, ShareIn.branch(send, "image/*", hasText = true, hasStream = true))
        assertEquals(ShareIn.Branch.NONE, ShareIn.branch(send, "image/png", hasText = true, hasStream = false))
        assertEquals(ShareIn.Branch.NONE, ShareIn.branch(send, "text/plain", hasText = false, hasStream = true))
        assertEquals(ShareIn.Branch.NONE, ShareIn.branch(send, "application/pdf", hasText = true, hasStream = true))
        assertEquals(ShareIn.Branch.NONE, ShareIn.branch(send, null, hasText = true, hasStream = true))
        assertEquals(ShareIn.Branch.NONE, ShareIn.branch("android.intent.action.SEND_MULTIPLE", "image/png", hasText = false, hasStream = true))
        assertEquals(ShareIn.Branch.NONE, ShareIn.branch(null, "text/plain", hasText = true, hasStream = false))
        assertEquals(ShareIn.Branch.NONE, ShareIn.branch("android.intent.action.VIEW", "text/plain", hasText = true, hasStream = false))
    }

    @Test fun `control and direction characters go, lines and tabs become spaces`() {
        assertEquals("ab c d", ShareIn.clean("a\u0000b\u001B c\r\n\td\u0007"))
        assertEquals("abc", ShareIn.clean("a‮b⁦c⁩"))
        assertEquals("ab", ShareIn.clean("a\u0085b"))
        assertEquals("मेरी दुकान", ShareIn.clean("  मेरी\n\nदुकान "))
    }

    @Test fun `nothing left after cleaning is no text`() {
        assertEquals(null, ShareIn.clean(""))
        assertEquals(null, ShareIn.clean(" \n\t\u0000 "))
    }

    @Test fun `text over the cap is refused, not cut`() {
        assertEquals("x".repeat(ShareIn.MAX_TEXT), ShareIn.clean("x".repeat(ShareIn.MAX_TEXT)))
        assertEquals(null, ShareIn.clean("x".repeat(ShareIn.MAX_TEXT + 1)))
        assertTrue(ShareIn.tooLong("x".repeat(ShareIn.MAX_TEXT + 1)))
        assertTrue(!ShareIn.tooLong("x".repeat(ShareIn.MAX_TEXT)))
        // control characters do not count against the cap; only length of the raw text decides, so a flood of them is refused too
        assertTrue(ShareIn.tooLong("\u0000".repeat(ShareIn.MAX_TEXT + 1)))
    }

    @Test fun `shared text joins the field and the field limit holds`() {
        assertEquals("a register", ShareIn.append("", "a register", 100))
        assertEquals("my shop a register", ShareIn.append("my shop", "a register", 100))
        assertEquals("my shop a r", ShareIn.append("my shop", "a register", 11))
        assertEquals("abc", ShareIn.append("abcdef", "x", 3))
    }

    @Test fun `an image is refused above its byte cap`() {
        assertTrue(ShareIn.imageTooBig(ShareIn.MAX_IMAGE_BYTES + 1))
        assertTrue(!ShareIn.imageTooBig(ShareIn.MAX_IMAGE_BYTES))
    }
}
