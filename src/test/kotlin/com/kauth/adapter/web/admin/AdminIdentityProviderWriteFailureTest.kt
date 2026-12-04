package com.kauth.adapter.web.admin

import com.kauth.domain.model.IdentityProvider
import com.kauth.domain.model.ProviderKey
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** A provider toggle or delete the service refuses is reported on the provider's page, never as a save. */
class AdminIdentityProviderWriteFailureTest : AuthenticationPageTestSupport() {
    private val google = ProviderKey.of("google")!!
    private val toggle get() = "$ws/settings/identity-providers/google/enabled"
    private val lastMethod = "Turn on another sign-in method first: this is the only way people can sign in."

    private fun storedGoogle() = idpRepo.findByTenantAndProvider(workspaceId, google)

    private fun seedGoogleWithoutSecret() =
        idpRepo.add(
            IdentityProvider(
                tenantId = workspaceId,
                provider = google,
                clientId = "client-google",
                clientSecret = "",
                enabled = false,
            ),
        )

    private fun turnOffEveryBuiltInMethod() {
        tenantRepo.update(
            stored().copy(
                passkeysEnabled = false,
                securityConfig =
                    stored().securityConfig.copy(
                        passwordLoginEnabled = false,
                        magicLinkEnabled = false,
                        emailOtpLoginEnabled = false,
                    ),
            ),
        )
    }

    @Test
    fun `a refused enable from sign-in methods shows the error instead of a saved toast`() =
        adminTest { client ->
            seedGoogleWithoutSecret()

            val response =
                client.post(toggle) {
                    append("enabled", "true")
                    append("from", "sign-in-methods")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertNull(response.headers["Location"])
            assertContains(response.bodyAsText(), "A client secret is required.")
            assertEquals(false, storedGoogle()?.enabled)
        }

    @Test
    fun `a refused enable from the provider page shows the error`() =
        adminTest { client ->
            seedGoogleWithoutSecret()

            val response = client.post(toggle) { append("enabled", "true") }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertContains(response.bodyAsText(), "A client secret is required.")
            assertEquals(false, storedGoogle()?.enabled)
        }

    @Test
    fun `turning off the last way to sign in is refused with the reason`() =
        adminTest { client ->
            turnOffEveryBuiltInMethod()
            idpRepo.seed(workspaceId, "google")

            val response =
                client.post(toggle) {
                    append("enabled", "false")
                    append("from", "sign-in-methods")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertContains(response.bodyAsText(), lastMethod)
            assertEquals(true, storedGoogle()?.enabled)
        }

    @Test
    fun `deleting the last way to sign in is refused with the reason`() =
        adminTest { client ->
            turnOffEveryBuiltInMethod()
            idpRepo.seed(workspaceId, "google")

            val response = client.post("$ws/settings/identity-providers/google/delete") {}

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertContains(response.bodyAsText(), lastMethod)
            assertNotNull(storedGoogle())
        }

    @Test
    fun `turning off a provider while a built-in method is on still saves`() =
        adminTest { client ->
            idpRepo.seed(workspaceId, "google")

            val response =
                client.post(toggle) {
                    append("enabled", "false")
                    append("from", "sign-in-methods")
                }

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals(
                "$ws/authentication/sign-in-methods?providerSaved=true#providers",
                response.headers["Location"],
            )
            assertEquals(false, storedGoogle()?.enabled)
        }
}
