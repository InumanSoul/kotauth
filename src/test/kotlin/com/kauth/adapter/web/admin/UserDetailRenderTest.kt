package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.ProviderKey
import com.kauth.domain.model.SocialAccount
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebAuthnCredential
import kotlinx.html.HTML
import kotlinx.html.html
import kotlinx.html.stream.createHTML
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The user page's sign-in section and the states the routes can't easily reach. */
class UserDetailRenderTest {
    private fun render(page: HTML.() -> Unit): String = createHTML().html { page() }

    private val workspace = Tenant(id = TenantId(1), slug = "acme", displayName = "Acme Corp", issuerUrl = null)
    private val user =
        User(
            id = UserId(7),
            tenantId = workspace.id,
            username = "ada",
            email = "ada@acme.example",
            fullName = "Ada Lovelace",
            passwordHash = User.SENTINEL_PASSWORD_HASH,
            emailVerified = true,
            mfaEnabled = true,
        )

    private fun page(
        signIn: UserSignIn = UserSignIn(),
        notices: UserDetailNotices = UserDetailNotices(),
    ) = render(
        userDetailPageView(
            UserDetailPage(workspace, user, emptyList(), "admin", signIn = signIn, notices = notices),
        ),
    )

    @Test
    fun `passkeys and linked accounts each keep their own remove, and the last way in warns`() {
        val passkey =
            WebAuthnCredential(
                id = 41,
                userId = user.id!!,
                tenantId = workspace.id,
                credentialId = "c",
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
        val google =
            SocialAccount(
                userId = user.id!!,
                tenantId = workspace.id,
                provider = ProviderKey.of("google")!!,
                providerUserId = "g-1",
                providerEmail = "ada@gmail.example",
                providerName = null,
            )
        val html =
            page(
                UserSignIn(
                    passkeys = listOf(passkey),
                    linkedIdentities = listOf(google),
                    onlyWayIn = setOf(google.provider),
                    canUnlink = true,
                ),
            )
        val signIn = html.substringAfter("id=\"sign-in\"")

        assertContains(signIn, EnglishStrings.USER_PASSWORD_NOT_SET)
        assertContains(signIn, EnglishStrings.USER_AUTHENTICATOR_ENROLLED)
        assertContains(signIn, "/users/7/mfa/reset")
        assertContains(signIn, EnglishStrings.USER_PASSKEY_COUNT_ONE)
        assertContains(signIn, "/users/7/passkeys/reset-all")
        assertContains(signIn, "/users/7/passkeys/41/revoke")
        val unlink = signIn.substringAfter("/users/7/identities/google/unlink").substringBefore("</form>")
        assertContains(unlink, "only way to sign in")
        val account = signIn.substringAfter("Google").substringBefore("/identities/google/unlink")
        assertContains(account, "ada@gmail.example")
        assertContains(account, "g-1")
        assertContains(account, EnglishStrings.USER_LINKED_ACCOUNT_LINKED)
        assertContains(signIn, EnglishStrings.LINKED_IDENTITIES_HINT)
        assertContains(html.substringAfter("id=\"profile-section\""), EnglishStrings.USER_EMAIL_VERIFIED)
    }

    @Test
    fun `a refused role change opens Manage with the reason`() {
        val html = page(notices = UserDetailNotices(accessError = "Roles must belong to this workspace."))
        val details = html.substringAfter("id=\"roles\"").substringBefore("</summary>")

        assertContains(details, "open")
        assertContains(html.substringAfter("id=\"roles\""), "Roles must belong to this workspace.")
        assertFalse(page().substringAfter("id=\"roles\"").substringBefore("</summary>").contains("open=\"\""))
    }

    @Test
    fun `the temporary password link and the created notice show only when the page is given them`() {
        val html =
            page(
                notices =
                    UserDetailNotices(
                        created = UserCreated.PASSWORD,
                        tempPasswordLink = "https://id.acme.example/t/acme/change-password?token=abc",
                    ),
            )

        assertContains(html, EnglishStrings.USER_CREATED)
        assertContains(html, EnglishStrings.USER_TEMP_LINK_TITLE)
        assertContains(html, "data-copy=\"https://id.acme.example/t/acme/change-password?token=abc\"")
        assertTrue(
            !page().contains(EnglishStrings.USER_CREATED) && !page().contains(EnglishStrings.USER_TEMP_LINK_TITLE),
        )
    }

    @Test
    fun `the manage toggle names what it manages to a screen reader`() {
        val toggle = page().substringAfter("user-access__toggle").substringBefore("</summary>")

        assertContains(
            toggle,
            "${EnglishStrings.USER_ACCESS_MANAGE}<span class=\"sr-only\">${EnglishStrings.USER_ACCESS_MANAGE_HIDDEN}</span>",
        )
        assertContains(toggle, EnglishStrings.USER_ACCESS_DONE)
    }
}
