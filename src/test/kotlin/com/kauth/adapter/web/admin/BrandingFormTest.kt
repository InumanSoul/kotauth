package com.kauth.adapter.web.admin

import com.kauth.domain.model.LoginLayout
import com.kauth.domain.model.TenantTheme
import io.ktor.http.Parameters
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BrandingFormTest {
    private val stored =
        TenantTheme(
            accentColor = "#112233",
            borderRadius = "12px",
            logoUrl = "/assets/logo.png",
            defaultLocale = "es",
            loginLayout = LoginLayout.SPLIT,
            loginTagline = "Hello",
            showSignInApp = true,
        )

    private fun form(vararg pairs: Pair<String, String>) = Parameters.build { pairs.forEach { (k, v) -> append(k, v) } }

    @Test
    fun `missing fields keep the stored values`() {
        val draft = Parameters.Empty.brandingDraft(stored, setOf("en", "es"))

        // Absent text fields are not stored values: Save clears these, the checkbox is off.
        assertEquals(
            stored.copy(logoUrl = null, defaultLocale = null, loginTagline = null, showSignInApp = false),
            draft,
        )
    }

    @Test
    fun `an unknown locale is dropped`() {
        val draft = form("themeDefaultLocale" to "xx").brandingDraft(stored, setOf("en"))

        assertNull(draft.defaultLocale)
    }

    @Test
    fun `the layout is read case-insensitively and an unknown one keeps the stored`() {
        val centeredStored = stored.copy(loginLayout = LoginLayout.CENTERED)

        assertEquals(
            LoginLayout.SPLIT,
            form("themeLoginLayout" to "split").brandingDraft(centeredStored, setOf("en")).loginLayout,
        )
        assertEquals(
            LoginLayout.SPLIT,
            form("themeLoginLayout" to "diagonal").brandingDraft(stored, setOf("en")).loginLayout,
        )
    }

    @Test
    fun `an untouched image field keeps the stored URL`() {
        val draft =
            form("themeLogoUrl" to "/old.png", "themeLogoUrlRendered" to "/old.png")
                .brandingDraft(stored, setOf("en"))

        assertEquals("/assets/logo.png", draft.logoUrl)
    }

    @Test
    fun `the show-application box is on only when sent as true`() {
        assertEquals(true, form("themeShowSignInApp" to "true").brandingDraft(stored, setOf("en")).showSignInApp)
        assertEquals(false, form("themeShowSignInApp" to "on").brandingDraft(stored, setOf("en")).showSignInApp)
        assertEquals(false, Parameters.Empty.brandingDraft(stored, setOf("en")).showSignInApp)
    }

    @Test
    fun `a radius given as a bare number is read as pixels`() {
        assertEquals("24px", form("themeBorderRadius" to " 24 ").brandingDraft(stored, setOf("en")).borderRadius)
        assertEquals("1rem", form("themeBorderRadius" to "1rem").brandingDraft(stored, setOf("en")).borderRadius)
    }

    @Test
    fun `a blank radius keeps the stored one`() {
        assertEquals("12px", form("themeBorderRadius" to " ").brandingDraft(stored, setOf("en")).borderRadius)
    }

    @Test
    fun `the support email is trimmed and blank becomes null`() {
        assertEquals("a@b.co", form("emailSupportEmail" to "  a@b.co ").supportEmailDraft())
        assertNull(form("emailSupportEmail" to "   ").supportEmailDraft())
        assertNull(Parameters.Empty.supportEmailDraft())
    }
}
