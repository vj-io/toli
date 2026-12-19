package dev.toli.crew

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareStringsTest {
    private fun share(dir: String) = File("src/main/res/$dir/strings.xml").readText().let { x ->
        Regex("<string name=\"(share_[a-z_]+)\">([^<]+)</string>").findAll(x).associate { it.groupValues[1] to it.groupValues[2] }
    }

    @Test fun everyShareLineHasHindiUnderTheSameKey() {
        val en = share("values"); val hi = share("values-hi")
        assertTrue(en.size >= 5)
        assertEquals(en.keys, hi.keys)
        for ((k, v) in hi) assertTrue("$k has no Devanagari", v.any { it in 'ऀ'..'ॿ' })
    }

    @Test fun theManifestTakesOnlyPlainTextAndImagesFromSend() {
        val m = File("src/main/AndroidManifest.xml").readText()
        assertTrue("android.intent.action.SEND\"" in m)
        assertTrue("android:mimeType=\"text/plain\"" in m && "android:mimeType=\"image/*\"" in m)
        assertTrue("SEND_MULTIPLE" !in m)
    }
}
