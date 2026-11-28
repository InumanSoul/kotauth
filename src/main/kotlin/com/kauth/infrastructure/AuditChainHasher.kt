package com.kauth.infrastructure

import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.OffsetDateTime
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** HMAC-SHA256 audit chain — key derived from KAUTH_SECRET_KEY with domain separation. */
class AuditChainHasher(
    rawSecretKey: String,
) {
    private val auditMacKey: ByteArray = sha256("$rawSecretKey|kauth/audit-log/v1".toByteArray(StandardCharsets.UTF_8))
    val chainKeyId: String = sha256(auditMacKey).toHex().take(8)

    fun canonicalize(
        id: Int,
        tenantId: Int?,
        userId: Int?,
        clientId: Int?,
        eventType: String,
        ipAddress: String?,
        userAgent: String?,
        createdAt: OffsetDateTime,
        detailsJson: String?,
        prevHash: ByteArray?,
    ): ByteArray =
        template(id, tenantId, userId, clientId, eventType, ipAddress, userAgent, detailsJson, prevHash)
            .at(createdAt)

    /** A row's canonical bytes with the timestamp left open, for checking many candidate values. */
    class Template internal constructor(
        private val head: String,
        private val tail: String,
    ) {
        fun at(createdAt: OffsetDateTime): ByteArray =
            (head + enc(createdAt.toString()) + tail).toByteArray(StandardCharsets.UTF_8)
    }

    fun template(
        id: Int,
        tenantId: Int?,
        userId: Int?,
        clientId: Int?,
        eventType: String,
        ipAddress: String?,
        userAgent: String?,
        detailsJson: String?,
        prevHash: ByteArray?,
    ): Template {
        val head =
            listOf(
                "v1",
                enc(id.toString()),
                tenantId?.let { enc(it.toString()) } ?: "-",
                userId?.let { enc(it.toString()) } ?: "-",
                clientId?.let { enc(it.toString()) } ?: "-",
                enc(eventType),
                ipAddress?.let { enc(it) } ?: "-",
                userAgent?.let { enc(it) } ?: "-",
            ).joinToString("|", postfix = "|")
        val tail = listOf(detailsJson?.let { enc(it) } ?: "-", prevHash?.toHex() ?: "-").joinToString("|", prefix = "|")
        return Template(head, tail)
    }

    fun hmac(canonical: ByteArray): ByteArray = newMac().doFinal(canonical)

    /** A keyed MAC to reuse across many rows: `doFinal` resets it. Not thread-safe. */
    fun newMac(): Mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(auditMacKey, "HmacSHA256")) }

    private companion object {
        fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)
    }
}

internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

// RFC 3986 percent-encoding (spaces → %20, not application/x-www-form +) so external
// verifiers built against the spec produce identical canonical bytes.
private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8").replace("+", "%20")
