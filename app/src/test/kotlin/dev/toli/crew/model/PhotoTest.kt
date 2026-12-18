package dev.toli.crew.model

import dev.toli.crew.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhotoTest {
    @Test fun aPhotoIsRefusedWithoutTheModelHereWhileBuildingOrWhenTheModelCannotSee() {
        assertEquals(R.string.photo_no_model, photoRefusal(localModel = false, jobRunning = false, readsImages = true))
        assertEquals(R.string.photo_no_model, photoRefusal(localModel = false, jobRunning = true, readsImages = null))
        assertEquals(R.string.photo_busy, photoRefusal(localModel = true, jobRunning = true, readsImages = true))
        assertEquals(R.string.photo_busy, photoRefusal(localModel = true, jobRunning = true, readsImages = false))
        assertEquals(R.string.photo_cannot, photoRefusal(localModel = true, jobRunning = false, readsImages = false))
        assertNull(photoRefusal(localModel = true, jobRunning = false, readsImages = true))
        assertNull("unknown is tried: the model call says what went wrong", photoRefusal(localModel = true, jobRunning = false, readsImages = null))
    }
}
