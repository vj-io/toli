package dev.toli.crew.runtime

import dev.toli.core.ToliJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/** One call of a built app to the phone, as [Bridge.read] lets it through. */
internal sealed interface Ask {
    data class Vibrate(val ms: Long) : Ask
    data class Remind(val id: String, val at: Long, val title: String, val text: String) : Ask
    data class Cancel(val id: String) : Ask
    /** Opens the system share sheet with [text]. The owner picks where it goes there; Toli sends nothing itself. */
    data class Share(val text: String) : Ask
}

/**
 * What the bridge keeps of one app: the owner's answer, null until there is one, each pending reminder,
 * and when the app set its new reminders of the last day, so that the daily limit also counts those that came.
 */
@Serializable
internal data class Grant(val allowed: Boolean? = null, val reminders: Map<String, Due> = emptyMap(), val made: List<Long> = emptyList())

/** A pending reminder, all of it, so that it can be set again after the phone restarts. */
@Serializable
internal data class Due(val at: Long, val title: String = "", val text: String = "")

/**
 * An app's name as Toli shows it in its own question and notification: letters and digits of any script with their marks, the two joiners
 * Devanagari needs, spaces and plain punctuation. Everything else goes, so no quote or look-alike can end Toli's sentence and no mark turns text around.
 * Where it is shown, the name is also set apart from Toli's own words with BidiFormatter.
 */
internal fun plainName(name: String) =
    name.replace(Regex("[\\p{Cc}\\p{Z}]"), " ").replace(Regex("[^\\p{L}\\p{M}\\p{N}\u200C\u200D '.,:!?&()-]"), "").trim()

/**
 * Text an app shares, as the share sheet gets it: line breaks stay, every other control character and each mark that turns text around becomes a space.
 * Letters of any script, their marks and the joiners Devanagari needs stay, and so do symbols like ₹ and emoji. Cut to [Bridge.SHARE] characters.
 */
internal fun plainText(text: String) =
    text.replace("\r\n", "\n").replace(Regex("[\\p{Cc}&&[^\\n]]|[\u202A-\u202E\u2066-\u2069]"), " ").trim().take(Bridge.SHARE)

/**
 * The one door from a built app to the phone: vibrate, set a reminder, cancel one, open the share sheet. Nothing else passes, and nothing before the owner allows it.
 * Every limit is kept here, on Toli's side; the page's script only carries the calls. No Android in this file, so the limits are tested on a computer.
 *
 * [load] and [keep] hold the app's [Grant]. [question] asks the owner, false when it cannot now (another question is open), and hears yes, no,
 * or null when the question was closed without a button. Only a yes or a no is kept; a closed question counts as no until this bridge is gone,
 * which is when the app closes. A question that could not be shown is asked on the next call.
 * [phone] does what was allowed and says whether it could: on a test phone it only writes it down.
 * A share sheet counts as open from the moment it opens until [back]: one at a time, and at most [SHARES] a minute.
 */
internal class Bridge(
    private val load: () -> Grant,
    private val keep: (Grant) -> Unit,
    private val question: (answer: (Boolean?) -> Unit) -> Boolean,
    private val phone: (Ask) -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private var buzzed: Long? = null
    private var sharing = false
    private val shared = ArrayDeque<Long>()
    private var waiting: MutableList<Pair<Ask, (Boolean) -> Unit>>? = null
    private var unanswered = false

    /** [reply] hears whether [ask] was done. Calls that come while the owner is being asked wait for the same answer, up to [WAITING] of them. */
    fun call(ask: Ask?, reply: (Boolean) -> Unit) {
        if (ask == null) return reply(false)
        when (load().allowed) {
            true -> reply(use(ask))
            false -> reply(false)
            null -> if (unanswered) reply(false) else waiting?.let { if (it.size < WAITING) it += ask to reply else reply(false) } ?: run {
                waiting = mutableListOf(ask to reply)
                val shown = question { yes ->
                    if (yes != null) keep(load().copy(allowed = yes)) else unanswered = true
                    for ((a, r) in waited()) r(yes == true && use(a))
                }
                if (!shown) for ((_, r) in waited()) r(false)
            }
        }
    }

    /** The share sheet closed: the app is in front again. */
    fun back() { sharing = false }

    private fun waited() = waiting.orEmpty().also { waiting = null }

    private fun use(ask: Ask): Boolean {
        val t = now()
        val grant = load()
        val pending = grant.reminders.filterValues { it.at > t } // a reminder that is due no longer counts toward the pending limit
        val made = grant.made.filter { it > t - DAY } // but it does toward the daily one
        val next = when (ask) {
            is Ask.Vibrate -> if (buzzed.let { it != null && t - it < GAP }) return false else grant.also { buzzed = t }
            is Ask.Remind -> {
                val new = ask.id !in pending
                if (ask.at <= t || ask.at > t + YEAR || new && (pending.size >= PENDING || made.size >= DAILY)) return false
                Grant(grant.allowed, pending + (ask.id to Due(ask.at, ask.title, ask.text)), if (new) made + t else made)
            }
            is Ask.Cancel -> grant.copy(reminders = pending - ask.id)
            is Ask.Share -> {
                while (shared.firstOrNull()?.let { t - it >= MINUTE } == true) shared.removeFirst()
                if (sharing || shared.size >= SHARES) return false else grant
            }
        }
        if (!runCatching { phone(ask) }.getOrDefault(false)) return false
        if (ask is Ask.Share) { sharing = true; shared += t }
        if (next != grant) keep(next)
        return true
    }

    companion object {
        const val BUZZ = 500L
        const val GAP = 1_000L
        const val TITLE = 60
        const val TEXT = 200
        const val ID = 64
        const val PENDING = 20
        const val DAILY = 20
        const val DAY = 24L * 3600 * 1000
        const val MESSAGE = 2048
        const val WAITING = 20
        const val YEAR = 365L * 24 * 3600 * 1000
        const val SHARE = 1000
        const val SHARES = 3
        const val MINUTE = 60_000L

        /** What is set again after the phone restarts, which drops every alarm: the reminders still ahead, and only for an app that is allowed. */
        fun rearm(grant: Grant, now: Long) = grant.copy(reminders = if (grant.allowed == true) grant.reminders.filterValues { it.at > now } else emptyMap())

        /**
         * Whether a message may reach the bridge: from the app's own page, not from a frame inside it, at exactly the app's address [site].
         * The origin rule the bridge is offered under covers every app, so this is the wall between apps.
         */
        fun from(main: Boolean, scheme: String?, host: String?, port: Int, site: String) = main && atSite(scheme, host, port, site)

        /** The call in a message, as [read] gives it, only when it [from] the app's own page. The address is checked before the message is read. */
        fun heard(main: Boolean, scheme: String?, host: String?, port: Int, site: String, message: () -> String?) =
            if (from(main, scheme, host, port, site)) read(message()) else null

        /** The origin rule the bridge is offered under: the app's own address and nothing else. */
        fun origins(site: String) = setOf("https://$site")

        /**
         * After a restart: sets the reminders still ahead of every app again with [set], and keeps each [Grant] that changed with [keep].
         * A reminder that cannot be set is dropped, and the others, and the other apps, go on.
         */
        fun rearmAll(grants: Map<String, Grant>, now: Long, keep: (String, Grant) -> Unit, set: (String, String, Due) -> Unit) {
            for ((key, grant) in grants) {
                val ahead = rearm(grant, now)
                val next = ahead.copy(reminders = ahead.reminders.filter { (id, due) -> runCatching { set(key, id, due) }.isSuccess })
                if (next != grant) keep(key, next)
            }
        }

        /**
         * Reads one message from the page: the number its answer goes back under, and the call, null when it is not one of the four or breaks a limit.
         * Null for a message that has no such number or is longer than [MESSAGE] characters. The page is untrusted, so every part is checked for its type.
         */
        fun read(message: String?): Pair<String, Ask?>? {
            if (message == null || message.length > MESSAGE) return null
            val o = runCatching { ToliJson.parseToJsonElement(message) }.getOrNull() as? JsonObject ?: return null
            val n = (o["n"] as? JsonPrimitive)?.content?.takeIf { it.length <= 12 } ?: return null
            val args = o["args"] as? JsonArray ?: JsonArray(emptyList())
            fun text(i: Int) = (args.getOrNull(i) as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun number(i: Int) = (args.getOrNull(i) as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
            val id = text(0)?.takeIf { it.isNotEmpty() && it.length <= ID }
            return n to when ((o["op"] as? JsonPrimitive)?.contentOrNull) {
                "vibrate" -> number(0)?.takeIf { it >= 1 }?.let { Ask.Vibrate(minOf(it, BUZZ.toDouble()).toLong()) }
                "remind" -> number(1)?.let { at -> id?.let { Ask.Remind(it, at.toLong(), text(2).orEmpty().take(TITLE), text(3).orEmpty().take(TEXT)) } }
                "cancel" -> id?.let(Ask::Cancel)
                "share" -> text(0)?.let(::plainText)?.takeIf { it.isNotEmpty() }?.let(Ask::Share)
                else -> null
            }
        }
    }
}
