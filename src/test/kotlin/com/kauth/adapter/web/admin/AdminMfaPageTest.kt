package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.MfaEnrollment
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebAuthnCredential
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Authentication → MFA and passkeys: the policy in its own form, and who has which second factor. */
class AdminMfaPageTest : AuthenticationPageTestSupport() {
    private val page get() = "$ws/authentication/mfa"

    @Test
    fun `the page renders the policy form with the stored policy checked`() =
        adminTest { client ->
            tenantRepo.update(
                stored().copy(securityConfig = stored().securityConfig.copy(mfaPolicy = "required_admins")),
            )

            val html = client.get(page).bodyAsText()

            assertEquals(setOf("mfaPolicy"), formFieldNames(html, MFA_POLICY_FORM_ID))
            assertTrue(Regex("""<form[^>]*id="$MFA_POLICY_FORM_ID"[^>]*data-dirty-form""").containsMatchIn(html))
            assertTrue(inputTag(html, "mfaPolicy", "required_admins").contains("checked"))
            assertFalse(inputTag(html, "mfaPolicy", "required").contains("checked"))
            assertContains(html, "content-inner--wide")
            assertContains(
                html,
                """<a href="$ws/authentication/sign-in-methods" class="breadcrumb__link">Authentication</a>""",
            )
            assertContains(html, """class="sidebar__item sidebar__item--active"><span>MFA and passkeys</span>""")
        }

    @Test
    fun `the page carries both enrollment links and who has which second factor`() =
        adminTest { client ->
            userRepo.add(user(10, workspaceId, "alice"))
            userRepo.add(user(11, workspaceId, "bob"))
            userRepo.add(user(12, workspaceId, "carol"))
            mfaRepo.saveEnrollment(
                MfaEnrollment(userId = UserId(10), tenantId = workspaceId, secret = "s", verified = true),
            )
            passkeyRepo.save(passkey(UserId(11)))

            val html = client.get(page).bodyAsText()

            assertContains(html, "https://id.example.test/t/acme/account/mfa/enroll")
            assertContains(html, "https://id.example.test/t/acme/account/passkeys")
            assertEquals(listOf("Set up", "Not set up"), factorCells(html, "alice"))
            assertEquals(listOf("Not set up", "Set up"), factorCells(html, "bob"))
            assertEquals(listOf("Not set up", "Not set up"), factorCells(html, "carol"))
            assertTrue(html.indexOf(">Carol<") < html.indexOf(">Alice<"), "those without a second factor come first")
        }

    @Test
    fun `with passkey sign-in off the page says so and offers no passkey link`() =
        adminTest { client ->
            tenantRepo.update(stored().copy(passkeysEnabled = false))

            val html = client.get(page).bodyAsText()

            assertContains(html, EnglishStrings.MFA_PASSKEYS_OFF_TITLE)
            assertContains(html, """href="$ws/authentication/sign-in-methods" class="notice__link"""")
            assertFalse(html.contains("/account/passkeys"))
        }

    @Test
    fun `a save changes only the MFA policy and records it`() =
        adminTest { client ->
            val before = seedEverythingOn()

            val response = client.post(page) { append("mfaPolicy", "optional") }

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("$page?saved=true", response.headers["Location"])
            assertEquals(before.copy(securityConfig = before.securityConfig.copy(mfaPolicy = "optional")), stored())
            assertEquals(1, auditLogPort.countOf(AuditEventType.ADMIN_TENANT_UPDATED))
        }

    @Test
    fun `an unknown policy is refused on the same page and changes nothing`() =
        adminTest { client ->
            val before = seedEverythingOn()

            val response = client.post(page) { append("mfaPolicy", "sometimes") }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val html = response.bodyAsText()
            assertContains(html, "MFA policy must be")
            assertContains(html, """id="$MFA_POLICY_FORM_ID"""")
            assertEquals(before, stored())
        }

    @Test
    fun `the page reads Saved straight after a save`() =
        adminTest { client ->
            assertContains(
                client.get(page).bodyAsText(),
                """data-save-status="$MFA_POLICY_FORM_ID" data-state="clean"""",
            )
            assertContains(
                client.get("$page?saved=true").bodyAsText(),
                """data-save-status="$MFA_POLICY_FORM_ID" data-state="saved"""",
            )
        }

    /** The authenticator and passkey cells of the user's row, in that order. */
    private fun factorCells(
        html: String,
        username: String,
    ): List<String> {
        val row = html.substringAfter("<div class=\"data-table__meta\">$username</div>").substringBefore("</tr>")
        return Regex(
            """class="badge badge--(?:active|inactive)">([^<]+)<""",
        ).findAll(row).map { it.groupValues[1] }.toList()
    }

    private fun passkey(userId: UserId) =
        WebAuthnCredential(
            userId = userId,
            tenantId = workspaceId,
            credentialId = "cred-${userId.value}",
            publicKeyCose = byteArrayOf(1),
            signCounter = 0,
            aaguid = null,
            transports = emptyList(),
            name = "Laptop",
            backupEligible = false,
            backupState = false,
            createdAt = Instant.now(),
            lastUsedAt = null,
        )
}
