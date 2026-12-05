package com.kauth.adapter.web.portal

import com.kauth.adapter.web.ViewContext
import com.kauth.domain.model.TenantTheme
import com.kauth.infrastructure.EnglishOnlyTranslation
import kotlinx.html.HTML
import kotlinx.html.html
import kotlinx.html.stream.createHTML
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse

class PortalRecoveryCodesCardTest {
    private val ctx = ViewContext.englishOnly(TenantTheme.DEFAULT, "Acme", EnglishOnlyTranslation())
    private val session = PortalSession(userId = 10, tenantId = 1, tenantSlug = "acme", username = "alice")

    private fun render(
        card: RecoveryCodesCard?,
        as_: PortalSession = session,
    ): String {
        val page: HTML.() -> Unit =
            PortalView.mfaPage(slug = "acme", session = as_, ctx = ctx, mfaEnabled = false, recoveryCodes = card)
        return createHTML().html { page() }
    }

    @Test
    fun `a passkey-only user sees how many codes are left and a passkey to confirm a new set`() {
        val html = render(RecoveryCodesCard(left = 5, byCode = false, byPasskey = true))

        assertContains(html, "Recovery codes")
        assertContains(html, "5 of 8 left. Each one signs you in once if you lose your passkey or authenticator app.")
        assertContains(html, "Generate new codes")
        assertContains(html, "Your old codes stop working.")
        assertContains(html, "data-recovery-action=\"passkey\"")
        assertFalse(html.contains("id=\"regen-code\""), "No code field without an authenticator app")
        assertContains(html, "kotauth-passkeys.min.js")
    }

    @Test
    fun `an authenticator-only user confirms with a code and loads no passkey script`() {
        val html = render(RecoveryCodesCard(left = 8, byCode = true, byPasskey = false))

        assertContains(html, "id=\"regen-code\"")
        assertFalse(html.contains("data-recovery-action=\"passkey\""))
        assertFalse(html.contains("kotauth-passkeys.min.js"))
    }

    @Test
    fun `a user without a second factor sees no card`() {
        assertFalse(render(null).contains("recovery-codes-card"))
    }

    @Test
    fun `an impersonating admin sees no card`() {
        val impersonated =
            session.copy(
                impersonatorAdminUserId = 1,
                impersonatorAdminUsername = "admin",
                impersonatorAdminSessionId = 99,
            )

        assertFalse(
            render(RecoveryCodesCard(8, byCode = true, byPasskey = true), impersonated).contains("recovery-codes-card"),
        )
    }
}
