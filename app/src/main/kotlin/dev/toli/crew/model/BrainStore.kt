package dev.toli.crew.model

import android.content.Context

enum class Brain { LOCAL, CLOUD }

/**
 * Which brain to use and how to reach it. The key is encrypted with an AES-GCM key that lives in AndroidKeyStore and never leaves it;
 * only the encrypted bytes are in preferences. The key is never logged or returned by anything but [key].
 */
class BrainStore(context: Context, prefsName: String = "toli_brain") {
    private val prefs = context.applicationContext.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    private val seal = Seal("toli.brain.key.$prefsName")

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
        prefs.edit().putString("key", seal.seal(key.trim())).commit()
    }

    /** The key, or "" when none is saved or it cannot be decrypted any more (then it is dropped, so the user is asked again). */
    fun key(): String {
        val stored = prefs.getString("key", null) ?: return ""
        return seal.open(stored) ?: run { clearKey(); "" }
    }

    fun clearKey() { prefs.edit().remove("key").commit() }

    companion object {
        /** The team's budget for the whole contest is 50 US dollars, so the default stays well under it. */
        const val DEFAULT_CAP_USD = 10.0
    }
}
