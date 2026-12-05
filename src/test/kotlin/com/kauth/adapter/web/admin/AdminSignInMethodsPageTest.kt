package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.SignInFlow
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebAuthnCredential
import com.kauth.domain.service.AdminError
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Authentication → Sign-in methods: one form for the identifier, the flow, the methods and the two
 * email-method settings, saved without touching any other page's fields and without a partial save.
 */
class AdminSignInMethodsPageTest : AuthenticationPageTestSupport() {
    private val page get() = "$ws/authentication/sign-in-methods"

    @Test
    fun `the page renders its own fields in one tracked form and the providers outside it`() =
        adminTest { client ->
            val html = client.get(page).bodyAsText()

            assertEquals(SIGN_IN_METHODS_FIELDS, formFieldNames(html, SIGN_IN_METHODS_FORM_ID))
            assertContains(html, "content-inner--form")
            assertTrue(Regex("""<form[^>]*id="$SIGN_IN_METHODS_FORM_ID"[^>]*data-dirty-form""").containsMatchIn(html))
            assertContains(html, """<a href="$page" class="breadcrumb__link">Authentication</a>""")
            val formEnd = html.indexOf("</form>", html.indexOf("id=\"$SIGN_IN_METHODS_FORM_ID\""))
            assertTrue(html.indexOf("id=\"providers\"") > formEnd, "providers save on their own, outside the form")
            assertContains(html, """class="sidebar__item sidebar__item--active"><span>Sign-in methods</span>""")
        }

    @Test
    fun `the methods card counts what is on and carries what the all-off hold needs`() =
        adminTest { client ->
            seedEverythingOn()
            idpRepo.seed(workspaceId, provider = "google")
            idpRepo.seed(workspaceId, provider = "oriana", enabled = false)

            val html = client.get(page).bodyAsText()

            assertContains(html, """data-providers-on="1"""")
            assertContains(html, """data-message="${EnglishStrings.SIGN_IN_METHODS_NONE_ON}"""")
            assertContains(html, """data-method-count="">4 of 4 on</span>""")
            assertContains(html, """data-method-total="4"""")
            assertContains(html, EnglishStrings.SIGN_IN_METHODS_HINT)
            assertContains(html, "data-provider-held")
            assertTrue(inputTag(html, "enabled_password").contains("data-method-switch"))
        }

    @Test
    fun `the total counts every method row, including one that needs SMTP`() =
        adminTest { client ->
            tenantRepo.update(stored().copy(smtpEnabled = false))

            val html = client.get(page).bodyAsText()

            val rows = Regex("""data-method-key="""").findAll(html).count()
            assertContains(html, """data-method-total="$rows"""")
            assertContains(html, "of $rows on")
        }

    @Test
    fun `the providers card has an add menu and its footer, and no tile grid`() =
        adminTest { client ->
            idpRepo.seed(workspaceId, provider = "google")

            val html = client.get(page).bodyAsText()
            val providers = html.substringAfter("id=\"providers\"")

            assertContains(providers, "details class=\"menu\"")
            assertContains(providers, """href="$ws/settings/identity-providers/github"""")
            assertContains(providers, """href="$ws/settings/identity-providers/new"""")
            val menu =
                providers
                    .substringAfter(
                        ">${EnglishStrings.SIGN_IN_METHODS_ADD_PROVIDER}<",
                    ).substringBefore("</details>")
            assertFalse(
                menu.contains("identity-providers/google\""),
                "a configured built-in is in the list, not the menu",
            )
            assertContains(providers, EnglishStrings.SIGN_IN_METHODS_PROVIDERS_FOOTER)
            assertFalse(html.contains("provider-tile"))
        }

    @Test
    fun `the switches post true and a checked one is read as on`() =
        adminTest { client ->
            seedEverythingOn()

            val response =
                client.post(page) {
                    append("enabled_password", "true")
                    append("enabled_passkey", "true")
                }

            assertEquals(HttpStatusCode.Found, response.status)
            assertTrue(stored().securityConfig.passwordLoginEnabled)
            assertTrue(stored().passkeysEnabled)
            assertFalse(stored().securityConfig.magicLinkEnabled)
        }

    @Test
    fun `a provider that is switched off does not count as a way to sign in`() =
        adminTest { client ->
            idpRepo.seed(workspaceId, provider = "oriana", enabled = false)
            val before = seedEverythingOn()

            val response = client.post(page) { append("loginIdentifierMode", "USERNAME") }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertContains(response.bodyAsText(), AdminError.NoMethodsEnabled.message)
            assertEquals(before, stored())
            assertEquals(0, auditLogPort.countOf(AuditEventType.ADMIN_TENANT_UPDATED))
        }

    @Test
    fun `the stored identifier and flow are checked`() =
        adminTest { client ->
            seedEverythingOn()

            val html = client.get(page).bodyAsText()

            assertTrue(inputTag(html, "loginIdentifierMode", "EMAIL").contains("checked"))
            assertTrue(inputTag(html, "signInFlow", "SINGLE_PAGE").contains("checked"))
            assertContains(inputTag(html, "magicLinkTokenTtlMinutes"), """value="30"""")
            assertContains(inputTag(html, "emailOtpLockoutThreshold"), """value="9"""")
        }

    @Test
    fun `a save changes only the sign-in methods fields`() =
        adminTest { client ->
            val before = seedEverythingOn()

            val response =
                client.post(page) {
                    append("loginIdentifierMode", "EITHER")
                    append("signInFlow", "IDENTIFIER_FIRST")
                    append("enabled_password", "on")
                    append("enabled_passkey", "on")
                    append("magicLinkTokenTtlMinutes", "45")
                    append("emailOtpLockoutThreshold", "7")
                }

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("$page?saved=true", response.headers["Location"])
            assertEquals(
                before.copy(
                    securityConfig =
                        before.securityConfig.copy(
                            loginIdentifierMode = LoginIdentifierMode.EITHER,
                            signInFlow = SignInFlow.IDENTIFIER_FIRST,
                            magicLinkEnabled = false,
                            emailOtpLoginEnabled = false,
                            magicLinkTokenTtlMinutes = 45,
                            emailOtpLockoutThreshold = 7,
                        ),
                ),
                stored(),
            )
            assertEquals(1, auditLogPort.countOf(AuditEventType.ADMIN_TENANT_UPDATED))
            assertEquals(
                "admin",
                auditLogPort.events
                    .single {
                        it.eventType == AuditEventType.ADMIN_TENANT_UPDATED
                    }.details["adminUsername"],
            )
        }

    @Test
    fun `turning every method off is refused with the reason and saves nothing at all`() =
        adminTest { client ->
            val before = seedEverythingOn()

            val response =
                client.post(page) {
                    append("loginIdentifierMode", "USERNAME")
                    append("signInFlow", "IDENTIFIER_FIRST")
                    append("magicLinkTokenTtlMinutes", "45")
                    append("emailOtpLockoutThreshold", "7")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val html = response.bodyAsText()
            assertContains(html, AdminError.NoMethodsEnabled.message)
            assertContains(html, """id="$SIGN_IN_METHODS_FORM_ID"""")
            val identifier = inputTag(html, "loginIdentifierMode", "USERNAME")
            assertTrue(identifier.contains("checked"), "the entered choice stays")
            assertFalse(inputTag(html, "enabled_password").contains("checked"), "the entered switches stay off")
            assertContains(inputTag(html, "magicLinkTokenTtlMinutes"), """value="45"""")
            assertEquals(before, stored(), "nothing is written: not the methods, identifier, flow or numbers")
            assertEquals(0, auditLogPort.countOf(AuditEventType.ADMIN_TENANT_UPDATED))
        }

    @Test
    fun `turning passwords off without SMTP is refused with the reason`() =
        adminTest { client ->
            tenantRepo.update(stored().copy(smtpEnabled = false))
            val before = stored()

            val response =
                client.post(page) {
                    append("loginIdentifierMode", "EITHER")
                    append("enabled_passkey", "on")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertContains(response.bodyAsText(), AdminError.SmtpRequired.message)
            assertEquals(before, stored())
        }

    @Test
    fun `an unknown identifier is refused before the methods are written`() =
        adminTest { client ->
            val before = seedEverythingOn()

            val response =
                client.post(page) {
                    append("loginIdentifierMode", "PHONE")
                    append("enabled_passkey", "on")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertContains(response.bodyAsText(), EnglishStrings.SECURITY_POLICY_INVALID_LOGIN_IDENTIFIER_MODE)
            assertEquals(before, stored(), "the password switch was not turned off")
        }

    @Test
    fun `a link expiry or code lockout out of range is refused with what was entered`() =
        adminTest { client ->
            val before = seedEverythingOn()

            val ttl =
                client.post(page) {
                    append("enabled_password", "on")
                    append("magicLinkTokenTtlMinutes", "0")
                }
            assertEquals(HttpStatusCode.UnprocessableEntity, ttl.status)
            val ttlHtml = ttl.bodyAsText()
            assertContains(ttlHtml, "Link expiry must be between 1 and 1440 minutes.")
            assertContains(inputTag(ttlHtml, "magicLinkTokenTtlMinutes"), """value="0"""")

            val lockout =
                client.post(page) {
                    append("enabled_password", "on")
                    append("emailOtpLockoutThreshold", "51")
                }
            assertEquals(HttpStatusCode.UnprocessableEntity, lockout.status)
            assertContains(lockout.bodyAsText(), "Lock after failed codes must be between 0 and 50.")
            assertEquals(before, stored())
        }

    @Test
    fun `a provider that is switched on is enough to turn every built-in method off`() =
        adminTest { client ->
            idpRepo.seed(workspaceId, provider = "google")
            val before = seedEverythingOn()

            val response = client.post(page) { append("loginIdentifierMode", "USERNAME") }

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals(
                before.copy(
                    passkeysEnabled = false,
                    securityConfig =
                        before.securityConfig.copy(
                            loginIdentifierMode = LoginIdentifierMode.USERNAME,
                            passwordLoginEnabled = false,
                            magicLinkEnabled = false,
                            emailOtpLoginEnabled = false,
                        ),
                ),
                stored(),
            )
            assertEquals(1, auditLogPort.countOf(AuditEventType.ADMIN_TENANT_UPDATED))
            val security = auditLogPort.events.single { it.eventType == AuditEventType.ADMIN_SECURITY_CONFIG_UPDATED }
            assertEquals("passwordLoginEnabled", security.details["field"])
            assertEquals("admin", security.details["adminUsername"])
        }

    @Test
    fun `a workspace that signs in only through a provider can still save its other pages`() =
        adminTest { client ->
            idpRepo.seed(workspaceId, provider = "google")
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

            val general =
                client.post("$ws/settings") {
                    append("displayName", "Acme Renamed")
                    append("tokenExpirySeconds", "600")
                    append("refreshTokenExpirySeconds", "7200")
                }
            val signUp = client.post("$ws/authentication/sign-up") { append("nameFormat", "FULL_NAME") }
            val passwords =
                client.post("$ws/authentication/passwords") { append("passwordPolicyMinLength", "12") }

            assertEquals(HttpStatusCode.Found, general.status)
            assertEquals(HttpStatusCode.Found, signUp.status)
            assertEquals(HttpStatusCode.Found, passwords.status)
            assertEquals("Acme Renamed", stored().displayName)
            assertEquals(12, stored().securityConfig.passwordMinLength)
        }

    @Test
    fun `the page reads Saved straight after a save, and names provider saves and deletes`() =
        adminTest { client ->
            val clean = client.get(page).bodyAsText()
            assertContains(clean, """data-save-status="$SIGN_IN_METHODS_FORM_ID" data-state="clean"""")

            val saved = client.get("$page?saved=true").bodyAsText()
            assertContains(saved, """data-save-status="$SIGN_IN_METHODS_FORM_ID" data-state="saved"""")
            assertContains(saved, """data-toast-msg="${EnglishStrings.TOAST_SIGN_IN_METHODS_SAVED}"""")

            assertContains(
                client.get("$page?providerSaved=true").bodyAsText(),
                """data-toast-msg="${EnglishStrings.TOAST_IDP_SAVED}"""",
            )
            assertContains(
                client.get("$page?deleted=true").bodyAsText(),
                """data-toast-msg="${EnglishStrings.TOAST_IDP_DELETED}"""",
            )
        }

    @Test
    fun `a provider page sits under sign-in methods with one crumb to it`() =
        adminTest { client ->
            idpRepo.seed(workspaceId, provider = "google")

            val html = client.get("$ws/settings/identity-providers/google").bodyAsText()

            assertContains(html, """class="sidebar__item sidebar__item--active"><span>Sign-in methods</span>""")
            assertContains(html, """class="rail__item rail__item--active" title="Auth"""")
            assertContains(html, """<a href="$page" class="breadcrumb__link">Sign-in methods</a>""")
            assertEquals(1, Regex("""href="$page" class="breadcrumb__link"""").findAll(html).count())
        }

    private companion object {
        val SIGN_IN_METHODS_FIELDS =
            setOf(
                "loginIdentifierMode",
                "signInFlow",
                "enabled_password",
                "enabled_passkey",
                "enabled_email_otp",
                "enabled_magic_link",
                "magicLinkTokenTtlMinutes",
                "emailOtpLockoutThreshold",
            )
    }

    private fun passkeyOnlyUsers(count: Int) {
        repeat(count) {
            val id = 10 + it
            userRepo.add(user(id, workspaceId, "pk$id"))
            passkeyRepo.save(
                WebAuthnCredential(
                    userId = UserId(id),
                    tenantId = workspaceId,
                    credentialId = "cred-$id",
                    publicKeyCose = ByteArray(4),
                    signCounter = 0,
                    aaguid = null,
                    transports = emptyList(),
                    name = "Phone",
                    backupEligible = true,
                    backupState = true,
                    createdAt = Instant.now(),
                    lastUsedAt = null,
                ),
            )
        }
    }

    private val passkeyOffSentence =
        EnglishStrings.SIGN_IN_METHODS_PASSKEY_OFF_MANY.replace("{count}", "2")

    @Test
    fun `turning passkeys off on a required workspace with passkey-only users asks first and saves nothing`() =
        adminTest { client ->
            val before = seedEverythingOn()
            passkeyOnlyUsers(2)

            val response =
                client.post(page) {
                    append("enabled_password", "true")
                    append("loginIdentifierMode", "USERNAME")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val html = response.bodyAsText()
            assertContains(html, passkeyOffSentence)
            assertContains(html, EnglishStrings.SIGN_IN_METHODS_PASSKEY_OFF_CONFIRM)
            assertTrue(Regex("""<button[^>]*name="confirmPasskeyOff"[^>]*value="true"""").containsMatchIn(html))
            assertTrue(inputTag(html, "loginIdentifierMode", "USERNAME").contains("checked"))
            assertEquals(before, stored())
            assertEquals(0, auditLogPort.countOf(AuditEventType.ADMIN_TENANT_UPDATED))
        }

    @Test
    fun `the passkey row shows the sentence as a note while passkeys are on and users depend on them`() =
        adminTest { client ->
            seedEverythingOn()
            passkeyOnlyUsers(2)

            val html = client.get(page).bodyAsText()

            assertContains(html, passkeyOffSentence)
            assertFalse(html.contains("confirmPasskeyOff"))
        }

    @Test
    fun `the confirmed post saves and records the actor`() =
        adminTest { client ->
            seedEverythingOn()
            passkeyOnlyUsers(2)

            val response =
                client.post(page) {
                    append("enabled_password", "true")
                    append("confirmPasskeyOff", "true")
                }

            assertEquals(HttpStatusCode.Found, response.status)
            assertFalse(stored().passkeysEnabled)
            val event = auditLogPort.events.single { it.eventType == AuditEventType.ADMIN_TENANT_UPDATED }
            assertEquals("1", event.details["adminUserId"])
        }

    @Test
    fun `on optional no confirmation is asked`() =
        adminTest { client ->
            seedEverythingOn()
            tenantRepo.update(stored().copy(securityConfig = stored().securityConfig.copy(mfaPolicy = "optional")))
            passkeyOnlyUsers(2)

            val response = client.post(page) { append("enabled_password", "true") }

            assertEquals(HttpStatusCode.Found, response.status)
            assertFalse(stored().passkeysEnabled)
        }
}
