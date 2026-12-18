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
}

/** What the bridge keeps of one app: the owner's answer, null until there is one, and when each pending reminder is due. */
@Serializable
internal data class Grant(val allowed: Boolean? = null, val reminders: Map<String, Long> = emptyMap())

/**
 * The one door from a built app to the phone: vibrate, set a reminder, cancel one. Nothing else passes, and nothing before the owner allows it.
 * Every limit is kept here, on Toli's side; the page's script only carries the calls. No Android in this file, so the limits are tested on a computer.
 *
 * [load] and [keep] hold the app's [Grant]. [question] asks the owner and hears yes, no, or null for no answer (closed, or another question was open);
 * only a yes or a no is kept. [phone] does what was allowed: on a test phone it only writes it down.
 */
internal class Bridge(
    private val load: () -> Grant,
    private val keep: (Grant) -> Unit,
    private val question: (answer: (Boolean?) -> Unit) -> Unit,
    private val phone: (Ask) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private var buzzed: Long? = null
    private var waiting: MutableList<Pair<Ask, (Boolean) -> Unit>>? = null

    /** [reply] hears whether [ask] was done. Calls that come while the owner is being asked wait for the same answer, up to [WAITING] of them. */
    fun call(ask: Ask?, reply: (Boolean) -> Unit) {
        if (ask == null) return reply(false)
        when (load().allowed) {
            true -> reply(use(ask))
            false -> reply(false)
            null -> waiting?.let { if (it.size < WAITING) it += ask to reply else reply(false) } ?: run {
                waiting = mutableListOf(ask to reply)
                question { yes ->
                    val all = waiting.orEmpty().also { waiting = null }
                    if (yes != null) keep(load().copy(allowed = yes))
                    for ((a, r) in all) r(yes == true && use(a))
                }
            }
        }
    }

    private fun use(ask: Ask): Boolean {
        val t = now()
        val grant = load()
        val pending = grant.reminders.filterValues { it > t } // a reminder that is due no longer counts
        val next = when (ask) {
            is Ask.Vibrate -> if (buzzed.let { it != null && t - it < GAP }) return false else pending.also { buzzed = t }
            is Ask.Remind -> if (ask.at <= t || ask.at > t + YEAR || ask.id !in pending && pending.size >= PENDING) return false else pending + (ask.id to ask.at)
            is Ask.Cancel -> pending - ask.id
        }
        if (runCatching { phone(ask) }.isFailure) return false
        if (next != grant.reminders) keep(grant.copy(reminders = next))
        return true
    }

    companion object {
        const val BUZZ = 500L
        const val GAP = 1_000L
        const val TITLE = 60
        const val TEXT = 200
        const val ID = 64
        const val PENDING = 20
        const val WAITING = 20
        const val YEAR = 365L * 24 * 3600 * 1000

        /**
         * Reads one message from the page: the number its answer goes back under, and the call, null when it is not one of the three or breaks a limit.
         * Null for a message that has no such number. The page is untrusted, so every part is checked for its type.
         */
        fun read(message: String?): Pair<String, Ask?>? {
            val o = runCatching { ToliJson.parseToJsonElement(message.orEmpty()) }.getOrNull() as? JsonObject ?: return null
            val n = (o["n"] as? JsonPrimitive)?.content?.takeIf { it.length <= 12 } ?: return null
            val args = o["args"] as? JsonArray ?: JsonArray(emptyList())
            fun text(i: Int) = (args.getOrNull(i) as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun number(i: Int) = (args.getOrNull(i) as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
            val id = text(0)?.takeIf { it.isNotEmpty() && it.length <= ID }
            return n to when ((o["op"] as? JsonPrimitive)?.contentOrNull) {
                "vibrate" -> number(0)?.takeIf { it >= 1 }?.let { Ask.Vibrate(minOf(it, BUZZ.toDouble()).toLong()) }
                "remind" -> number(1)?.let { at -> id?.let { Ask.Remind(it, at.toLong(), text(2).orEmpty().take(TITLE), text(3).orEmpty().take(TEXT)) } }
                "cancel" -> id?.let(Ask::Cancel)
                else -> null
            }
        }
    }
}
