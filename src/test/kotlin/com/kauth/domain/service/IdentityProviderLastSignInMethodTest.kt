package com.kauth.domain.service

import com.kauth.domain.model.ProviderKey
import com.kauth.domain.model.ProviderKind
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.fakes.FakeIdentityProviderRepository
import com.kauth.fakes.FakeTenantRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** A workspace keeps at least one way to sign in when an identity provider is turned off or removed. */
class IdentityProviderLastSignInMethodTest {
    private val providers = FakeIdentityProviderRepository()
    private val tenants = FakeTenantRepository()
    private val service = IdentityProviderService(providers, tenants)

    private val tenantId = TenantId(7)
    private val google = ProviderKey.of("google")!!

    private fun workspace(
        passwordLogin: Boolean = false,
        magicLink: Boolean = false,
        emailOtp: Boolean = false,
        passkeys: Boolean = false,
    ) = tenants.add(
        Tenant(
            id = tenantId,
            slug = "acme",
            displayName = "Acme",
            issuerUrl = null,
            securityConfig =
                SecurityConfig(
                    passwordLoginEnabled = passwordLogin,
                    magicLinkEnabled = magicLink,
                    emailOtpLoginEnabled = emailOtp,
                ),
            passkeysEnabled = passkeys,
        ),
    )

    private fun disableGoogle() =
        service.save(
            tenantId,
            key = google,
            clientId = "client-google",
            clientSecret = null,
            kind = ProviderKind.OAUTH2,
            enabled = false,
        )

    private fun assertRefused(result: AdminResult<*>) {
        val error = assertIs<AdminError.Validation>(assertIs<AdminResult.Failure>(result).error)
        assertEquals(
            "Turn on another sign-in method first: this is the only way people can sign in.",
            error.message,
        )
    }

    @Test
    fun `turning off the only enabled provider is refused when no built-in method is on`() {
        workspace()
        providers.seed(tenantId, "google")

        assertRefused(disableGoogle())
        assertEquals(true, providers.findByTenantAndProvider(tenantId, google)?.enabled)
    }

    @Test
    fun `deleting the only enabled provider is refused when no built-in method is on`() {
        workspace()
        providers.seed(tenantId, "google")

        assertRefused(service.delete(tenantId, google))
        assertNotNull(providers.findByTenantAndProvider(tenantId, google))
    }

    @Test
    fun `turning off the only provider is allowed while a built-in method is on`() {
        for (built in listOf(
            { workspace(passwordLogin = true) },
            { workspace(magicLink = true) },
            { workspace(emailOtp = true) },
            { workspace(passkeys = true) },
        )) {
            providers.clear()
            built()
            providers.seed(tenantId, "google")

            assertIs<AdminResult.Success<*>>(disableGoogle())
            assertEquals(false, providers.findByTenantAndProvider(tenantId, google)?.enabled)
        }
    }

    @Test
    fun `deleting the only provider is allowed while a built-in method is on`() {
        workspace(passkeys = true)
        providers.seed(tenantId, "google")

        assertIs<AdminResult.Success<Unit>>(service.delete(tenantId, google))
        assertNull(providers.findByTenantAndProvider(tenantId, google))
    }

    @Test
    fun `turning off or deleting one provider is allowed while another is enabled`() {
        workspace()
        providers.seed(tenantId, "google")
        providers.seed(tenantId, "github")

        assertIs<AdminResult.Success<*>>(disableGoogle())
        assertIs<AdminResult.Success<Unit>>(service.delete(tenantId, google))
    }

    @Test
    fun `a disabled provider can still be deleted when nothing else is on`() {
        workspace()
        providers.seed(tenantId, "google", enabled = false)

        assertIs<AdminResult.Success<Unit>>(service.delete(tenantId, google))
    }
}
