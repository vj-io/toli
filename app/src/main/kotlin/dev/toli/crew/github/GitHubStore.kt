package dev.toli.crew.github

import android.content.Context
import dev.toli.crew.model.Seal

/**
 * The GitHub token of this phone, encrypted with its own AndroidKeyStore key ([Seal]). Only the encrypted bytes and the login
 * (not a secret) are in preferences. The token is returned by [token] alone: it is in no log, message or toString().
 */
class GitHubStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("toli_github", Context.MODE_PRIVATE)
    private val seal = Seal("toli.github.key")

    fun save(token: String, login: String) {
        prefs.edit().putString("token", seal.seal(token.trim())).putString("login", login).commit()
    }

    /** The token, or "" when none is saved or it cannot be decrypted any more (then it is dropped, so the person signs in again). */
    fun token(): String {
        val stored = prefs.getString("token", null) ?: return ""
        return seal.open(stored) ?: run { clear(); "" }
    }

    /** Who is signed in; "" when nobody is. Reads no key. */
    fun login(): String = if (prefs.contains("token")) prefs.getString("login", "").orEmpty() else ""

    fun clear() { prefs.edit().clear().commit() }

    /** The issues Toli took (GitHubSync's record, no secret). Their own file, so signing out keeps them: an answered issue is not taken again. */
    private val issues = context.applicationContext.getSharedPreferences("toli_github_issues", Context.MODE_PRIVATE)
    fun issues(): String = issues.getString("taken", "").orEmpty()
    fun saveIssues(text: String) { issues.edit().putString("taken", text).commit() }

    override fun toString() = "GitHubStore"
}
