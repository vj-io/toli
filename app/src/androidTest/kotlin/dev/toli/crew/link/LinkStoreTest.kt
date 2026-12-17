package dev.toli.crew.link

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.toli.core.link.Friend
import dev.toli.core.link.Member
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class LinkStoreTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val file = File(context.cacheDir, "link-test.bin")
    private val bad = File(file.path + ".bad")
    private val friend = Friend("ab".repeat(8), "Galaxy A17", "ab".repeat(32))

    @After fun clean() { file.delete(); bad.delete() }

    @Test fun everythingComesBackAfterARestart() {
        val a = LinkStore(context, "Test phone", file)
        a.put(friend); a.put(friend.copy(name = "Renamed"))
        val group = a.group(a.identity.node)
        val crew = SavedCrew(friend.node, listOf(Member(friend.node, "A", friend.certHash)), 2437, 5)
        a.crew = crew
        val b = LinkStore(context, "Test phone", file)
        assertEquals(a.identity.node, b.identity.node)
        assertArrayEquals(a.identity.key.encoded, b.identity.key.encoded)
        assertEquals(listOf(friend.copy(name = "Renamed")), b.all())
        assertEquals(group, b.group(b.identity.node))
        assertEquals(crew, b.crew)
        b.remove(friend.node); b.crew = null
        val c = LinkStore(context, "Test phone", file)
        assertTrue(c.all().isEmpty()); assertNull(c.crew)
    }

    @Test fun nothingReadableIsOnDisk() {
        val a = LinkStore(context, "Test phone", file).apply { put(friend) }
        val raw = file.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(raw.contains(friend.name)); assertFalse(raw.contains(friend.certHash))
        assertFalse(raw.contains(a.identity.key.encoded.toString(Charsets.ISO_8859_1)))
    }

    @Test fun aDamagedFileMeansANewIdentityNotACrash() {
        val a = LinkStore(context, "Test phone", file).apply { put(friend) }
        file.writeBytes(file.readBytes().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() })
        val b = LinkStore(context, "Test phone", file)
        assertNotEquals(a.identity.node, b.identity.node)
        assertTrue(b.all().isEmpty())
        assertTrue("the unreadable file is kept", bad.exists())
    }

    @Test fun groupsAreUsableAndDifferPerPhone() {
        val s = LinkStore(context, "Test phone", file)
        val one = s.group("a"); val two = s.group("b")
        assertNotEquals(one, two)
        assertTrue(one.ssid.toByteArray().size <= 32 && Regex("DIRECT-[a-zA-Z0-9]{2}.*").matches(one.ssid))
        assertTrue(one.pass.length in 8..63)
    }
}
