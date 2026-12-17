package dev.toli.core.link

import dev.toli.core.Hash
import java.nio.ByteBuffer
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Shows that the joiner read the QR code. Bound to both certificates, so it is useless to anyone else. */
internal fun pairProof(token: String, host: Hash, joiner: Hash): ByteArray = hmac(token, "toli-join$host$joiner")

/** The four digits both screens show. */
internal fun pairDigits(token: String, host: Hash, joiner: Hash): String {
    val number = ByteBuffer.wrap(hmac(token, "toli-code$host$joiner")).getInt() and Int.MAX_VALUE
    return (number % 10_000).toString().padStart(4, '0')
}

private fun hmac(token: String, text: String): ByteArray {
    val key = Base64.getUrlDecoder().decode(token)
    require(key.size == TOKEN_BYTES) { "A pairing token has $TOKEN_BYTES bytes" }
    return Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(text.encodeToByteArray())
}
