package com.kauth.domain.util

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RedirectUriValidatorTest {
    @Test
    fun `https, loopback http and an app's own scheme are accepted`() {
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
        assertNotNull(redirectUriProblem("http://localhost.attacker.example/cb"))
    }

    @Test
    fun `relative, script and fragment URIs are refused`() {
        listOf("/callback", "app.example.com/cb", "javascript:alert(1)", "data:text/html,x", "https:///cb", "a b")
            .forEach { assertNotNull(redirectUriProblem(it), it) }
        assertTrue(redirectUriProblem("https://app.example.com/cb#x")!!.contains("fragment"))
    }
}
