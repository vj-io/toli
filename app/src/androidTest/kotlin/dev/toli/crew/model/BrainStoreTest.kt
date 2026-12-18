package dev.toli.crew.model

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BrainStoreTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val name = "toli_brain_test"
    private val secret = "sk-test-0123456789abcdef"

    @After fun cleanUp() { BrainStore(ctx, name).clearKey(); ctx.deleteSharedPreferences(name) }

    @Test fun roundTripSurvivesANewInstance() {
        val a = BrainStore(ctx, name)
        a.baseUrl = " https://api.example.test/v1 "; a.modelName = "some/model"; a.brain = Brain.CLOUD; a.spendCapUsd = 12.5
        a.saveKey(secret)
        val b = BrainStore(ctx, name) // what a restart sees
        assertEquals("https://api.example.test/v1", b.baseUrl)
        assertEquals("some/model", b.modelName)
        assertEquals(Brain.CLOUD, b.brain)
        assertEquals(12.5, b.spendCapUsd, 0.0)
        assertTrue(b.hasKey)
        assertEquals(secret, b.key())
    }

    @Test fun keyIsNotInPlainTextOnDisk() {
        BrainStore(ctx, name).saveKey(secret)
        val xml = File(ctx.applicationInfo.dataDir, "shared_prefs/$name.xml").readText()
        assertFalse(secret in xml)
        assertTrue("name=\"key\"" in xml) // positive control: the file was read and does hold the entry
    }

    @Test fun clearKeyRemovesIt() {
        val s = BrainStore(ctx, name); s.saveKey(secret); s.clearKey()
        assertFalse(s.hasKey); assertEquals("", s.key())
    }

    @Test fun twoSavesUseDifferentIvAndBothDecrypt() {
        val s = BrainStore(ctx, name)
        s.saveKey(secret)
        val first = ctx.getSharedPreferences(name, Context.MODE_PRIVATE).getString("key", null)
        s.saveKey(secret)
        assertTrue(first != ctx.getSharedPreferences(name, Context.MODE_PRIVATE).getString("key", null))
        assertEquals(secret, s.key())
    }

    @Test fun damagedKeyBlobIsDroppedNotThrown() {
        val s = BrainStore(ctx, name); s.saveKey(secret)
        ctx.getSharedPreferences(name, Context.MODE_PRIVATE).edit().putString("key", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA").commit()
        assertEquals("", s.key()); assertFalse(s.hasKey)
    }

    @Test fun aStoredEntryThatIsNotBase64IsDroppedNotThrown() {
        val s = BrainStore(ctx, name); s.saveKey(secret)
        ctx.getSharedPreferences(name, Context.MODE_PRIVATE).edit().putString("key", "not base64!").commit()
        assertTrue(s.hasKey) // positive control: the bad entry is there before key() reads it
        assertEquals("", s.key()); assertFalse(s.hasKey)
    }

    @Test fun defaultsWhenNothingSaved() {
        val s = BrainStore(ctx, name)
        assertEquals(Brain.LOCAL, s.brain); assertEquals(BrainStore.DEFAULT_CAP_USD, s.spendCapUsd, 0.0); assertEquals("", s.key())
    }
}
