package dev.toli.core.agent

/** A photo of a paper register or a hand-drawn screen, read by the phone's own model, becomes a request that the person reads and edits. */
object PhotoRequest {
    /** The longest request a photo fills in. The example requests are about 200 characters. */
    const val MAX_CHARS = 500
    /** Enough answer for [MAX_CHARS] of Hindi, which takes more tokens than English. */
    const val MAX_TOKENS = 320

    // A neutral example, so that a model copying it is easy to see: it matches no photo.
    private const val EXAMPLE_EN = "A watering log for my balcony plants. I add each plant and tick it when I water it. Show which plants were not watered for three days. Keep everything saved."
    private const val EXAMPLE_HI = "मेरी बालकनी के पौधों में पानी देने का हिसाब। मैं हर पौधा जोड़ूँ और पानी देने पर निशान लगाऊँ। दिखाओ कि किन पौधों को तीन दिन से पानी नहीं मिला। सब कुछ सेव रहे।"

    fun prompt(hindi: Boolean): String = """
        |This photo shows a page someone keeps on paper, such as a shop's credit book, a fee register, an attendance sheet or a stock list, or an app screen drawn by hand.
        |Work out what it keeps track of: the columns or fields, what is added up, and what the person wants to see at a glance.
        |Then write the request this person would give to get a small phone app that does the same job, in the style of this example:
        |${if (hindi) EXAMPLE_HI else EXAMPLE_EN}
        |Write 2 to 4 short sentences ${if (hindi) "in Hindi, in Devanagari script" else "in English"}. Name the columns or fields you can read. Never copy people's names, phone numbers or amounts from the photo.
        |Reply with the request only. If the photo shows no register, list or drawn screen, reply with the one word NONE.
    """.trimMargin()

    /**
     * The backend for the vision part of the model, by name as the model file lists them ("CPU", "GPU", "NPU"), or null when it names
     * only backends this release does not use for vision. Always the CPU: the GPU self-test compares text and never runs the vision
     * encoder, so GPU vision waits for a measured test of its own.
     */
    fun visionBackend(named: List<String>?): String? = if (named.isNullOrEmpty() || "CPU" in named) "CPU" else null

    private val LABEL = Regex("^(request|माँग|अनुरोध)\\s*:\\s*", RegexOption.IGNORE_CASE)
    private val NONE = Regex("^NONE\\b", RegexOption.IGNORE_CASE)
    /** Ten digits or more in a row: a phone number copied from the page. Small numbers such as "10 students" stay. */
    private val PHONE = Regex("\\+?[0-9०-९]{10,}")

    /** The request in the model's [answer], or null when it saw no register or sketch. */
    fun clean(answer: String): String? {
        val text = answer.replace("```", "\n").lines().map { it.trim().removePrefix("- ").removePrefix("* ") }.filter { it.isNotEmpty() }.joinToString(" ")
            .replace(LABEL, "").replace(PHONE, "").replace(Regex(" {2,}"), " ").replace(Regex(" ([,.।])"), "$1").trim('"', '\'', '“', '”', '*', ' ')
        if (text.isEmpty() || NONE.containsMatchIn(text)) return null
        if (text.length <= MAX_CHARS) return text
        val head = text.take(MAX_CHARS)
        val end = head.lastIndexOfAny(charArrayOf('.', '।', '!', '?'))
        return if (end >= MAX_CHARS / 2) head.take(end + 1) else head.take(MAX_CHARS - 1).substringBeforeLast(' ').trimEnd(',', ';', ':') + "…"
    }
}
