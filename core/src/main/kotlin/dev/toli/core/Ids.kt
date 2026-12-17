package dev.toli.core

import kotlinx.serialization.json.Json
import java.security.MessageDigest

/** First 16 hex characters of the SHA-256 of a phone's TLS certificate. Stable per install. */
typealias NodeId = String

/** Lower-case hex SHA-256. */
typealias Hash = String

/** The one JSON configuration for the wire, the job log and hashing. Field order is declaration order, so hashes are stable. */
val ToliJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    classDiscriminator = "t"
}

fun sha256(bytes: ByteArray): Hash =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

fun sha256(text: String): Hash = sha256(text.encodeToByteArray())
