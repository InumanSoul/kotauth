package com.kauth.domain.model

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AssetPathsTest {
    private val hash = "a".repeat(64)
    private val tenant = Tenant(id = TenantId(1), slug = "acme", displayName = "Acme", issuerUrl = null)

    @Test
    fun `assetPath builds the relative path from slug, hash and format`() {
        val png =
            Asset(null, TenantId(1), null, AssetSlot.LOGO, AssetFormat.PNG, hash, byteArrayOf(1), 1, 1, Instant.EPOCH)
        assertEquals("/t/acme/assets/$hash.png", assetPath("acme", png))
        assertEquals("/t/acme/assets/$hash.jpg", assetPath("acme", png.copy(format = AssetFormat.JPEG)))
    }

    @Test
    fun `isAssetPath accepts only the exact shape`() {
        assertTrue(isAssetPath("/t/acme/assets/$hash.png"))
        assertTrue(isAssetPath("/t/a-b1/assets/$hash.jpg"))
        // Workspace slugs may start with a hyphen, so asset paths must accept one.
        assertTrue(isAssetPath("/t/-acme/assets/$hash.png"))
        assertFalse(isAssetPath("/t//assets/$hash.png"))
        assertFalse(isAssetPath("/t/acme/assets/${"A".repeat(64)}.png"))
        assertFalse(isAssetPath("/t/acme/assets/${"a".repeat(63)}.png"))
        assertFalse(isAssetPath("/t/acme/assets/$hash.gif"))
        assertFalse(isAssetPath("//evil.com/t/acme/assets/$hash.png"))
        assertFalse(isAssetPath("/t/acme/assets/../x.png"))
        assertFalse(isAssetPath("/t/acme/assets/$hash.png?x=1"))
        assertFalse(isAssetPath("/t/acme/assets/$hash.png\n"))
    }

    @Test
    fun `absoluteAssetUrl prefixes an asset path with the instance base`() {
        assertEquals(
            "https://id.example.com/t/acme/assets/$hash.png",
            absoluteAssetUrl("/t/acme/assets/$hash.png", tenant, "https://id.example.com"),
        )
    }

    @Test
    fun `absoluteAssetUrl uses the workspace public origin when it has one`() {
        val own = tenant.copy(publicBaseUrl = "https://auth.acme.com")
        assertEquals(
            "https://auth.acme.com/t/acme/assets/$hash.png",
            absoluteAssetUrl("/t/acme/assets/$hash.png", own, "https://id.example.com"),
        )
    }

    @Test
    fun `absoluteAssetUrl leaves any other url unchanged and returns null without an origin`() {
        assertEquals("https://cdn.example/logo.png", absoluteAssetUrl("https://cdn.example/logo.png", tenant, ""))
        assertNull(absoluteAssetUrl("/t/acme/assets/$hash.png", tenant, ""))
    }
}
