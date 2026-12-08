package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.util.validateTenantTheme
import com.kauth.infrastructure.BundleTranslation
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.forms.submitForm
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.parameters
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AdminBrandingPreviewTest {
    private val h = ImageUploadHarness()
    private val preview = "/admin/workspaces/acme/settings/branding/preview"

    private fun ApplicationTestBuilder.adminClient(): HttpClient {
        application { h.install(this) }
        return createClient {
            install(HttpCookies)
            followRedirects = false
        }
    }

    private suspend fun HttpClient.preview(vararg fields: Pair<String, String>): HttpResponse =
        submitForm(preview, parameters { fields.forEach { (k, v) -> append(k, v) } })

    private fun addApp(
        tenant: com.kauth.domain.model.Tenant,
        clientId: String,
        name: String,
    ) = h.appRepo.add(h.createApp(tenant, "app-$clientId").copy(clientId = clientId, name = name))

    @Test
    fun `the preview renders the sign-in page with the draft accent`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            val response = client.preview("themeAccentColor" to "#ff0055")

            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals("text/html", response.contentType()?.withoutParameters()?.toString())
            val body = response.bodyAsText()
            assertTrue(body.startsWith("<!DOCTYPE html>"))
            assertContains(body, "--color-accent:       #ff0055")
            assertContains(body, EnglishStrings.LOGIN_WELCOME_BACK)
            assertContains(response.headers["Cache-Control"].orEmpty(), "no-store")
        }

    @Test
    fun `nothing is saved or audited by a preview`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            client.preview("themeAccentColor" to "#ff0055")

            assertEquals(
                TenantTheme.DEFAULT.accentColor,
                h.tenantRepo
                    .findBySlug("acme")!!
                    .theme.accentColor,
            )
            assertTrue(h.auditLogPort.events.isEmpty())
        }

    @Test
    fun `an invalid draft answers 422 with the validator message`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            val response = client.preview("themeAccentColor" to "#12")

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertEquals("text/plain", response.contentType()?.withoutParameters()?.toString())
            assertEquals(validateTenantTheme(TenantTheme.DEFAULT.copy(accentColor = "#12")), response.bodyAsText())
            assertEquals(
                TenantTheme.DEFAULT.accentColor,
                h.tenantRepo
                    .findBySlug("acme")!!
                    .theme.accentColor,
            )
        }

    @Test
    fun `an image URL Save refuses is refused by the preview too`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            val response = client.preview("themeLogoUrl" to "javascript:alert(1)")

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertEquals("logoUrl must be an http or https URL or an uploaded image", response.bodyAsText())
        }

    @Test
    fun `each page and state renders`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()
            val error = VISIBLE_ERROR
            val success = VISIBLE_SUCCESS
            val cases =
                listOf(
                    Case("signin", "default", listOf(EnglishStrings.LOGIN_WELCOME_BACK), listOf(error, success)),
                    Case(
                        "signin",
                        "error",
                        listOf(EnglishStrings.LOGIN_WELCOME_BACK, error, EnglishStrings.LOGIN_INVALID_CREDENTIALS),
                        listOf(success),
                    ),
                    Case(
                        "signin",
                        "success",
                        listOf(EnglishStrings.LOGIN_WELCOME_BACK, success),
                        listOf(error),
                    ),
                    Case("register", "default", listOf(EnglishStrings.REGISTER_TITLE), listOf(error, success)),
                    Case(
                        "register",
                        "error",
                        listOf(EnglishStrings.REGISTER_TITLE, error, "An account with that email already exists."),
                        listOf(success),
                    ),
                    Case(
                        "register",
                        "success",
                        listOf(EnglishStrings.CHECK_EMAIL_TITLE, EnglishStrings.BRANDING_PREVIEW_SAMPLE_EMAIL),
                        listOf(EnglishStrings.REGISTER_TITLE, error),
                    ),
                    Case(
                        "code",
                        "default",
                        listOf(EnglishStrings.EMAIL_OTP_VERIFY_TITLE, EnglishStrings.BRANDING_PREVIEW_SAMPLE_EMAIL),
                        listOf(error, success),
                    ),
                    Case(
                        "code",
                        "error",
                        listOf(
                            EnglishStrings.EMAIL_OTP_VERIFY_TITLE,
                            error,
                            "That code has expired. Request a new one.",
                        ),
                        listOf(success),
                    ),
                    Case("code", "success", listOf(EnglishStrings.EMAIL_OTP_VERIFY_TITLE, success), listOf(error)),
                )
            cases.forEach { case ->
                val response = client.preview("page" to case.page, "state" to case.state)
                val label = "${case.page}/${case.state}"
                assertEquals(HttpStatusCode.OK, response.status, label)
                val body = response.bodyAsText()
                case.present.forEach { assertContains(body, it, message = label) }
                case.absent.forEach { assertFalse(body.contains(it), "$label must not show $it") }
            }
        }

    @Test
    fun `the register and code errors follow a Spanish fallback language`() =
        testApplication {
            val spanish = ImageUploadHarness(translationPort = BundleTranslation(Path.of("docs/i18n")))
            application { spanish.install(this) }
            val client =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            client.loginAsAdmin()
            val cases =
                listOf(
                    Triple("register", "Ya existe una cuenta con ese correo electrónico.", "An account with that"),
                    Triple("code", "Ese código caducó. Solicita uno nuevo.", "That code has expired."),
                )

            cases.forEach { (page, spanishError, englishError) ->
                val body =
                    client
                        .preview("page" to page, "state" to "error", "themeDefaultLocale" to "es")
                        .bodyAsText()
                assertContains(body, spanishError, message = page)
                assertFalse(body.contains(englishError), "$page must not show the English error")
            }
        }

    @Test
    fun `the preview carries no form token and no bot check`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            val body = client.preview("page" to "register").bodyAsText()

            assertFalse(Regex("""name="csrf" value="[^"]+"""").containsMatchIn(body))
            assertFalse(body.contains("data-sitekey"))
        }

    @Test
    fun `an unknown page or state falls back to sign-in default`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            val response = client.preview("page" to "nope", "state" to "<x>")

            assertEquals(HttpStatusCode.OK, response.status)
            val body = response.bodyAsText()
            assertContains(body, EnglishStrings.LOGIN_WELCOME_BACK)
            assertFalse(body.contains(VISIBLE_ERROR))
            assertFalse(body.contains(VISIBLE_SUCCESS))
        }

    @Test
    fun `the application is named only when the box is on`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()
            addApp(h.acme, "acme-dashboard", "Acme Dashboard")

            assertContains(client.preview("themeShowSignInApp" to "true").bodyAsText(), "Acme Dashboard")
            assertFalse(client.preview().bodyAsText().contains("Acme Dashboard"))
        }

    @Test
    fun `the first application by name is shown, never a built-in client`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()
            addApp(h.acme, "kotauth-admin", "Aardvark Console")
            addApp(h.acme, "zeta", "Zeta Billing")
            addApp(h.acme, "beta", "beta Reports")

            val body = client.preview("themeShowSignInApp" to "true").bodyAsText()

            assertContains(body, "beta Reports")
            assertFalse(body.contains("Aardvark Console"))
            assertFalse(body.contains("Zeta Billing"))
        }

    @Test
    fun `a disabled application is never the preview's application`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()
            h.appRepo.add(addApp(h.acme, "alpha", "Alpha Retired").copy(enabled = false))
            addApp(h.acme, "omega", "Omega Live")

            val body = client.preview("themeShowSignInApp" to "true").bodyAsText()

            assertContains(body, "Omega Live")
            assertFalse(body.contains("Alpha Retired"))
        }

    @Test
    fun `a sample application stands in when the workspace has none`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            assertContains(
                client.preview("themeShowSignInApp" to "true").bodyAsText(),
                EnglishStrings.BRANDING_PREVIEW_SAMPLE_APP,
            )
            assertFalse(client.preview().bodyAsText().contains(EnglishStrings.BRANDING_PREVIEW_SAMPLE_APP))
        }

    @Test
    fun `another workspace's application is never shown`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()
            addApp(h.other, "other-app", "Other Secret App")

            val body = client.preview("themeShowSignInApp" to "true").bodyAsText()

            assertFalse(body.contains("Other Secret App"))
            assertFalse(body.contains("/t/other/"))
        }

    @Test
    fun `a tagline is escaped`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            val body =
                client
                    .preview("themeLoginTagline" to "<script>x</script>", "themeLoginLayout" to "split")
                    .bodyAsText()

            assertContains(body, "&lt;script&gt;")
            assertFalse(body.contains("<script>x"))
        }

    @Test
    fun `every link in the preview opens a new window, which the empty sandbox blocks`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            for (page in listOf("signin", "register", "code")) {
                val body = client.preview("page" to page).bodyAsText()
                assertContains(body, "<head><base target=\"_blank\">")
            }
        }

    @Test
    fun `an unauthenticated preview is refused`() =
        testApplication {
            val client = adminClient()

            val response = client.preview("themeAccentColor" to "#ff0055")

            assertEquals(HttpStatusCode.Found, response.status)
            assertTrue(response.headers["Location"].orEmpty().contains("/admin/login"))
        }

    @Test
    fun `page and state parse their names and fall back`() {
        assertEquals(PreviewPage.REGISTER, PreviewPage.parse("register"))
        assertEquals(PreviewPage.CODE, PreviewPage.parse("CODE"))
        assertEquals(PreviewPage.SIGNIN, PreviewPage.parse(null))
        assertEquals(PreviewPage.SIGNIN, PreviewPage.parse("admin"))
        assertEquals(PreviewState.ERROR, PreviewState.parse("error"))
        assertEquals(PreviewState.DEFAULT, PreviewState.parse(""))
    }

    private companion object {
        // The sign-in page also carries a hidden, empty passkey alert; only a shown message closes the tag here.
        const val VISIBLE_ERROR = "class=\"alert alert-error\">"
        const val VISIBLE_SUCCESS = "class=\"alert alert-success\">"
    }

    private data class Case(
        val page: String,
        val state: String,
        val present: List<String>,
        val absent: List<String>,
    )
}
