package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/** Refresh must outlive access: enforced on a lifetime change everywhere, and on every General save. */
class AdminLifetimeOrderTest : AuthenticationPageTestSupport() {
    private fun storeEqualLifetimes() {
        tenantRepo.update(stored().copy(tokenExpirySeconds = 3600, refreshTokenExpirySeconds = 3600))
    }

    private fun errorSlot(
        html: String,
        name: String,
    ): String = Regex("""<p[^>]*data-error-for="$name"[^>]*>[^<]*</p>""").find(html)?.value ?: error("no slot $name")

    @Test
    fun `a workspace stored with equal lifetimes still saves its other pages`() =
        adminTest { client ->
            storeEqualLifetimes()

            val signUp = client.post("$ws/authentication/sign-up") { append("nameFormat", "FULL_NAME") }
            val passwords =
                client.post("$ws/authentication/passwords") { append("passwordPolicyMinLength", "12") }
            val methods =
                client.post("$ws/authentication/sign-in-methods") {
                    append("loginIdentifierMode", "EITHER")
                    append("signInFlow", "IDENTIFIER_FIRST")
                    append("enabled_password", "on")
                }
            val mfa = client.post("$ws/authentication/mfa") { append("mfaPolicy", "required") }
            val limit = client.post("$ws/sessions/limit") { append("maxConcurrentSessions", "3") }

            listOf(signUp, passwords, methods, mfa, limit).forEach {
                assertEquals(HttpStatusCode.Found, it.status, it.bodyAsText().take(200))
            }
            assertEquals(12, stored().securityConfig.passwordMinLength)
            assertEquals("required", stored().securityConfig.mfaPolicy)
            assertEquals(3, stored().maxConcurrentSessions)
            assertEquals(3600, stored().refreshTokenExpirySeconds)
        }

    @Test
    fun `General refuses stored equal lifetimes even when unchanged, with the inline message`() =
        adminTest { client ->
            storeEqualLifetimes()
            val before = stored()

            val response =
                client.post("$ws/settings") {
                    append("displayName", "Acme Renamed")
                    append("tokenExpirySeconds", "3600")
                    append("refreshTokenExpirySeconds", "3600")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val html = response.bodyAsText()
            assertContains(html, EnglishStrings.GENERAL_LIFETIME_ORDER_REFUSED)
            val slot = errorSlot(html, "refreshTokenExpirySeconds")
            assertContains(slot, EnglishStrings.GENERAL_LIFETIME_ORDER)
            assertEquals(false, slot.contains(" hidden"))
            assertContains(errorSlot(html, "tokenExpirySeconds"), " hidden")
            assertEquals(before, stored())
        }

    @Test
    fun `General refuses a stored refresh under the floor even when unchanged`() =
        adminTest { client ->
            tenantRepo.update(stored().copy(tokenExpirySeconds = 3600, refreshTokenExpirySeconds = 30))
            val before = stored()

            val response =
                client.post("$ws/settings") {
                    append("displayName", "Acme Renamed")
                    append("tokenExpirySeconds", "3600")
                    append("refreshTokenExpirySeconds", "30")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertContains(
                errorSlot(response.bodyAsText(), "refreshTokenExpirySeconds"),
                EnglishStrings.GENERAL_LIFETIME_MIN,
            )
            assertEquals(before, stored())
        }

    @Test
    fun `changing either lifetime to equal is refused on General`() =
        adminTest { client ->
            val before = stored()

            val access =
                client.post("$ws/settings") {
                    append("displayName", "Acme Corp")
                    append("tokenExpirySeconds", before.refreshTokenExpirySeconds.toString())
                    append("refreshTokenExpirySeconds", before.refreshTokenExpirySeconds.toString())
                }
            val refresh =
                client.post("$ws/settings") {
                    append("displayName", "Acme Corp")
                    append("tokenExpirySeconds", before.tokenExpirySeconds.toString())
                    append("refreshTokenExpirySeconds", before.tokenExpirySeconds.toString())
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, access.status)
            assertEquals(HttpStatusCode.UnprocessableEntity, refresh.status)
            assertEquals(before, stored())
        }

    @Test
    fun `an access lifetime under the floor shows its inline message without JavaScript`() =
        adminTest { client ->
            val response =
                client.post("$ws/settings") {
                    append("displayName", "Acme Corp")
                    append("tokenExpirySeconds", "30")
                    append("refreshTokenExpirySeconds", "7200")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val html = response.bodyAsText()
            val slot = errorSlot(html, "tokenExpirySeconds")
            assertContains(slot, EnglishStrings.GENERAL_LIFETIME_MIN)
            assertEquals(false, slot.contains(" hidden"))
            assertContains(errorSlot(html, "refreshTokenExpirySeconds"), " hidden")
        }
}
