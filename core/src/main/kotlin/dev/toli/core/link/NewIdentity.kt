package dev.toli.core.link

import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

/**
 * Makes a P-256 key and a self-signed certificate. To store it, keep `key.encoded` (PKCS#8) and `cert.encoded` (DER)
 * and read them back with [loadIdentity]. [name] is not in the certificate, because a server shows its certificate to
 * anyone who connects.
 */
fun newIdentity(name: String): Identity {
    val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    val ecdsaSha256 = der(0x30, der(0x06, byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 4, 3, 2)))
    val commonName = der(0x30, der(0x06, byteArrayOf(0x55, 4, 3)), der(0x0C, "Toli".encodeToByteArray()))
    val subject = der(0x30, der(0x31, commonName))
    // Fixed dates: trust comes from the pinned hash, and a phone with a wrong clock must still be able to join.
    val validity = der(0x30, utc("200101000000Z"), utc("491231235959Z"))
    val serial = BigInteger(64, SecureRandom()).setBit(63)
    val body = der(
        0x30,
        der(0xA0, der(0x02, byteArrayOf(2))), // version 3
        der(0x02, serial.toByteArray()),
        ecdsaSha256, subject, validity, subject,
        pair.public.encoded,
    )
    val signature = Signature.getInstance("SHA256withECDSA").apply { initSign(pair.private); update(body) }.sign()
    return loadIdentity(name, pair.private.encoded, der(0x30, body, ecdsaSha256, der(0x03, byteArrayOf(0), signature)))
}

fun loadIdentity(name: String, pkcs8: ByteArray, certDer: ByteArray): Identity = Identity(
    name,
    KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8)),
    CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate,
)

/** A fresh [PairTicket.token]. */
fun newToken(): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(TOKEN_BYTES).also(SecureRandom()::nextBytes))

internal const val TOKEN_BYTES = 16

private fun utc(time: String) = der(0x17, time.encodeToByteArray())

/** One DER element: tag, shortest possible length, content. */
internal fun der(tag: Int, vararg parts: ByteArray): ByteArray {
    val size = parts.sumOf { it.size }
    val length = if (size < 0x80) byteArrayOf(size.toByte()) else {
        val digits = BigInteger.valueOf(size.toLong()).toByteArray().dropWhile { it == 0.toByte() }.toByteArray()
        byteArrayOf((0x80 or digits.size).toByte()) + digits
    }
    return parts.fold(byteArrayOf(tag.toByte()) + length) { all, part -> all + part }
}
