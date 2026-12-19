package dev.toli.crew

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** The gallery's record of the actions the screens ask for is readable by tests, so it must not hold a token. */
class GalleryRecordTest {
    @Test fun aGitHubTokenIsNotRecorded() {
        val entry = recorded("githubToken", arrayOf("ghp_SECRET_token_123"))
        assertFalse(entry, "ghp_SECRET_token_123" in entry)
    }

    @Test fun otherActionsAreRecordedWithTheirArguments() {
        assertEquals("ask(a tip calculator)", recorded("ask", arrayOf("a tip calculator")))
        assertEquals("closeJob()", recorded("closeJob", null))
    }
}
