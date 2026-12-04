package com.kauth.domain.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RedirectUriValidatorTest {
    private fun reason(uri: String) = redirectUriProblem(uri)?.removePrefix("$uri: ")

    @Test
    fun `https, loopback http and a reverse-domain scheme are accepted`() {
        listOf(
            "https://app.example.com/callback",
            "http://localhost:3000/callback",
            "http://127.0.0.1/cb",
            "http://[::1]:8080/cb",
            "com.example.app:/oauth2redirect",
            "com.acme.mobile://callback",
        ).forEach { assertNull(redirectUriProblem(it), it) }
    }

    @Test
    fun `plain http to any other host is refused`() {
        assertEquals(
            "http://app.example.com/cb: $REDIRECT_URI_SCHEME_RULE",
            redirectUriProblem("http://app.example.com/cb"),
        )
        assertEquals(REDIRECT_URI_SCHEME_RULE, reason("http://localhost.attacker.example/cb"))
        assertEquals(REDIRECT_URI_SCHEME_RULE, reason("https:///cb"))
    }

    @Test
    fun `relative and unparseable URIs are refused`() {
        listOf("/callback", "app.example.com/cb", "a b").forEach {
            assertEquals(REDIRECT_URI_SCHEME_RULE, reason(it), it)
        }
    }

    @Test
    fun `a scheme that is not a reverse domain name is refused`() {
        listOf(
            "javascript:alert(1)",
            "data:text/html,x",
            "blob:https://a.example/x",
            "about:blank",
            "ws://a.example/x",
            "ftp://a.example/x",
            "mailto:a@example.com",
            "myapp://callback",
        ).forEach { assertEquals(REDIRECT_URI_PRIVATE_SCHEME_RULE, reason(it), it) }
    }

    @Test
    fun `userinfo is refused`() {
        assertEquals(REDIRECT_URI_NO_USERINFO, reason("https://evil@app.example.com/cb"))
        assertEquals(REDIRECT_URI_NO_USERINFO, reason("http://user:pw@127.0.0.1/cb"))
    }

    @Test
    fun `a fragment is refused`() {
        assertEquals(REDIRECT_URI_NO_FRAGMENT, reason("https://app.example.com/cb#x"))
    }

    @Test
    fun `a wildcard is refused`() {
        assertEquals(REDIRECT_URI_NO_WILDCARD, reason("https://*.example.com/cb"))
        assertEquals(REDIRECT_URI_NO_WILDCARD, reason("https://app.example.com/*"))
    }
}
