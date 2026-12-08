package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.LoginLayout
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.parameters
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.html.html
import kotlinx.html.stream.createHTML
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AdminBrandingPageTest {
    private val h = ImageUploadHarness()
    private val branding = "/admin/workspaces/acme/settings/branding"

    private fun ApplicationTestBuilder.adminClient(): HttpClient {
        application { h.install(this) }
        return createClient {
            install(HttpCookies)
            followRedirects = false
        }
    }

    private suspend fun ApplicationTestBuilder.page(): String {
        val client = adminClient()
        client.loginAsAdmin()
        val response = client.get(branding)
        assertEquals(HttpStatusCode.OK, response.status)
        return response.bodyAsText()
    }

    private fun tag(
        html: String,
        marker: String,
    ): String = assertNotNull(Regex("""<[a-z]+[^>]*$marker[^>]*>""").find(html), "no tag with $marker").value

    @Test
    fun `the page has the three tabs with Theme selected`() =
        testApplication {
            val html = page()

            assertContains(html, """role="tablist"""")
            val tabs = listOf("theme", "brand", "layout")
            tabs.forEach { id ->
                val tab = tag(html, """data-branding-tab="$id"""")
                assertContains(tab, """role="tab"""")
                assertContains(tab, """aria-selected="${id == "theme"}"""")
                val panel = tag(html, """data-branding-panel="$id"""")
                assertContains(panel, """role="tabpanel"""")
                assertEquals(id != "theme", panel.contains("hidden"), "panel $id")
            }
            assertContains(html, ">${EnglishStrings.BRANDING_TAB_THEME}<")
            assertContains(html, ">${EnglishStrings.BRANDING_TAB_BRAND}<")
            assertContains(html, ">${EnglishStrings.BRANDING_TAB_LAYOUT}<")
        }

    @Test
    fun `the preview frame is sandboxed with no permissions and carries the real sign-in page`() =
        testApplication {
            val html = page()

            val frame = tag(html, """id="preview-frame"""")
            assertTrue(frame.startsWith("<iframe"))
            assertContains(frame, """sandbox=""""")
            assertContains(frame, """data-preview-url="$branding/preview"""")
            assertContains(frame, "srcdoc=\"&lt;!DOCTYPE html&gt;")
            assertContains(frame, "--color-accent:       ${TenantTheme.DEFAULT.accentColor}")
            assertContains(frame, EnglishStrings.LOGIN_WELCOME_BACK)
            assertContains(html, EnglishStrings.BRANDING_PREVIEW_CAPTION)
            assertContains(tag(html, """id="preview-error""""), """role="status"""")
        }

    @Test
    fun `the preview controls start on sign in, default and desktop`() =
        testApplication {
            val html = page()

            mapOf(
                "data-preview-page" to listOf("signin", "register", "code"),
                "data-preview-state" to listOf("default", "error", "success"),
                "data-preview-device" to listOf("desktop", "phone"),
            ).forEach { (attr, values) ->
                values.forEachIndexed { i, value ->
                    assertContains(tag(html, """$attr="$value""""), """aria-pressed="${i == 0}"""")
                }
            }
            assertContains(html, """id="preview-tab-title"""")
            assertContains(html, """id="preview-favicon"""")
        }

    @Test
    fun `the readability panel shows the saved theme's verdicts`() =
        testApplication {
            val html = page()

            assertContains(html, """id="readability"""")
            listOf("button", "body", "muted", "error", "link").forEach {
                assertContains(html, """data-contrast="$it"""")
            }
            val button =
                assertNotNull(Regex("""data-contrast="button"[\s\S]*?data-contrast-verdict[^>]*>([^<]*)<""").find(html))
            assertContains(html, EnglishStrings.BRANDING_CHECK_BUTTON)
            assertTrue(Regex("""\d+\.\d : 1 passes""").matches(button.groupValues[1]), button.groupValues[1])
        }

    @Test
    fun `contrastVerdict matches WCAG`() {
        val (black, blackPasses) = contrastVerdict("#000000", "#ffffff")
        assertEquals(21.0, black, 0.001)
        assertTrue(blackPasses)

        val (grey, greyPasses) = contrastVerdict("#777777", "#ffffff")
        assertTrue(grey in 4.47..4.49, "unrounded ratio was $grey")
        assertFalse(greyPasses)
        assertEquals("4.5 : 1 too low", contrastText(grey, greyPasses))
    }

    @Test
    fun `every field keeps its form name`() =
        testApplication {
            val html = page()

            listOf(
                "themeAccentColor",
                "themeAccentHover",
                "themeAccentForeground",
                "themeBgDeep",
                "themeSurface",
                "themeBgInput",
                "themeBorderColor",
                "themeTextPrimary",
                "themeTextMuted",
                "themeErrorColor",
                "themeSuccessColor",
                "themeBorderRadius",
                "themeFontFamily",
                "themeLogoUrl",
                "themeFaviconUrl",
                "emailSupportEmail",
                "themeLoginLayout",
                "themeLoginTagline",
                "themeLoginBackgroundUrl",
                "themeShowSignInApp",
                "themeDefaultLocale",
            ).forEach { name ->
                assertContains(tag(html, """name="$name""""), """form="branding-form"""", message = name)
            }
        }

    @Test
    fun `the accent, radius and all-colors controls follow the contract`() =
        testApplication {
            val html = page()

            assertContains(tag(html, """data-color-key="accent""""), """type="color"""")
            assertContains(html, """data-hex-key="accent"""")
            listOf("0", "8", "40").forEach { assertContains(html, """data-radius="$it"""") }
            val radius = tag(html, """id="field-radius"""")
            assertContains(radius, "data-radius-input")
            assertContains(radius, """value="8"""")
            listOf("dark", "light", "simple").forEach { assertContains(html, """data-preset="$it"""") }
            assertContains(html, """id="preset-note"""")
            val allColors = assertNotNull(Regex("""<details[^>]*id="all-colors"[\s\S]*?</details>""").find(html)).value
            assertContains(allColors, "data-contrast-summary")
            listOf(
                "accentHover",
                "accentFg",
                "bg",
                "surface",
                "input",
                "border",
                "text",
                "muted",
                "error",
                "success",
            ).forEach {
                assertContains(allColors, """data-color-key="$it"""")
                assertContains(allColors, """data-hex-key="$it"""")
            }
        }

    @Test
    fun `a stored 64px radius renders a field that accepts 64`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()
            val saved = client.submitForm(branding, parameters { append("themeBorderRadius", "64") })
            assertEquals(HttpStatusCode.Found, saved.status)

            val radius = tag(client.get(branding).bodyAsText(), """id="field-radius"""")

            assertContains(radius, """value="64"""")
            assertContains(radius, """max="64"""")
        }

    @Test
    fun `the save bar status is branding-status, reading Saved after a save`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            val clean = client.get(branding).bodyAsText()
            val saved = client.get("$branding?saved=true").bodyAsText()

            // The clean text comes from the script, so nothing claims "no changes" without it.
            val status = tag(clean, """id="branding-status"""")
            assertContains(status, """data-clean="${EnglishStrings.SAVE_BAR_CLEAN}"""")
            assertContains(clean, "$status</span>")
            assertContains(saved, Regex("""id="branding-status"[^>]*>${EnglishStrings.SAVE_BAR_SAVED}<"""))
        }

    @Test
    fun `a refused save re-renders the page around the preview`() =
        testApplication {
            val client = adminClient()
            client.loginAsAdmin()

            val response = client.submitForm(branding, parameters { append("themeAccentColor", "#12") })

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertContains(response.bodyAsText(), """id="preview-frame"""")
        }

    @Test
    fun `fallback language lists Follow the browser and each loaded locale`() {
        val workspace = Tenant(id = TenantId(2), slug = "acme", displayName = "Acme Corp", issuerUrl = null)
        val html =
            createHTML().html {
                AdminView.brandingPage(
                    workspace,
                    emptyList(),
                    "admin",
                    previewHtml = "<!DOCTYPE html><html></html>",
                    availableLocales = setOf("es", "en"),
                )()
            }

        val select = assertNotNull(Regex("""<select[^>]*name="themeDefaultLocale"[\s\S]*?</select>""").find(html)).value
        assertContains(
            select,
            """<option value="" selected="selected">${EnglishStrings.BRANDING_LOCALE_BROWSER}</option>""",
        )
        assertContains(select, """<option value="en">English (en)</option>""")
        assertContains(select, """<option value="es">Español (es)</option>""")
    }

    @Test
    fun `a saved tagline with markup is escaped in the field and the frame`() =
        testApplication {
            val tagline = "<script>alert(1)</script>"
            h.tenantRepo.add(
                h.acme.copy(theme = TenantTheme.DEFAULT.copy(loginLayout = LoginLayout.SPLIT, loginTagline = tagline)),
            )

            val html = page()

            assertFalse(html.contains("<script>alert(1)"))
            assertContains(tag(html, """name="themeLoginTagline""""), "value=\"&lt;script&gt;alert(1)&lt;/script&gt;\"")
            assertContains(tag(html, """id="preview-frame""""), "&amp;lt;script&amp;gt;alert(1)")
        }
}
