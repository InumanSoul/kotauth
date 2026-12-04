package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AssetSlot
import com.kauth.domain.service.IMAGE_UNSUPPORTED_TYPE
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ApplicationIconRoutesTest {
    private val h = ImageUploadHarness()
    private val app = h.createApp(h.acme, "invoices")
    private val base = "/admin/workspaces/acme/applications/invoices"
    private val assetSrc = Regex("""src="(/t/acme/assets/[0-9a-f]{64}\.png)"""")

    private fun ApplicationTestBuilder.adminClient(): HttpClient {
        application { h.install(this) }
        return createClient {
            install(HttpCookies)
            followRedirects = false
        }
    }

    private fun iconUrl() = h.appRepo.findById(app.id)!!.iconUrl

    @Test
    fun `uploading an icon shows it on the edit page and serves it`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            val response = client.uploadImage("$base/icon", testImage("png"))

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("$base/edit", response.headers["Location"])
            val page = client.get("$base/edit").bodyAsText()
            val path = assertNotNull(assetSrc.find(page), "the edit page shows the icon").groupValues[1]
            assertEquals(path, iconUrl())
            assertEquals(HttpStatusCode.OK, client.get(path).status)
            assertContains(page, EnglishStrings.IMAGE_ICON_HINT)
        }

    @Test
    fun `remove clears the icon`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()
            client.uploadImage("$base/icon", testImage("png"))

            val response = client.post("$base/icon/remove")

            assertEquals(HttpStatusCode.Found, response.status)
            assertNull(iconUrl())
            assertNull(h.assetStore.findCurrent(h.acme.id, AssetSlot.APP_ICON, app.id))
        }

    @Test
    fun `a GIF re-renders the edit page with 422`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            val response = client.uploadImage("$base/icon", testImage("gif"), "icon.gif")

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val page = response.bodyAsText()
            assertContains(page, IMAGE_UNSUPPORTED_TYPE)
            assertContains(page, "edit-app-form")
        }

    @Test
    fun `a 6 MB icon gets 413 on the edit page`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            val response = client.uploadImage("$base/icon", ByteArray(6 * 1024 * 1024))

            assertEquals(HttpStatusCode.PayloadTooLarge, response.status)
            assertContains(response.bodyAsText(), "Images can be up to 5 MB")
        }

    @Test
    fun `an application from another workspace is not found`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()
            val foreign = h.createApp(h.other, "foreign")

            val upload = client.uploadImage("/admin/workspaces/acme/applications/foreign/icon", testImage("png"))
            val removal = client.post("/admin/workspaces/acme/applications/foreign/icon/remove")

            assertEquals(HttpStatusCode.NotFound, upload.status)
            assertEquals(HttpStatusCode.NotFound, removal.status)
            assertNull(h.appRepo.findById(foreign.id)!!.iconUrl)
            assertTrue(h.assetStore.listForTenant(h.other.id).isEmpty())
        }

    @Test
    fun `without an admin session the upload redirects to login`() =
        testApplication {
            val client = adminClient()

            val response = client.uploadImage("$base/icon", testImage("png"))

            assertEquals("/admin/login", response.headers["Location"])
            assertNull(iconUrl())
        }

    @Test
    fun `the edit page keeps the icon URL field behind Use URL instead`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            val page = client.get("$base/edit").bodyAsText()

            assertContains(page, """action="$base/icon"""")
            assertContains(page, EnglishStrings.IMAGE_USE_URL_INSTEAD)
            assertContains(page, """name="iconUrlRendered"""")
            assertContains(page, """data-unsaved="${EnglishStrings.IMAGE_UNSAVED_CHANGES}"""")
        }

    @Test
    fun `the edit page nests no form`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            val page = client.get("$base/edit").bodyAsText()

            val forms = Regex("""<form\b.*?</form>""", RegexOption.DOT_MATCHES_ALL).findAll(page).toList()
            assertTrue(forms.any { "$base/icon" in it.value }, "the icon upload form is on the page")
            forms.forEach { assertEquals(1, Regex("<form\\b").findAll(it.value).count(), "nested form") }
        }

    @Test
    fun `saving the edit form from a stale tab keeps a newer icon`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()
            client.uploadImage("$base/icon", testImage("png"))
            val uploaded = assertNotNull(iconUrl())

            val saved =
                client.submitForm(
                    "$base/edit",
                    Parameters.build {
                        append("name", "Invoices")
                        append("redirectUris", "https://app.example.com/callback")
                        append("grantTypes", "authorization_code")
                        append("iconUrl", "")
                        append("iconUrlRendered", "")
                    },
                )

            assertEquals(HttpStatusCode.Found, saved.status)
            assertEquals(uploaded, iconUrl())
        }
}
