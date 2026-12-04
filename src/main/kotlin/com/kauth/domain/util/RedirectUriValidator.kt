package com.kauth.domain.util

import com.kauth.domain.model.OidcUrlPolicy
import java.net.URI

const val REDIRECT_URI_SCHEME_RULE = "Start with https:// (http:// is accepted for localhost only)."
const val REDIRECT_URI_PRIVATE_SCHEME_RULE =
    "An app's own scheme must be a reverse domain name, such as com.example.app:/callback."
const val REDIRECT_URI_NO_USERINFO = "A redirect URI can't contain a user name or password."
const val REDIRECT_URI_NO_FRAGMENT = "A redirect URI can't contain a fragment (#)."
const val REDIRECT_URI_NO_WILDCARD = "A redirect URI can't contain a wildcard (*). Register each URI in full."

/**
 * Why [uri] can't be registered as a redirect URI, or null when it can: https, http for a
 * loopback host only (the same rule as [OidcUrlPolicy]), or a private-use reverse-domain scheme
 * (RFC 8252 §7.1). No userinfo, fragment or wildcard.
 */
fun redirectUriProblem(uri: String): String? {
    val parsed = runCatching { URI(uri) }.getOrNull()
    val scheme = parsed?.scheme?.lowercase()
    val problem =
        when {
            '*' in uri -> REDIRECT_URI_NO_WILDCARD
            parsed == null || scheme == null -> REDIRECT_URI_SCHEME_RULE
            parsed.rawUserInfo != null -> REDIRECT_URI_NO_USERINFO
            parsed.rawFragment != null -> REDIRECT_URI_NO_FRAGMENT
            scheme == "http" || scheme == "https" -> REDIRECT_URI_SCHEME_RULE.takeUnless { OidcUrlPolicy.isSecure(uri) }
            '.' !in scheme -> REDIRECT_URI_PRIVATE_SCHEME_RULE
            else -> null
        }
    return problem?.let { "$uri: $it" }
}
