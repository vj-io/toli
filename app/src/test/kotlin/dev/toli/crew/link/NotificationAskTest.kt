package dev.toli.crew.link

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A phone that never pairs is asked about notifications at its first job, once: a no stays a no. */
class NotificationAskTest {
    @Test fun askedOnceWhereAndroidWouldHideTheNotice() {
        assertTrue(askNotifications(33, granted = false, asked = false))
        assertTrue(askNotifications(37, granted = false, asked = false))
        assertFalse("asked before, at a job or at Add a phone", askNotifications(37, granted = false, asked = true))
        assertFalse(askNotifications(37, granted = true, asked = false))
        assertFalse("before Android 13 there is nothing to ask", askNotifications(32, granted = false, asked = false))
    }
}
