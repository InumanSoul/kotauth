package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AssetSlot
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.service.IMAGE_UNREADABLE
import com.kauth.domain.service.IMAGE_UNSUPPORTED_TYPE
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.content.OutgoingContent
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BrandingImageRoutesTest {
    private val h = ImageUploadHarness()
    private val branding = "/admin/workspaces/acme/settings/branding"
    private val assetSrc = Regex("""src="(/t/acme/assets/[0-9a-f]{64}\.png)"""")

    private fun ApplicationTestBuilder.adminClient(): HttpClient {
        application { h.install(this) }
        return createClient {
            install(HttpCookies)
            followRedirects = false
        }
    }

    private fun logoUrl() =
        h.tenantRepo
            .findBySlug("acme")!!
            .theme.logoUrl

    @Test
    fun `uploading a PNG logo shows it on the branding page and serves it from the asset path`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            val response = client.uploadImage("$branding/image/logo", testImage("png"))

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("$branding?saved=true", response.headers["Location"])
            val page = client.get(branding).bodyAsText()
            val path = assertNotNull(assetSrc.find(page), "the page shows the uploaded logo").groupValues[1]
            assertEquals(path, logoUrl())
            val served = client.get(path)
            assertEquals(HttpStatusCode.OK, served.status)
            assertEquals("image/png", served.headers["Content-Type"])
            assertTrue(served.readRawBytes().isNotEmpty())
            listOf(AuditEventType.ADMIN_TENANT_UPDATED, AuditEventType.BRANDING_IMAGE_UPLOADED).forEach { type ->
                assertEquals(
                    "admin",
                    h.auditLogPort.events
                        .single { it.eventType == type }
                        .details["adminUsername"],
                )
            }
        }

    @Test
    fun `the favicon and background slots upload into their own fields`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            client.uploadImage("$branding/image/favicon", testImage("png"))
            client.uploadImage("$branding/image/background", testImage("jpg", width = 64, height = 64))

            val theme = h.tenantRepo.findBySlug("acme")!!.theme
            assertTrue(theme.faviconUrl!!.startsWith("/t/acme/assets/"))
            assertTrue(theme.loginBackgroundUrl!!.startsWith("/t/acme/assets/"))
            assertNull(theme.logoUrl)
        }

    @Test
    fun `an unknown slot is not found`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            assertEquals(HttpStatusCode.NotFound, client.uploadImage("$branding/image/icon", testImage("png")).status)
        }

    @Test
    fun `remove clears the slot and releases the stored image`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()
            client.uploadImage("$branding/image/logo", testImage("png"))

            val response = client.post("$branding/image/logo/remove")

            assertEquals(HttpStatusCode.Found, response.status)
            assertNull(logoUrl())
            assertNull(h.assetStore.findCurrent(h.acme.id, AssetSlot.LOGO, null))
            assertNull(assetSrc.find(client.get(branding).bodyAsText()))
        }

    @Test
    fun `a GIF re-renders the branding page with 422 and the unsupported-type message`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            val response = client.uploadImage("$branding/image/logo", testImage("gif"), "logo.gif")

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val page = response.bodyAsText()
            assertContains(page, IMAGE_UNSUPPORTED_TYPE)
            assertContains(page, "branding-form", message = "the branding page renders around the error")
            assertNull(logoUrl())
        }

    @Test
    fun `a corrupt JPEG gets 422 with the unreadable message, never a 500`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            val response = client.uploadImage("$branding/image/logo", CORRUPT_JPEG, "logo.jpg")

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertContains(response.bodyAsText(), IMAGE_UNREADABLE)
        }

    @Test
    fun `a 6 MB body gets 413 with the size message on the branding page`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            val response = client.uploadImage("$branding/image/logo", ByteArray(6 * 1024 * 1024))

            assertEquals(HttpStatusCode.PayloadTooLarge, response.status)
            val page = response.bodyAsText()
            assertContains(page, "Images can be up to 5 MB")
            assertContains(page, "branding-form")
        }

    // Checks the limit holds on the bytes actually sent: a chunked body declares no length, and
    // here the image itself is small, so only a limit on the whole body can refuse it.
    @Test
    fun `a body over the limit is refused even without a declared length and with a small image`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()
            val boundary = "kotauth-test-boundary"
            val imagePart =
                "--$boundary\r\nContent-Disposition: form-data; name=\"image\"; filename=\"logo.png\"\r\n" +
                    "Content-Type: image/png\r\n\r\n"
            val paddingPart = "\r\n--$boundary\r\nContent-Disposition: form-data; name=\"padding\"\r\n\r\n"
            val chunked =
                object : OutgoingContent.WriteChannelContent() {
                    override val contentType = ContentType.parse("multipart/form-data; boundary=$boundary")

                    override suspend fun writeTo(channel: ByteWriteChannel) {
                        channel.writeFully(imagePart.toByteArray())
                        channel.writeFully(testImage("png"))
                        channel.writeFully(paddingPart.toByteArray())
                        repeat(6 * 16) { channel.writeFully(ByteArray(64 * 1024) { 'a'.code.toByte() }) }
                        channel.writeFully("\r\n--$boundary--\r\n".toByteArray())
                    }
                }

            val outcome = runCatching { client.post("$branding/image/logo") { setBody(chunked) } }

            // Whether the client reads the 413 or sees the connection cut depends on timing.
            outcome.getOrNull()?.let { assertEquals(HttpStatusCode.PayloadTooLarge, it.status) }
            assertNull(logoUrl())
            assertTrue(h.assetStore.listForTenant(h.acme.id).isEmpty())
        }

    @Test
    fun `a 4 MB body is past the global 2 MB ceiling but within the upload's own`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            val response = client.uploadImage("$branding/image/logo", ByteArray(4 * 1024 * 1024))

            // Read and refused as an image, not cut off for size.
            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertContains(response.bodyAsText(), IMAGE_UNSUPPORTED_TYPE)
        }

    @Test
    fun `malformed part headers get 422, never a 500`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()
            val boundary = "kotauth-test-boundary"
            val body =
                "--$boundary\r\nthis is not a header line\r\n\r\nxyz\r\n--$boundary--\r\n".toByteArray()

            val response =
                client.post("$branding/image/logo") {
                    setBody(
                        ByteArrayContent(body, ContentType.parse("multipart/form-data; boundary=$boundary")),
                    )
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertContains(response.bodyAsText(), EnglishStrings.IMAGE_MISSING)
            assertNull(logoUrl())
            assertTrue(h.assetStore.listForTenant(h.acme.id).isEmpty())
        }

    @Test
    fun `a form without an image file gets 422`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            val response = client.submitForm("$branding/image/logo", Parameters.build { append("x", "1") })

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertContains(response.bodyAsText(), EnglishStrings.IMAGE_MISSING)
        }

    @Test
    fun `without an admin session the upload redirects to login`() =
        testApplication {
            val client = adminClient()

            val response = client.uploadImage("$branding/image/logo", testImage("png"))

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("/admin/login", response.headers["Location"])
            assertNull(logoUrl())
        }

    // The console's forms carry no token: the SameSite=Lax admin cookie is what stops a
    // cross-site POST, and a multipart body gets no exemption from it. This is the request a
    // browser sends when another site submits the upload form.
    @Test
    fun `a cross-site upload, which arrives without the admin cookie, is refused`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()
            val crossSite =
                createClient {
                    followRedirects = false
                }

            val response =
                crossSite.uploadImage("$branding/image/logo", testImage("png")).also {
                    assertEquals(HttpStatusCode.Found, it.status)
                }
            assertEquals("/admin/login", response.headers["Location"])
            val removal =
                crossSite.post("$branding/image/logo/remove") {
                    header("Origin", "https://attacker.example")
                    header("Sec-Fetch-Site", "cross-site")
                }
            assertEquals("/admin/login", removal.headers["Location"])
            assertNull(logoUrl())
            assertTrue(h.assetStore.listForTenant(h.acme.id).isEmpty())
        }

    @Test
    fun `uploads are rate limited per admin`() =
        testApplication {
            val limited = ImageUploadHarness(uploadsPerWindow = 1)
            application { limited.install(this) }
            val client =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            client.loginAsAdmin()

            assertEquals(HttpStatusCode.Found, client.uploadImage("$branding/image/logo", testImage("png")).status)
            // Big enough that leaving it unread would stall the client mid-upload.
            val second = client.uploadImage("$branding/image/logo", ByteArray(4 * 1024 * 1024))

            assertEquals(HttpStatusCode.TooManyRequests, second.status)
            assertContains(second.bodyAsText(), EnglishStrings.IMAGE_RATE_LIMITED)
        }

    @Test
    fun `the branding page offers an upload per slot and keeps the URL fields behind Use URL instead`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            val page = client.get(branding).bodyAsText()

            assertContains(page, """action="$branding/image/logo"""")
            assertContains(page, """action="$branding/image/favicon"""")
            assertContains(page, """action="$branding/image/background"""")
            assertContains(page, "multipart/form-data")
            assertContains(page, EnglishStrings.IMAGE_USE_URL_INSTEAD)
            val details = Regex("""<details[^>]*image-slot__url[^>]*>.*?</details>""", RegexOption.DOT_MATCHES_ALL)
            val logoDetails = details.findAll(page).map { it.value }.single { "themeLogoUrl" in it }
            assertContains(logoDetails, """name="themeLogoUrl"""")
            assertContains(logoDetails, """form="branding-form"""")
            assertContains(page, EnglishStrings.IMAGE_LOGO_HINT)
            assertContains(page, EnglishStrings.IMAGE_FORMATS_HINT)
            assertContains(page, """data-unsaved="${EnglishStrings.IMAGE_UNSAVED_CHANGES}"""")
        }

    @Test
    fun `the URL details is open for an external URL and closed for an uploaded image`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()
            h.workspaceSettingsService.setThemeImage("acme", AssetSlot.LOGO, "https://cdn.example.com/logo.png")

            val external = client.get(branding).bodyAsText()
            client.uploadImage("$branding/image/logo", testImage("png"))
            val uploaded = client.get(branding).bodyAsText()

            fun logoDetails(page: String) =
                Regex(
                    """<details class="image-slot__url"[^>]*>(?:(?!</details>).)*themeLogoUrl""",
                    RegexOption.DOT_MATCHES_ALL,
                ).find(page)!!
                    .value
                    .substringBefore(">")
            assertContains(logoDetails(external), "open")
            assertFalse("open" in logoDetails(uploaded))
        }

    @Test
    fun `no form is nested and every named field outside an upload form belongs to the branding form`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            val page = client.get(branding).bodyAsText()

            val forms = Regex("""<form\b.*?</form>""", RegexOption.DOT_MATCHES_ALL).findAll(page).toList()
            forms.forEach { assertEquals(1, Regex("<form\\b").findAll(it.value).count(), "nested form") }
            val outsideForms = forms.fold(page) { acc, f -> acc.replace(f.value, "") }
            val controls = Regex("""<(input|select|textarea)\b[^>]*\bname="[^"]+"[^>]*>""").findAll(outsideForms)
            controls.forEach { assertContains(it.value, """form="branding-form"""") }
        }

    @Test
    fun `saving the branding form from a stale tab keeps a newer upload`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()
            val old = "https://cdn.example.com/old-logo.png"
            h.workspaceSettingsService.setThemeImage("acme", AssetSlot.LOGO, old)
            client.uploadImage("$branding/image/logo", testImage("png"))
            val uploaded = assertNotNull(logoUrl())

            val saved =
                client.submitForm(
                    branding,
                    Parameters.build {
                        append("themeLogoUrl", old)
                        append("themeLogoUrlRendered", old)
                    },
                )

            assertEquals(HttpStatusCode.Found, saved.status)
            assertEquals(uploaded, logoUrl())
            assertNotNull(h.assetStore.findCurrent(h.acme.id, AssetSlot.LOGO, null))
        }

    @Test
    fun `an edited URL field still replaces the stored image`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()
            client.uploadImage("$branding/image/logo", testImage("png"))
            val uploaded = assertNotNull(logoUrl())

            client.submitForm(
                branding,
                Parameters.build {
                    append("themeLogoUrl", "https://cdn.example.com/new.png")
                    append("themeLogoUrlRendered", uploaded)
                },
            )

            assertEquals("https://cdn.example.com/new.png", logoUrl())
        }

    @Test
    fun `clearing an untouched-looking field is still a change`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()
            client.uploadImage("$branding/image/logo", testImage("png"))
            val uploaded = assertNotNull(logoUrl())

            client.submitForm(
                branding,
                Parameters.build {
                    append("themeLogoUrl", "")
                    append("themeLogoUrlRendered", uploaded)
                },
            )

            assertNull(logoUrl())
        }
}
