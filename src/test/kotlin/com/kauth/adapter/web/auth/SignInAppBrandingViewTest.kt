package com.kauth.adapter.web.auth

import com.kauth.adapter.web.SignInApp
import com.kauth.adapter.web.ViewContext
import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.LoginLayout
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.infrastructure.BundleTranslation
import com.kauth.infrastructure.EnglishOnlyTranslation
import kotlinx.html.HTML
import kotlinx.html.body
import kotlinx.html.div
import kotlinx.html.html
import kotlinx.html.stream.createHTML
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** The auth pages name the application whose OAuth flow is open, and look as before when there is none. */
class SignInAppBrandingViewTest {
    private fun render(page: HTML.() -> Unit): String = createHTML().html { page() }

    private val cobalto =
        SignInApp(
            name = "Cobalto",
            iconUrl = "https://cdn.oriana.example/cobalto.svg",
            loginTagline = "Your plant, in order",
            brandColor = "#0A6EBD",
        )

    private val shown = TenantTheme.DEFAULT.copy(showSignInApp = true)
    private val split = shown.copy(loginLayout = LoginLayout.SPLIT, loginTagline = "Oriana")

    private val ctx =
        ViewContext.englishOnly(
            theme = shown,
            workspaceName = "Oriana",
            translator = EnglishOnlyTranslation(),
        )

    private fun shell(
        theme: TenantTheme,
        app: SignInApp?,
    ): String =
        render {
            body {
                authShell("Oriana", theme, app) {
                    div("card") { +"card-content" }
                }
            }
        }

    @Test
    fun `without an application the shell renders exactly as before`() {
        listOf(TenantTheme.DEFAULT, split).forEach { theme ->
            val before =
                render {
                    body { authShell("Oriana", theme) { div("card") { +"card-content" } } }
                }
            assertEquals(before, shell(theme, app = null))
            assertFalse(before.contains("brand-app"))
            assertFalse(before.contains("--app-brand"))
        }
    }

    @Test
    fun `the application stays unnamed unless the workspace turns it on`() {
        assertFalse(TenantTheme.DEFAULT.showSignInApp)
        assertFalse(shell(TenantTheme.DEFAULT.copy(showSignInApp = false), cobalto).contains("brand-app"))
        assertContains(shell(TenantTheme.DEFAULT.copy(showSignInApp = true), cobalto), "class=\"brand-app\"")
    }

    @Test
    fun `the brand block names the application with its icon`() {
        val html = shell(shown, cobalto)

        assertContains(html, "class=\"brand-app\"")
        assertContains(html, "src=\"https://cdn.oriana.example/cobalto.svg\"")
        assertContains(html, "<span class=\"brand-app__name\">Cobalto</span>")
    }

    @Test
    fun `an application without an icon shows its first letter`() {
        val html = shell(shown, cobalto.copy(name = "factura", iconUrl = null))

        assertContains(html, "brand-app__icon--letter")
        assertContains(html, ">F</span>")
    }

    @Test
    fun `an icon URL that is not http or https is not rendered`() {
        val html = shell(shown, cobalto.copy(iconUrl = "javascript:alert(1)"))

        assertFalse(html.contains("javascript:"))
        assertContains(html, "brand-app__icon--letter")
    }

    @Test
    fun `the split panel shows the application's tagline and is tinted with its colour`() {
        val html = shell(split, cobalto)

        assertContains(html, "class=\"shell__panel shell__panel--app\"")
        assertContains(html, "Your plant, in order")
        assertFalse(html.contains(">Oriana</p>"), "the workspace tagline gives way to the application's")
        assertContains(html, "style=\"--app-brand:#0A6EBD;--app-brand-fg:#FFFFFF\"")
    }

    @Test
    fun `the split panel keeps the workspace tagline and colours when the application sets none`() {
        val html = shell(split, cobalto.copy(loginTagline = null, brandColor = null))

        assertContains(html, "<p class=\"shell__tagline\">Oriana</p>")
        assertContains(html, "<aside class=\"shell__panel\"")
        assertFalse(html.contains("--app-brand"))
        assertContains(html, "<span class=\"brand-app__name\">Cobalto</span>")
    }

    @Test
    fun `the brand colour never replaces the accent of the primary button`() {
        val html =
            render(
                AuthView.loginPage(
                    tenantSlug = "oriana",
                    ctx = ctx.copy(theme = split, app = cobalto),
                    loginIdentifierMode = LoginIdentifierMode.USERNAME,
                ),
            )

        assertContains(html, "--color-accent:       ${split.accentColor};")
        assertContains(html, "class=\"btn\"")
        assertFalse(html.contains("--color-accent:       #0A6EBD"))
    }

    @Test
    fun `a light brand colour gets dark text, a dark one light text`() {
        assertEquals("#000000", cobalto.copy(brandColor = "#FFCC00").brandForeground)
        assertEquals("#000000", cobalto.copy(brandColor = "#fc0").brandForeground)
        assertEquals("#FFFFFF", cobalto.copy(brandColor = "#0A6EBD").brandForeground)
        assertEquals("#FFFFFF", cobalto.copy(brandColor = "#000a").brandForeground)
        assertEquals(null, cobalto.copy(brandColor = null).brandForeground)
    }

    @Test
    fun `every sign-in page names the application`() {
        val branded = ctx.copy(app = cobalto)
        val pages =
            mapOf(
                "login" to
                    AuthView.loginPage("oriana", branded, loginIdentifierMode = LoginIdentifierMode.EMAIL),
                "register" to AuthView.registerPage("oriana", branded),
                "magic link" to AuthView.magicLinkPage("oriana", branded),
                "email code, enter email" to AuthView.emailOtpEnterEmailPage("oriana", branded),
                "email code, enter code" to AuthView.emailOtpEnterCodePage("oriana", branded, email = "a@b.c"),
                "MFA challenge" to AuthView.mfaChallengePage("oriana", branded),
                "MFA enrollment" to AuthView.mfaEnrollIntroPage("oriana", branded),
                "forgot password" to AuthView.forgotPasswordPage("oriana", branded),
                "reset password" to AuthView.resetPasswordPage("oriana", branded, token = "t"),
            )
        pages.forEach { (name, page) ->
            val html = render(page)
            assertContains(html, "<span class=\"brand-app__name\">Cobalto</span>", message = name)
            assertContains(html, "--app-brand:#0A6EBD", message = name)
        }
        pages.keys
            .zip(
                listOf(
                    AuthView.loginPage("oriana", ctx, loginIdentifierMode = LoginIdentifierMode.EMAIL),
                    AuthView.registerPage("oriana", ctx),
                    AuthView.magicLinkPage("oriana", ctx),
                    AuthView.emailOtpEnterEmailPage("oriana", ctx),
                    AuthView.emailOtpEnterCodePage("oriana", ctx, email = "a@b.c"),
                    AuthView.mfaChallengePage("oriana", ctx),
                    AuthView.mfaEnrollIntroPage("oriana", ctx),
                    AuthView.forgotPasswordPage("oriana", ctx),
                    AuthView.resetPasswordPage("oriana", ctx, token = "t"),
                ),
            ).forEach { (name, page) ->
                val html = render(page)
                assertFalse(html.contains("brand-app"), "$name without an application")
                assertFalse(html.contains("--app-brand"), "$name without an application")
            }
    }

    @Test
    fun `the badge reads "to continue to" the application, in the page's language`() {
        val app =
            Application(
                id = ApplicationId(1),
                tenantId = TenantId(1),
                clientId = "cobalto",
                name = "Cobalto",
                description = null,
                accessType = AccessType.PUBLIC,
                enabled = true,
                redirectUris = emptyList(),
            )
        val spanish =
            ViewContext(
                theme = shown,
                workspaceName = "Oriana",
                locale = "es",
                translator =
                    BundleTranslation(Path.of("docs/i18n")),
            )

        assertContains(shell(shown, ctx.signInApp(app)), "brand-app__name\">to continue to Cobalto<")
        assertContains(shell(shown, spanish.signInApp(app)), "brand-app__name\">para seguir a Cobalto<")
    }

    @Test
    fun `the check-email page keeps the app's shell and speaks voseo`() {
        val spanish =
            ViewContext(
                theme = shown,
                workspaceName = "Oriana",
                locale = "es",
                translator = BundleTranslation(Path.of("docs/i18n")),
                app = cobalto.copy(continueLabel = "para seguir a Cobalto"),
            )

        val page = render(AuthView.checkEmailPage("oriana", spanish, email = "ana@example.com"))

        assertContains(page, "Revisá tu correo")
        assertContains(page, "ana@example.com")
        assertContains(page, "Mandar el enlace de nuevo")
        assertContains(page, "Usar otro correo")
        assertContains(page, "para seguir a Cobalto")
        assertContains(page, "https://cdn.oriana.example/cobalto.svg")
    }

    @Test
    fun `the email code pages follow the workspace's split layout like every other page`() {
        val splitCtx = ctx.copy(theme = split)
        listOf(
            AuthView.emailOtpEnterEmailPage("oriana", splitCtx),
            AuthView.emailOtpEnterCodePage("oriana", splitCtx, email = "a@b.c"),
        ).forEach { page ->
            val html = render(page)
            assertContains(html, "class=\"shell shell--split\"")
            assertContains(html, "class=\"shell__panel")
        }
    }
}
