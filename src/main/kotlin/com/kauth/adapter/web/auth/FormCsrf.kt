package com.kauth.adapter.web.auth

import com.kauth.domain.util.SecureTokens
import com.kauth.infrastructure.EncryptionService
import io.ktor.http.Cookie
import io.ktor.server.application.ApplicationCall
import java.security.MessageDigest

private const val FORM_CSRF_TTL_SECONDS = 3600

/**
 * A per-browser token for a form whose POST signs the browser in. The page sets a signed,
 * `SameSite=Strict` cookie under [cookieName] and returns the nonce to put in the form.
 * Without it, a page on another site could submit the form and sign the visitor in to an
 * account the attacker controls (login CSRF). See ADR-27.
 */
internal fun ApplicationCall.issueFormCsrf(
    cookieName: String,
    slug: String,
    encryptionService: EncryptionService,
    secure: Boolean,
): String {
    val nonce = SecureTokens.randomBase64Url()
    response.cookies.append(
        Cookie(
            name = cookieName,
            value = encryptionService.signCookie(nonce),
            maxAge = FORM_CSRF_TTL_SECONDS,
            path = "/t/$slug",
            httpOnly = true,
            secure = secure,
            extensions = mapOf("SameSite" to "Strict"),
        ),
    )
    return nonce
}

/** True when [submitted] matches the nonce [issueFormCsrf] gave this browser under [cookieName]. */
internal fun ApplicationCall.hasFormCsrf(
    cookieName: String,
    submitted: String,
    encryptionService: EncryptionService,
): Boolean {
    val expected = request.cookies[cookieName]?.let(encryptionService::verifyCookie) ?: return false
    return submitted.isNotEmpty() &&
        MessageDigest.isEqual(expected.toByteArray(), submitted.toByteArray())
}
