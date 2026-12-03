package com.kauth.adapter.web.plugin

/**
 * @param formActionOrigins origins a form may post (or be redirected) to besides this one.
 * @param challengeOrigins  origins of a bot-check widget the page embeds: they may serve
 *                          scripts and frames. Empty everywhere but a register page with the check on.
 */
fun buildCspPolicy(
    formActionOrigins: Set<String> = emptySet(),
    challengeOrigins: Set<String> = emptySet(),
): String {
    val challenge = challengeOrigins.joinToString("") { " $it" }
    val formAction = "'self'" + formActionOrigins.joinToString("") { " $it" }
    return buildList {
        add("default-src 'self'")
        add("script-src 'self'$challenge")
        add("style-src 'self' 'unsafe-inline' https://fonts.googleapis.com")
        add("font-src 'self' https://fonts.gstatic.com")
        add("img-src 'self' data: https:")
        if (challengeOrigins.isNotEmpty()) add("frame-src 'self'$challenge")
        add("form-action $formAction")
    }.joinToString("; ")
}
