package dev.toli.core.github

/** What GitHub answers when a phone asks to sign in with a code. [interval] and [expiresIn] are in seconds. */
data class DeviceCode(val deviceCode: String, val userCode: String, val verificationUri: String, val interval: Int, val expiresIn: Int) {
    /** The device code can be traded for a token while it lasts, so it is not printed. */
    override fun toString() = "DeviceCode($userCode)"
}

/** One answer to "has the person approved yet?". */
sealed interface Poll {
    /** The token is secret: it is in no toString(). */
    data class Token(val token: String) : Poll { override fun toString() = "Token" }
    data object Pending : Poll
    data object SlowDown : Poll
    data object Expired : Poll
    data object Denied : Poll
}

/**
 * Asks [poll] every [DeviceCode.interval] seconds (+5 s for every SlowDown, as GitHub asks) until it answers Token, Expired or Denied,
 * and gives up with Expired when the next wait would end after [DeviceCode.expiresIn]. [delay] takes milliseconds.
 * ponytail: the time a call itself takes is not counted; GitHub says expired_token on its own a moment later.
 */
suspend fun awaitToken(code: DeviceCode, poll: suspend () -> Poll, delay: suspend (Long) -> Unit): Poll {
    var wait = if (code.interval > 0) code.interval.toLong() else 5L // 5 s is the default of RFC 8628
    var spent = 0L
    while (spent + wait <= code.expiresIn) {
        delay(wait * 1000)
        spent += wait
        when (val answer = poll()) {
            Poll.Pending -> {}
            Poll.SlowDown -> wait += 5
            else -> return answer
        }
    }
    return Poll.Expired
}
