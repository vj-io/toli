package dev.toli.crew.link

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Log
import dev.toli.core.NodeId
import dev.toli.core.ToliJson
import dev.toli.core.link.DirectGroup
import dev.toli.core.link.Friend
import dev.toli.core.link.FriendBook
import dev.toli.core.link.Identity
import dev.toli.core.link.Member
import dev.toli.core.link.loadIdentity
import dev.toli.core.link.newIdentity
import kotlinx.serialization.Serializable
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The crew this phone was last in. [anchor] is the phone whose Wi-Fi Direct group it used. [at] is wall-clock milliseconds. */
@Serializable
data class SavedCrew(val anchor: NodeId, val members: List<Member>, val frequency: Int = 0, val at: Long = 0)

/**
 * Identity, friends and last crew in one file that is encrypted with a key held by the Android Keystore and left out of backups.
 * The TLS key itself is not a Keystore key because the engine needs a plain key for TLS 1.3 on every supported Android version.
 */
class LinkStore(context: Context, private val file: File = File(context.noBackupFilesDir, "link.bin")) : FriendBook {
    @Serializable
    private data class Saved(
        val key: String, val cert: String,
        val friends: List<Friend> = emptyList(),
        /** Wi-Fi Direct groups by phone. Our own is the one we raise; a lead also makes one for each member. */
        val groups: Map<NodeId, DirectGroup> = emptyMap(),
        val crew: SavedCrew? = null,
    )

    private val disk = AtomicFile(file)
    val identity: Identity
    private var saved: Saved

    init {
        val name = phoneName(context)
        val old = read()
        if (old != null) {
            saved = old
            identity = loadIdentity(name, old.key.unbase64(), old.cert.unbase64())
        } else {
            identity = newIdentity(name)
            saved = Saved(identity.key.encoded.base64(), identity.cert.encoded.base64())
            write()
        }
    }

    @Synchronized override fun all(): List<Friend> = saved.friends
    @Synchronized override fun put(friend: Friend) = change { it.copy(friends = it.friends.filter { f -> f.node != friend.node } + friend) }
    @Synchronized override fun remove(node: NodeId) = change { it.copy(friends = it.friends.filter { f -> f.node != node }) }

    var crew: SavedCrew?
        @Synchronized get() = saved.crew
        @Synchronized set(value) = change { it.copy(crew = value) }

    /** The group [node] raises. Made once and kept, so that phones find it again after a restart without a new QR code. */
    @Synchronized fun group(node: NodeId): DirectGroup = saved.groups[node]
        ?: DirectGroup("DIRECT-${random(2)}-Toli-${random(4)}", random(20)).also { setGroup(node, it) }

    @Synchronized fun setGroup(node: NodeId, group: DirectGroup) = change { it.copy(groups = it.groups + (node to group)) }

    private fun change(edit: (Saved) -> Saved) {
        val next = edit(saved)
        if (next == saved) return
        saved = next
        write()
    }

    private fun read(): Saved? {
        if (!file.exists()) return null
        return runCatching {
            val bytes = disk.readFully()
            val plain = cipher(Cipher.DECRYPT_MODE, bytes.copyOf(IV)).doFinal(bytes, IV, bytes.size - IV)
            ToliJson.decodeFromString(Saved.serializer(), plain.decodeToString())
        }.onFailure {
            // Unreadable means the Keystore key is gone or the file is damaged. Pairing again is the only way on; keep the file for a look.
            Log.w("ToliLink", "Saved pairings cannot be read, starting new: ${it.javaClass.simpleName}")
            file.copyTo(File(file.path + ".bad"), overwrite = true)
        }.getOrNull()
    }

    private fun write() {
        val c = cipher(Cipher.ENCRYPT_MODE, null)
        val out = disk.startWrite()
        try {
            out.write(c.iv + c.doFinal(ToliJson.encodeToString(Saved.serializer(), saved).encodeToByteArray()))
            disk.finishWrite(out)
        } catch (e: Exception) {
            disk.failWrite(out)
            throw e
        }
    }

    private fun cipher(mode: Int, iv: ByteArray?): Cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
        if (iv == null) init(mode, key()) else init(mode, key(), GCMParameterSpec(128, iv))
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build(),
            )
        }.generateKey()
    }

    companion object {
        private const val ALIAS = "toli-link"
        private const val IV = 12
        private val LETTERS = ('a'..'z') + ('A'..'Z') + ('0'..'9')
        private val rng = SecureRandom()
        private fun random(n: Int) = String(CharArray(n) { LETTERS[rng.nextInt(LETTERS.size)] })
        private fun ByteArray.base64(): String = Base64.getEncoder().encodeToString(this)
        private fun String.unbase64(): ByteArray = Base64.getDecoder().decode(this)

        /** The name the owner gave this phone in Settings, else the model. */
        fun phoneName(context: Context): String =
            Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.trim()?.take(40)?.ifEmpty { null } ?: Build.MODEL
    }
}
