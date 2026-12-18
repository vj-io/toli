package dev.toli.crew.model

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class Brain { LOCAL, CLOUD }

/**
 * Which brain to use and how to reach it. The key is encrypted with an AES-GCM key that lives in AndroidKeyStore and never leaves it;
 * only the encrypted bytes are in preferences. The key is never logged or returned by anything but [key].
 */
class BrainStore(context: Context, prefsName: String = "toli_brain") {
    private val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    private val alias = "toli.brain.key.$prefsName"

    var baseUrl: String
        get() = prefs.getString("baseUrl", "") ?: ""
        set(v) { prefs.edit().putString("baseUrl", v.trim()).apply() }
    var modelName: String
        get() = prefs.getString("model", "") ?: ""
        set(v) { prefs.edit().putString("model", v.trim()).apply() }
    /** A cheaper model on the same address and key for checks and first versions; empty for none. */
    var cheapModel: String
        get() = prefs.getString("cheap", "") ?: ""
        set(v) { prefs.edit().putString("cheap", v.trim()).apply() }
    var brain: Brain
        get() = Brain.entries.firstOrNull { it.name == prefs.getString("brain", null) } ?: Brain.LOCAL
        set(v) { prefs.edit().putString("brain", v.name).apply() }
    var spendCapUsd: Double
        get() = prefs.getString("cap", null)?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 } ?: DEFAULT_CAP_USD
        set(v) { require(v.isFinite() && v >= 0); prefs.edit().putString("cap", v.toString()).apply() }

    val hasKey: Boolean get() = prefs.contains("key")

    fun saveKey(key: String) {
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, secret()) }
        val blob = c.iv + c.doFinal(key.trim().toByteArray())
        prefs.edit().putString("key", Base64.encodeToString(blob, Base64.NO_WRAP)).commit()
    }

    /** The key, or "" when none is saved or it cannot be decrypted any more (then it is dropped, so the user is asked again). */
    fun key(): String {
        val blob = prefs.getString("key", null)?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() } ?: return ""
        return try {
            val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, blob, 0, IV_BYTES)) }
            String(c.doFinal(blob, IV_BYTES, blob.size - IV_BYTES))
        } catch (e: Exception) {
            clearKey(); ""
        }
    }

    fun clearKey() { prefs.edit().remove("key").commit() }

    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
        }.generateKey()
    }

    companion object {
        /** The team's budget for the whole contest is 50 US dollars, so the default stays well under it. */
        const val DEFAULT_CAP_USD = 10.0
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
    }
}
