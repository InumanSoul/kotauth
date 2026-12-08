package com.kauth.domain.model

import java.net.URI

/**
 * `scheme://host[:port]` of a webhook URL, with no userinfo, path or query, so it can be shown, logged or
 * audited; null when the URL does not parse or has no host (java.net.URI gives none for a host with `_`).
 */
fun webhookOrigin(url: String): String? =
    runCatching { URI(url) }
        .getOrNull()
        ?.takeIf { it.scheme != null && it.host != null }
        ?.let { uri -> "${uri.scheme}://${uri.host}${if (uri.port == -1) "" else ":${uri.port}"}" }
