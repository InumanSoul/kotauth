package com.kauth.adapter.web.auth

import com.kauth.adapter.web.ViewContext
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.NameFormat
import com.kauth.domain.model.ProviderKey
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.TenantTheme
import com.kauth.infrastructure.EnglishOnlyTranslation
import kotlinx.html.HTML
import kotlinx.html.html
import kotlinx.html.stream.createHTML
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The register page per the design: name fields by format, username only where it signs in, one password. */
class RegisterPageViewTest {
    private val ctx =
        ViewContext(
            theme = TenantTheme.LIGHT,
            workspaceName = "Acme",
            locale = "en",
            translator = EnglishOnlyTranslation(),
        )

    private fun render(page: HTML.() -> Unit): String = createHTML().html { page() }

    private fun register(
        mode: LoginIdentifierMode = LoginIdentifierMode.USERNAME,
        names: NameFormat = NameFormat.FULL_NAME,
        password: Boolean = true,
        emailCode: Boolean = false,
        providers: List<LoginProvider> = emptyList(),
        policy: SecurityConfig = SecurityConfig(),
    ) = render(
        AuthView.registerPage(
            tenantSlug = "acme",
            ctx = ctx,
            enabledProviders = providers,
            passwordPolicy = policy,
            passwordLoginEnabled = password,
            loginIdentifierMode = mode,
            nameFormat = names,
            emailCodeEnabled = emailCode,
        ),
    )

    /** The form's input names, in order, without the hidden tokens. */
    private fun String.fields(): List<String> =
        Regex("<input[^>]*name=\"([^\"]+)\"")
            .findAll(substringAfter("<form"))
            .map { it.groupValues[1] }
            .filterNot { it == "csrf" || it == "token" }
            .toList()

    @Test
    fun `a username workspace with full names asks for name, email, username and one password`() {
        val html = register()

        assertEquals(listOf("fullName", "email", "username", "password"), html.fields())
        assertFalse(html.contains("confirm"), "no confirm field, and no client-side mismatch hook")
        assertContains(html, "autocomplete=\"name\"")
        assertContains(html, "aria-describedby=\"password-hint\"")
        assertContains(html, "<p class=\"field-hint\" id=\"password-hint\">At least 8 characters.</p>")
        assertContains(html, "data-label-hide=\"Hide password\"")
    }

    @Test
    fun `an email workspace with first and last names never shows a username`() {
        val html = register(LoginIdentifierMode.EMAIL, NameFormat.GIVEN_FAMILY)

        assertEquals(listOf("givenName", "familyName", "email", "password"), html.fields())
        assertContains(html, "class=\"field-pair\"")
        assertContains(html, "autocomplete=\"given-name\"")
        assertContains(html, "autocomplete=\"family-name\"")
    }

    @Test
    fun `an either workspace still asks for a username`() {
        assertTrue("username" in register(LoginIdentifierMode.EITHER).fields())
    }

    @Test
    fun `password sign-in off asks for name and email and ends in an email button`() {
        val link = register(LoginIdentifierMode.EMAIL, password = false)
        assertEquals(listOf("fullName", "email"), link.fields())
        assertContains(link, ">Email me a sign-in link</button>")

        assertContains(
            register(LoginIdentifierMode.EMAIL, password = false, emailCode = true),
            ">Continue with email</button>",
        )
    }

    @Test
    fun `providers come first with one divider, and no divider without them`() {
        val html = register(providers = listOf(LoginProvider(ProviderKey.GOOGLE)))
        val provider = html.indexOf("Continue with Google")
        val divider = html.indexOf("auth-divider")
        val form = html.indexOf("<form")
        assertTrue(provider in 0 until divider && divider < form, "provider $provider, divider $divider, form $form")

        assertFalse(register().contains("auth-divider"))
    }

    @Test
    fun `the hint states every combination of the policy's rules`() {
        fun hint(
            upper: Boolean,
            number: Boolean,
            special: Boolean,
        ) = passwordHintText(
            ctx,
            SecurityConfig(
                passwordMinLength = 10,
                passwordRequireUppercase = upper,
                passwordRequireNumber = number,
                passwordRequireSpecial = special,
            ),
        )

        assertEquals("At least 10 characters.", hint(false, false, false))
        assertEquals("At least 10 characters, including an uppercase letter.", hint(true, false, false))
        assertEquals("At least 10 characters, including a number.", hint(false, true, false))
        assertEquals("At least 10 characters, including a special character.", hint(false, false, true))
        assertEquals("At least 10 characters, including an uppercase letter and a number.", hint(true, true, false))
        assertEquals(
            "At least 10 characters, including an uppercase letter and a special character.",
            hint(true, false, true),
        )
        assertEquals("At least 10 characters, including a number and a special character.", hint(false, true, true))
        assertEquals(
            "At least 10 characters, including an uppercase letter, a number and a special character.",
            hint(true, true, true),
        )
    }

    @Test
    fun `reset, forced change and invite pages ask for the new password once`() {
        val pages =
            listOf(
                render(AuthView.resetPasswordPage("acme", ctx, token = "t")),
                render(AuthView.forceChangePasswordPage("acme", ctx, token = "t")),
                render(AuthView.acceptInvitePage("acme", ctx, token = "t", csrf = "c")),
            )
        for (html in pages) {
            assertEquals(1, Regex("type=\"password\"").findAll(html).count())
            assertFalse(html.contains("confirm_password"))
            assertContains(html, "id=\"new_password-hint\"")
        }
    }

    @Test
    fun `the invite page asks for a name only when the account has none`() {
        val named = render(AuthView.acceptInvitePage("acme", ctx, token = "t", csrf = "c"))
        assertFalse(named.contains("name=\"fullName\""))

        val unnamed =
            render(
                AuthView.acceptInvitePage(
                    "acme",
                    ctx,
                    token = "t",
                    csrf = "c",
                    askName = true,
                    nameFormat = NameFormat.GIVEN_FAMILY,
                ),
            )
        assertEquals(listOf("givenName", "familyName", "new_password"), unnamed.fields())
    }
}
