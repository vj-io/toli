package dev.toli.core.job

/** What another app hands to Toli with Share. It is the user's own choice, but its content is untrusted: it only ever fills the request field to be read. */
object ShareIn {
    enum class Branch { TEXT, IMAGE, NONE }

    /** The longest shared text taken at all. Longer is refused with a line, never cut: a half message may mean something else. */
    const val MAX_TEXT = 20_000
    /** The largest shared image copied. A phone camera photo is 2 to 10 MB. */
    const val MAX_IMAGE_BYTES = 25L * 1024 * 1024

    /** Which way a share goes. Only one plain-text or one image SEND counts; a type that says text or image but has no payload is nothing. */
    fun branch(action: String?, type: String?, hasText: Boolean, hasStream: Boolean): Branch {
        if (action != "android.intent.action.SEND") return Branch.NONE
        val t = type?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        return when {
            t == "text/plain" && hasText -> Branch.TEXT
            t.startsWith("image/") && hasStream -> Branch.IMAGE
            else -> Branch.NONE
        }
    }

    fun tooLong(raw: CharSequence) = raw.length > MAX_TEXT
    fun imageTooBig(bytes: Long) = bytes > MAX_IMAGE_BYTES

    /** Control characters (new lines and tabs too) and text-direction overrides become spaces or go; null when nothing is left or the text is over the cap. */
    fun clean(raw: CharSequence): String? {
        if (tooLong(raw)) return null
        val sb = StringBuilder(raw.length)
        for (c in raw) when {
            c in '‪'..'‮' || c in '⁦'..'⁩' || c == '‎' || c == '‏' -> {}
            c == '\n' || c == '\r' || c == '\t' -> sb.append(' ')
            Character.isISOControl(c) -> {}
            else -> sb.append(c)
        }
        return sb.toString().replace(Regex(" {2,}"), " ").trim().ifEmpty { null }
    }

    /** The field with [shared] after it, cut to the field's [limit] as typing and speaking are. */
    fun append(draft: String, shared: String, limit: Int): String = "$draft $shared".trim().take(limit)
}
