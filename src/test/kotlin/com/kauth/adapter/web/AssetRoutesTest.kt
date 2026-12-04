package com.kauth.adapter.web

import com.kauth.adapter.web.plugin.buildCspPolicy
import com.kauth.domain.model.Asset
import com.kauth.domain.model.AssetFormat
import com.kauth.domain.model.AssetSlot
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.fakes.FakeAssetStore
import com.kauth.fakes.FakeTenantRepository
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AssetRoutesTest {
    private val hash = "a".repeat(64)
    private val pixels = byteArrayOf(1, 2, 3, 4)
    private val tenants = FakeTenantRepository()
    private val assets = FakeAssetStore()

    private fun seed() {
        val acme = tenants.add(Tenant(id = TenantId(0), slug = "acme", displayName = "Acme", issuerUrl = null))
        tenants.add(Tenant(id = TenantId(0), slug = "other", displayName = "Other", issuerUrl = null))
        assets.replace(
            Asset(
                tenantId = acme.id,
                applicationId = null,
                slot = AssetSlot.LOGO,
                format = AssetFormat.PNG,
                sha256 = hash,
                bytes = pixels,
                width = 1,
                height = 1,
                createdAt = Instant.now(),
            ),
        )
    }

    private fun ApplicationTestBuilder.wire() {
        seed()
        application {
            // The same global headers the real application installs.
            install(DefaultHeaders) {
                header("X-Content-Type-Options", "nosniff")
                header("Content-Security-Policy", buildCspPolicy())
            }
            routing { assetRoutes(tenants, assets) }
        }
    }

    private fun HttpResponse.single(name: String): String {
        val values = headers.getAll(name).orEmpty()
        assertEquals(1, values.size, "expected exactly one $name header, got $values")
        return values.single()
    }

    @Test
    fun `serves the bytes with immutable caching and a locked-down policy`() =
        testApplication {
            wire()
            val response = client.get("/t/acme/assets/$hash.png")

            assertEquals(HttpStatusCode.OK, response.status)
            assertContentEquals(pixels, response.bodyAsBytes())
            assertEquals("image/png", response.single(HttpHeaders.ContentType))
            assertEquals("nosniff", response.single("X-Content-Type-Options"))
            assertEquals("public, max-age=31536000, immutable", response.single(HttpHeaders.CacheControl))
            assertEquals("default-src 'none'", response.single("Content-Security-Policy"))
            assertEquals("\"$hash\"", response.single(HttpHeaders.ETag))
        }

    @Test
    fun `a matching If-None-Match gets a 304 with the same validators`() =
        testApplication {
            wire()
            val response = client.get("/t/acme/assets/$hash.png") { header(HttpHeaders.IfNoneMatch, "\"$hash\"") }

            assertEquals(HttpStatusCode.NotModified, response.status)
            assertEquals("\"$hash\"", response.single(HttpHeaders.ETag))
            assertEquals("public, max-age=31536000, immutable", response.single(HttpHeaders.CacheControl))
            assertEquals("default-src 'none'", response.single("Content-Security-Policy"))
        }

    @Test
    fun `refuses what is not exactly this workspace's stored image`() =
        testApplication {
            wire()
            val paths =
                listOf(
                    "/t/other/assets/$hash.png",
                    "/t/acme/assets/$hash.jpg",
                    "/t/acme/assets/${"b".repeat(64)}.png",
                    "/t/acme/assets/abc.png",
                    "/t/acme/assets/${hash.uppercase()}.png",
                    "/t/nowhere/assets/$hash.png",
                )
            paths.forEach { path ->
                val response = client.get(path)
                assertEquals(HttpStatusCode.NotFound, response.status, path)
                assertTrue(response.bodyAsBytes().isEmpty(), path)
            }
        }

    @Test
    fun `a deleted workspace serves nothing`() =
        testApplication {
            wire()
            tenants.softDelete(tenants.findBySlug("acme")!!.id, Instant.now())

            assertEquals(HttpStatusCode.NotFound, client.get("/t/acme/assets/$hash.png").status)
        }

    @Test
    fun `serves an image of a workspace whose slug starts with a hyphen`() =
        testApplication {
            wire()
            val dashed = tenants.add(Tenant(id = TenantId(0), slug = "-dash", displayName = "Dash", issuerUrl = null))
            val dashedHash = "b".repeat(64)
            assets.replace(
                Asset(
                    tenantId = dashed.id,
                    applicationId = null,
                    slot = AssetSlot.LOGO,
                    format = AssetFormat.PNG,
                    sha256 = dashedHash,
                    bytes = pixels,
                    width = 1,
                    height = 1,
                    createdAt = Instant.now(),
                ),
            )

            val response = client.get("/t/-dash/assets/$dashedHash.png")

            assertEquals(HttpStatusCode.OK, response.status)
            assertContentEquals(pixels, response.bodyAsBytes())
        }
}
