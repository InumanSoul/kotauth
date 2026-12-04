package com.kauth.domain.util

import java.net.URI

const val REDIRECT_URI_SCHEME_RULE = "Start with https:// (http:// is accepted for localhost only)."

private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "[::1]")

// Schemes a browser would run or read locally instead of navigating to an application.
private val REFUSED_SCHEMES = setOf("javascript", "data", "vbscript", "file")

/**
 * Why [uri] can't be registered as a redirect URI, or null when it can. An app's own scheme
 * (`com.example.app:/callback`, RFC 8252 §7.1) passes; plain http only for a loopback host.
 */
fun redirectUriProblem(uri: String): String? {
    val parsed = runCatching { URI(uri) }.getOrNull()
    val scheme = parsed?.scheme?.lowercase()
    val problem =
        when {
            parsed == null || scheme == null || scheme in REFUSED_SCHEMES -> REDIRECT_URI_SCHEME_RULE
            parsed.rawFragment != null -> "A redirect URI can't contain a fragment (#)."
            scheme == "https" && parsed.host.isNullOrBlank() -> REDIRECT_URI_SCHEME_RULE
            scheme == "http" && parsed.host?.lowercase() !in LOOPBACK_HOSTS -> REDIRECT_URI_SCHEME_RULE
            else -> null
        }
    return problem?.let { "$uri: $it" }
}
