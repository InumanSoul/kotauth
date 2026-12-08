package com.kauth.domain.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WebhookAddressTest {
    @Test
    fun `the origin drops userinfo, path and query and keeps an explicit port`() {
        assertEquals("https://hooks.example.com", webhookOrigin("https://user:pw@hooks.example.com/x?token=t"))
        assertEquals("https://hooks.example.com:8443", webhookOrigin("https://hooks.example.com:8443/x#frag"))
        assertEquals("http://localhost:8080", webhookOrigin("http://localhost:8080/hook"))
    }

    @Test
    fun `a URL that does not parse or has no host has no origin`() {
        assertNull(webhookOrigin("https://hooks.example.com/<script>"))
        assertNull(webhookOrigin("not a url"))
        assertNull(webhookOrigin("mailto:someone@example.com"))
        assertNull(webhookOrigin("https://my_hooks.example.com/x"))
    }
}
