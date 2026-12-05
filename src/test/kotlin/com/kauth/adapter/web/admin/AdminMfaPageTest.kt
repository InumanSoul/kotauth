package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.MfaEnrollment
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleScope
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
                MfaEnrollment(
                    userId = UserId(10),
                    tenantId = workspaceId,
                    secret = "s",
                    verified = true,
                    verifiedAt = Instant.parse("2026-12-03T10:00:00Z"),
                ),
            )
            passkeyRepo.save(passkey(UserId(11), "one"))
            passkeyRepo.save(passkey(UserId(11), "two"))
            passkeyRepo.save(passkey(UserId(12), "three"))

            val html = client.get(page).bodyAsText()

            assertContains(html, "https://id.example.test/t/acme/account/mfa/enroll")
            assertContains(html, "https://id.example.test/t/acme/account/passkeys")
            assertEquals(listOf("Enrolled Dec 3, 2026", "None"), factorCells(html, "alice"))
            assertEquals(listOf("Not set up", "2 passkeys"), factorCells(html, "bob"))
            assertEquals(listOf("Not set up", "1 passkey"), factorCells(html, "carol"))
            assertFalse(html.contains("data-table__chevron"), "a row is one link, with no chevron")
        }

    @Test
    fun `copy buttons read Copy and say Copied once used`() =
        adminTest { client ->
            val html = client.get(page).bodyAsText()

            val button = Regex("""<button[^>]*data-copy="[^"]*/account/mfa/enroll"[^>]*>[^<]*<""").find(html)!!.value
            assertContains(button, """data-copied-label="Copied"""")
            assertTrue(button.endsWith(">Copy<"))
        }

    @Test
    fun `the filter shows those without a second factor, or those protected`() =
        adminTest { client ->
            userRepo.add(user(10, workspaceId, "alice"))
            userRepo.add(user(11, workspaceId, "bob"))
            mfaRepo.saveEnrollment(
                MfaEnrollment(userId = UserId(10), tenantId = workspaceId, secret = "s", verified = true),
            )

            val none = client.get("$page?f=none").bodyAsText()
            val protected = client.get("$page?f=protected").bodyAsText()
            val all = client.get(page).bodyAsText()

            assertEquals(listOf("bob"), rowUsernames(none))
            assertEquals(listOf("alice"), rowUsernames(protected))
            assertEquals(listOf("bob", "alice"), rowUsernames(all), "those without a second factor come first")
            assertContains(none, """href="$page?f=none" class="segmented__item" aria-current="true"""")
            assertContains(all, """href="$page" class="segmented__item" aria-current="true"""")
            assertEquals(rowUsernames(all), rowUsernames(client.get("$page?f=bogus").bodyAsText()))
        }

    @Test
    fun `a filter that matches nobody says so in one line`() =
        adminTest { client ->
            userRepo.add(user(10, workspaceId, "alice"))

            val html = client.get("$page?f=protected").bodyAsText()

            assertContains(html, """<p class="empty-line">${EnglishStrings.MFA_EMPTY_FILTER_LINE}</p>""")
            assertFalse(html.contains("<tbody>"))
        }

    @Test
    fun `with passkeys off a passkey alone does not count as protected`() =
        adminTest { client ->
            tenantRepo.update(stored().copy(passkeysEnabled = false))
            userRepo.add(user(10, workspaceId, "alice"))
            passkeyRepo.save(passkey(UserId(10), "one"))

            assertEquals(listOf("alice"), rowUsernames(client.get("$page?f=none").bodyAsText()))
        }

    @Test
    fun `the impact line carries every policy's count and shows only for a stricter policy`() =
        adminTest { client ->
            userRepo.add(user(10, workspaceId, "alice"))
            userRepo.add(user(11, workspaceId, "bob"))
            userRepo.add(user(12, workspaceId, "carol").copy(enabled = false))
            val admin = roleRepo.add(Role(tenantId = workspaceId, name = "admin", scope = RoleScope.TENANT))
            roleRepo.assignRoleToUser(UserId(10), admin.id!!)

            val line = impactLine(client.get(page).bodyAsText())

            assertContains(line, """data-stored="optional"""")
            assertContains(line, """data-policies="optional required_admins required"""")
            assertContains(line, """data-counts="0 1 2"""")
            assertContains(line, """data-many="${EnglishStrings.MFA_IMPACT_MANY}"""")
            assertContains(line, " hidden")
        }

    @Test
    fun `a refused stricter policy keeps the impact line showing its count`() =
        adminTest { client ->
            userRepo.add(user(10, workspaceId, "alice"))
            userRepo.add(user(11, workspaceId, "bob"))
            // Stored under the 60-second floor, so its next save of any page is refused.
            tenantRepo.update(stored().copy(tokenExpirySeconds = 30))

            val response = client.post(page) { append("mfaPolicy", "required") }
            val html = response.bodyAsText()

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val line = impactLine(html)
            assertFalse(line.contains(" hidden"))
            assertContains(line, ">2 users will be asked to set up a second factor at next sign-in.<")
        }

    @Test
    fun `the page asks for second factors once for the workspace, not once per user`() =
        adminTest { client ->
            (10..30).forEach { userRepo.add(user(it, workspaceId, "user$it")) }

            client.get(page)

            assertEquals(1, overviewQuery.countsCalls)
            assertEquals(1, overviewQuery.pageCalls)
            assertEquals(0, mfaRepo.findEnrollmentByUserIdCalls)
            assertEquals(0, passkeyRepo.findByUserIdCalls)
        }

    @Test
    fun `the page shows 50 users and a next link`() =
        adminTest { client ->
            (10..60).forEach { userRepo.add(user(it, workspaceId, "user$it")) }

            val first = client.get(page).bodyAsText()
            val second = client.get("$page?page=2").bodyAsText()

            assertEquals(50, rowUsernames(first).size)
            assertContains(first, """href="$page?page=2"""")
            assertContains(first, "Page 1 of 2")
            assertEquals(listOf("user60"), rowUsernames(second))
            assertContains(second, """href="$page?page=1"""")
            assertEquals(rowUsernames(second), rowUsernames(client.get("$page?page=9").bodyAsText()))
        }

    @Test
    fun `a page number below 1 or not a number shows the first page`() =
        adminTest { client ->
            (10..60).forEach { userRepo.add(user(it, workspaceId, "user$it")) }
            val first = rowUsernames(client.get(page).bodyAsText())

            listOf("-1", "abc").forEach { asked ->
                val html = client.get("$page?page=$asked").bodyAsText()
                assertEquals(first, rowUsernames(html), "page=$asked")
                assertContains(html, "Page 1 of 2")
            }
        }

    @Test
    fun `the pager keeps the filter`() =
        adminTest { client ->
            (10..61).forEach { userRepo.add(user(it, workspaceId, "user$it")) }
            mfaRepo.saveEnrollment(
                MfaEnrollment(userId = UserId(10), tenantId = workspaceId, secret = "s", verified = true),
            )

            val none = client.get("$page?f=none").bodyAsText()
            val protected = client.get("$page?f=protected").bodyAsText()

            assertEquals(50, rowUsernames(none).size)
            assertContains(none, """href="$page?f=none&amp;page=2"""")
            assertEquals(listOf("user61"), rowUsernames(client.get("$page?f=none&page=2").bodyAsText()))
            assertEquals(listOf("user10"), rowUsernames(protected))
            assertFalse(protected.contains("page=2"), "one page needs no pager")
        }

    @Test
    fun `with passkeys off the notice counts enabled users whose only factor is a passkey`() =
        adminTest { client ->
            tenantRepo.update(stored().copy(passkeysEnabled = false))
            userRepo.add(user(10, workspaceId, "alice"))
            userRepo.add(user(11, workspaceId, "bob"))
            userRepo.add(user(12, workspaceId, "carol").copy(enabled = false))
            userRepo.add(user(13, workspaceId, "dave"))
            (10..13).forEach { passkeyRepo.save(passkey(UserId(it), "key")) }
            mfaRepo.saveEnrollment(
                MfaEnrollment(userId = UserId(13), tenantId = workspaceId, secret = "s", verified = true),
            )

            val html = client.get(page).bodyAsText()

            val count = EnglishStrings.MFA_PASSKEYS_ONLY_MANY.replace("{count}", "2")
            assertContains(html, """<span class="notice__desc">$count ${EnglishStrings.MFA_PASSKEYS_OFF_DESC}</span>""")
            assertEquals(1, Regex(EnglishStrings.MFA_PASSKEYS_OFF_TITLE).findAll(html).count(), "one notice")
        }

    @Test
    fun `with passkeys off and nobody holding only a passkey the notice has no count`() =
        adminTest { client ->
            tenantRepo.update(stored().copy(passkeysEnabled = false))
            userRepo.add(user(10, workspaceId, "alice").copy(enabled = false))
            passkeyRepo.save(passkey(UserId(10), "key"))

            val html = client.get(page).bodyAsText()

            assertContains(html, EnglishStrings.MFA_PASSKEYS_OFF_DESC)
            assertFalse(html.contains("only a passkey"))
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
            val change = auditLogPort.events.single { it.eventType == AuditEventType.ADMIN_SECURITY_CONFIG_UPDATED }
            assertEquals(
                mapOf(
                    "adminUserId" to "1",
                    "adminUsername" to "admin",
                    "field" to "mfaPolicy",
                    "from" to before.mfaPolicy,
                    "to" to "optional",
                ),
                change.details,
            )
        }

    @Test
    fun `saving the policy it already has records no security change`() =
        adminTest { client ->
            client.post(page) { append("mfaPolicy", stored().mfaPolicy) }

            assertEquals(0, auditLogPort.countOf(AuditEventType.ADMIN_SECURITY_CONFIG_UPDATED))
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
            assertEquals(0, auditLogPort.countOf(AuditEventType.ADMIN_SECURITY_CONFIG_UPDATED))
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

    /** The authenticator and passkey cells of the user's row, as text, in that order. */
    private fun factorCells(
        html: String,
        username: String,
    ): List<String> {
        val row =
            html
                .substringAfter(
                    """<span class="data-table__meta data-table__sub">$username</span>""",
                ).substringBefore("</tr>")
        return Regex("""<td>(.*?)</td>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(row)
            .drop(1)
            .map { it.groupValues[1].replace(Regex("<[^>]+>"), "").trim() }
            .toList()
    }

    private fun rowUsernames(html: String): List<String> =
        Regex("""<span class="data-table__meta data-table__sub">([^<]+)</span>""")
            .findAll(html)
            .map { it.groupValues[1] }
            .toList()

    private fun impactLine(html: String): String = Regex("""<p class="mfa-impact"[^>]*>[^<]*<""").find(html)!!.value

    private fun passkey(
        userId: UserId,
        name: String,
    ) = WebAuthnCredential(
        userId = userId,
        tenantId = workspaceId,
        credentialId = "cred-${userId.value}-$name",
        publicKeyCose = byteArrayOf(1),
        signCounter = 0,
        aaguid = null,
        transports = emptyList(),
        name = name,
        backupEligible = false,
        backupState = false,
        createdAt = Instant.now(),
        lastUsedAt = null,
    )
}
