package com.kauth.adapter.web.auth

import com.kauth.adapter.web.ViewContext
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.ProviderKey
import com.kauth.domain.model.TenantTheme
import com.kauth.infrastructure.EnglishOnlyTranslation
import kotlinx.html.HTML
import kotlinx.html.html
import kotlinx.html.stream.createHTML
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The sign-in page in three levels: one primary block, one "or", one list of equal alternatives. */
class LeveledSignInViewTest {
    private fun render(page: HTML.() -> Unit): String = createHTML().html { page() }

    private val ctx =
        ViewContext(
            theme = TenantTheme.LIGHT,
            workspaceName = "Acme",
            locale = "en",
            translator = EnglishOnlyTranslation(),
        )

    private fun provider(key: String) = LoginProvider(requireNotNull(ProviderKey.of(key)))

    private val google = LoginProvider(ProviderKey.GOOGLE)
    private val github = LoginProvider(ProviderKey.GITHUB)

    private fun login(
        password: Boolean = true,
        passkeys: Boolean = false,
        magicLink: Boolean = false,
        emailCode: Boolean = false,
        providers: List<LoginProvider> = emptyList(),
        registration: Boolean = true,
    ): String =
        render(
            AuthView.loginPage(
                tenantSlug = "acme",
                ctx = ctx,
                enabledProviders = providers,
                registrationEnabled = registration,
                magicLinkEnabled = magicLink,
                passwordLoginEnabled = password,
                emailOtpLoginEnabled = emailCode,
                passkeysEnabled = passkeys,
                loginIdentifierMode = LoginIdentifierMode.USERNAME,
            ),
        )

    private fun String.dividers(): Int = Regex("class=\"auth-divider\"").findAll(this).count()

    private fun String.card(): String =
        substringAfter("<div class=\"card\">").substringBefore("<p class=\"auth-switch\">")

    /** The methods list's entries, in order, as their visible labels. */
    private fun String.methodLabels(): List<String> {
        val list = substringAfter("<div class=\"auth-methods\">", missingDelimiterValue = "")
        return Regex("class=\"btn-method[^\"]*\"[^>]*>(.*?)</(?:a|button)>", RegexOption.DOT_MATCHES_ALL)
            .findAll(list)
            .map { Regex("<[^>]+>").replace(it.groupValues[1], "").trim() }
            .toList()
    }

    @Test
    fun `everything on renders one divider and the methods in fixed order`() {
        val html = login(passkeys = true, magicLink = true, emailCode = true, providers = listOf(google, github))

        assertEquals(1, html.dividers())
        assertEquals(listOf("Sign in with a passkey", "Continue with email", "Google", "GitHub"), html.methodLabels())
        assertFalse(html.contains("or continue with"))
        assertFalse(html.contains("instead"), "the old 'instead' links are gone from the sign-in page")
    }

    @Test
    fun `the passkey error alert sits between the divider and the list`() {
        val html = login(passkeys = true, providers = listOf(google))

        val divider = html.indexOf("auth-divider")
        val alert = html.indexOf("id=\"passkey-error\"")
        val list = html.indexOf("class=\"auth-methods\"")
        assertTrue(divider in 0 until alert && alert < list, "divider $divider, alert $alert, list $list")
    }

    @Test
    fun `two or more providers go in a grid labelled by name, with the full label for screen readers`() {
        val five = listOf(google, github, provider("okta"), provider("azure"), provider("acme-sso"))
        val html = login(providers = five)

        assertContains(html, "class=\"auth-methods__grid\"")
        assertEquals(5, Regex("class=\"btn-method\" aria-label=\"Continue with ").findAll(html).count())
        assertContains(html, "aria-label=\"Continue with Google\"")
        assertEquals(listOf("Google", "GitHub", "Okta", "Azure", "Acme Sso"), html.methodLabels())
    }

    @Test
    fun `a single provider is one full-width button saying continue with`() {
        val html = login(providers = listOf(google))

        assertEquals(1, html.dividers())
        assertFalse(html.contains("auth-methods__grid"))
        assertEquals(listOf("Continue with Google"), html.methodLabels())
    }

    @Test
    fun `the email entry's label and target follow the link and code rule`() {
        fun entry(html: String): Pair<String, String> {
            val match =
                assertNotNull(
                    Regex(
                        "<a href=\"([^\"]+)\" class=\"btn-method\">(.*?)</a>",
                        RegexOption.DOT_MATCHES_ALL,
                    ).find(html),
                )
            return match.groupValues[1] to Regex("<[^>]+>").replace(match.groupValues[2], "").trim()
        }

        assertEquals("/t/acme/magic-link" to "Email me a sign-in link", entry(login(magicLink = true)))
        assertEquals("/t/acme/email-otp" to "Email me a sign-in code", entry(login(emailCode = true)))
        assertEquals("/t/acme/email-otp" to "Continue with email", entry(login(magicLink = true, emailCode = true)))
    }

    @Test
    fun `with password sign-in off the email form is the primary block`() {
        val both = login(password = false, magicLink = true, emailCode = true, providers = listOf(google))
        assertContains(both, "<form id=\"email-sign-in\" action=\"/t/acme/email-otp/send\"")
        assertContains(both, ">Continue with email</button>")
        assertEquals(1, both.dividers())
        // The email entry leaves the list; with both methods on, a second submit offers the link.
        assertEquals(listOf("Email me a sign-in link instead", "Continue with Google"), both.methodLabels())
        val instead =
            assertNotNull(both.split("<button").firstOrNull { it.contains("Email me a sign-in link instead") })
        assertContains(instead, "type=\"submit\"")
        assertContains(instead, "form=\"email-sign-in\"")
        assertContains(instead, "formaction=\"/t/acme/magic-link/send\"")

        val code = login(password = false, emailCode = true)
        assertContains(code, "action=\"/t/acme/email-otp/send\"")
        assertContains(code, ">Email me a sign-in code</button>")
        assertFalse(code.contains("instead"))
        assertEquals(0, code.dividers(), "no alternatives, no divider")

        val link = login(password = false, magicLink = true)
        assertContains(link, "action=\"/t/acme/magic-link/send\"")
        assertContains(link, ">Email me a sign-in link</button>")
    }

    @Test
    fun `with no primary block the methods sit directly under the header`() {
        val html = login(password = false, passkeys = true, providers = listOf(google, github))

        assertEquals(0, html.dividers())
        assertFalse(html.contains("<form"))
        assertEquals(listOf("Sign in with a passkey", "Google", "GitHub"), html.methodLabels())
    }

    @Test
    fun `forgot password follows the password input, so Tab reaches it before the submit`() {
        val html = login()

        val password = html.indexOf("id=\"password\"")
        val forgot = html.indexOf("href=\"/t/acme/forgot-password\"")
        val submit = html.indexOf(">Sign In</button>")
        assertTrue(password in 0 until forgot && forgot < submit, "password $password, forgot $forgot, submit $submit")
        assertContains(html, "class=\"field field--with-aside\"")
    }

    @Test
    fun `the register line sits outside the card, naming the workspace`() {
        val html = login()

        assertFalse(html.card().contains("/t/acme/register"))
        assertContains(
            html,
            "<p class=\"auth-switch\">New to Acme? <a href=\"/t/acme/register\">Create an account</a></p>",
        )
        assertFalse(login(registration = false).contains("auth-switch"))
    }

    @Test
    fun `the divider renders at most once in every configuration`() {
        for (password in listOf(true, false)) {
            for (passkeys in listOf(true, false)) {
                for (email in listOf(0, 1, 2, 3)) {
                    for (providers in listOf(emptyList(), listOf(google), listOf(google, github))) {
                        val html =
                            login(
                                password = password,
                                passkeys = passkeys,
                                magicLink = email and 1 != 0,
                                emailCode = email and 2 != 0,
                                providers = providers,
                            )
                        assertTrue(
                            html.dividers() <= 1,
                            "password=$password passkeys=$passkeys email=$email $providers",
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `the register page offers providers through the same methods list`() {
        val html =
            render(
                AuthView.registerPage(
                    tenantSlug = "acme",
                    ctx = ctx,
                    enabledProviders = listOf(google, github),
                ),
            )

        assertEquals(1, html.dividers())
        assertEquals(listOf("Google", "GitHub"), html.methodLabels())
        assertFalse(html.contains("btn-social"))
        assertFalse(html.card().contains("Already have an account?"), "the sign-in line sits under the card")
        assertContains(
            html,
            "<p class=\"auth-switch\">Already have an account? <a href=\"/t/acme/authorize\">Sign in</a></p>",
        )
    }

    @Test
    fun `the email page offers a link as a second submit only when both email methods are on`() {
        val both = render(AuthView.emailOtpEnterEmailPage("acme", ctx, magicLinkEnabled = true))
        assertContains(both, "<h1 class=\"card-title\">Sign in with email</h1>")
        assertContains(both, "<title>Acme | Sign in with email</title>")
        val instead = assertNotNull(Regex("<button[^>]*formaction=\"/t/acme/magic-link/send\"[^>]*>").find(both)).value
        assertContains(instead, "type=\"submit\"")
        // Inside the form that holds the typed address, so it posts without script.
        val form = both.substringAfter("action=\"/t/acme/email-otp/send\"").substringBefore("</form>")
        assertContains(form, "formaction=\"/t/acme/magic-link/send\"")
        assertContains(form, "name=\"email\"")

        val codeOnly = render(AuthView.emailOtpEnterEmailPage("acme", ctx))
        assertFalse(codeOnly.contains("magic-link"))
        assertContains(codeOnly, "<h1 class=\"card-title\">Sign in with email code</h1>")
    }
}
