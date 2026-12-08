package com.kauth.adapter.web.admin

import com.kauth.adapter.web.AppInfo
import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.ViewContext
import com.kauth.adapter.web.auth.passwordHintText
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.BotCheckConfig
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.NameFormat
import com.kauth.domain.model.PortalConfig
import com.kauth.domain.model.PortalLayout
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleScope
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.service.AdminAccountService
import com.kauth.domain.service.AdminUserService
import com.kauth.domain.service.ApplicationManagementService
import com.kauth.domain.service.BotCheckSettingsService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.IdentifierCollisionCheck
import com.kauth.domain.service.RoleGroupService
import com.kauth.domain.service.UserAttributeService
import com.kauth.domain.service.UsernameChangeService
import com.kauth.domain.service.UsernameGenerator
import com.kauth.domain.service.WorkspaceSettingsService
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuditLogRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakeGroupRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordResetTokenRepository
import com.kauth.fakes.FakePortalConfigRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantClaimMapperRepository
import com.kauth.fakes.FakeTenantEmailBrandingRepository
import com.kauth.fakes.FakeTenantKeyRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeThemeRepository
import com.kauth.fakes.FakeUserAttributeRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.infrastructure.CachingClaimMapperService
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.EnglishOnlyTranslation
import com.kauth.infrastructure.KeyProvisioningService
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.ParametersBuilder
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.response.respond
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.sessions.SessionTransportTransformerMessageAuthentication
import io.ktor.server.sessions.Sessions
import io.ktor.server.sessions.cookie
import io.ktor.server.sessions.sessions
import io.ktor.server.sessions.set
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Sign-up, Passwords, Account portal, the session limit and General: each page saves only the
 * fields it renders, so a save on one never changes a setting shown on another.
 */
class AdminSignUpPasswordsTest {
    private val tenantRepo = FakeTenantRepository()
    private val userRepo = FakeUserRepository()
    private val appRepo = FakeApplicationRepository()
    private val sessionRepo = FakeSessionRepository()
    private val roleRepo = FakeRoleRepository()
    private val groupRepo = FakeGroupRepository()
    private val portalConfigRepo = FakePortalConfigRepository()
    private val auditLogPort = FakeAuditLogPort()
    private val hasher = FakePasswordHasher()

    private val ws = "/admin/workspaces/acme"

    @BeforeTest
    fun setup() {
        tenantRepo.clear()
        userRepo.clear()
        roleRepo.clear()
        portalConfigRepo.clear()
        auditLogPort.clear()
        tenantRepo.add(tenant(1, "master", "Master"))
        tenantRepo.add(tenant(2, "acme", "Acme Corp"))
        userRepo.add(
            User(
                id = UserId(1),
                tenantId = TenantId(1),
                username = "admin",
                email = "admin@kotauth.dev",
                fullName = "Admin",
                passwordHash = hasher.hash("admin-pass"),
                enabled = true,
            ),
        )
        val adminRole = roleRepo.add(Role(tenantId = TenantId(1), name = "admin", scope = RoleScope.TENANT))
        roleRepo.assignRoleToUser(UserId(1), adminRole.id!!)
    }

    // ─── Sign-up ────────────────────────────────────────────────────────────

    @Test
    fun `the sign-up page renders its own fields, the bot check among them`() =
        adminTest { client ->
            val html = client.get("$ws/authentication/sign-up").bodyAsText()

            assertEquals(SIGN_UP_FIELDS, formFieldNames(html, SIGN_UP_FORM_ID))
            assertContains(html, "content-inner--form")
            assertFalse(html.contains("bot-check-form"), "the bot check is part of the one form")
            assertContains(
                html,
                """<a href="$ws/authentication/sign-in-methods" class="breadcrumb__link">Authentication</a>""",
            )
            assertTrue(Regex("""<form[^>]*id="$SIGN_UP_FORM_ID"[^>]*data-dirty-form""").containsMatchIn(html))
        }

    @Test
    fun `a sign-up save changes only the sign-up fields`() =
        adminTest { client ->
            val before = seedEverythingOn()

            val response =
                client.post("$ws/authentication/sign-up") {
                    append("nameFormat", "FULL_NAME")
                }

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("$ws/authentication/sign-up?saved=true", response.headers["Location"])
            assertEquals(
                before.copy(
                    registrationEnabled = false,
                    emailVerificationRequired = false,
                    nameFormat = NameFormat.FULL_NAME,
                    securityConfig = before.securityConfig.copy(emailOtpSignupEnabled = false),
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
    fun `a sign-up save turns its switches on and keeps the name format`() =
        adminTest { client ->
            client.post("$ws/authentication/sign-up") {
                append("registrationEnabled", "true")
                append("emailVerificationRequired", "true")
                append("emailOtpSignupEnabled", "true")
                append("nameFormat", "GIVEN_FAMILY")
            }

            val saved = stored()
            assertTrue(saved.registrationEnabled)
            assertTrue(saved.emailVerificationRequired)
            assertTrue(saved.securityConfig.emailOtpSignupEnabled)
            assertEquals(NameFormat.GIVEN_FAMILY, saved.nameFormat)
            val page = client.get("$ws/authentication/sign-up").bodyAsText()
            assertTrue(Regex("value=\"GIVEN_FAMILY\"[^>]*checked").containsMatchIn(page), "the choice shows as saved")
        }

    @Test
    fun `an unknown name format is refused on the sign-up page with what was entered`() =
        adminTest { client ->
            val before = stored()

            val response =
                client.post("$ws/authentication/sign-up") {
                    append("registrationEnabled", "true")
                    append("nameFormat", "MIDDLE_NAMES")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val html = response.bodyAsText()
            assertContains(html, EnglishStrings.ADMIN_NAME_FORMAT_INVALID)
            assertContains(html, """id="$SIGN_UP_FORM_ID"""")
            assertTrue(inputTag(html, "registrationEnabled").contains("checked"), "the entered switch stays on")
            assertEquals(before, stored())
        }

    @Test
    fun `saving with sign-up off keeps the email code sign-up and bot check values the page rendered`() =
        adminTest { client ->
            tenantRepo.update(
                stored().let {
                    it.copy(
                        registrationEnabled = true,
                        securityConfig = it.securityConfig.copy(emailOtpSignupEnabled = true),
                        botCheck =
                            BotCheckConfig(
                                enabled = true,
                                siteKey = "site-1",
                                secretKey = "secret-1",
                                failOpen = true,
                            ),
                    )
                },
            )
            val open = client.get("$ws/authentication/sign-up").bodyAsText()
            assertFalse(
                hiddenSection(open).substringBefore(">").contains("hidden"),
                "visible without JS while sign-up is on",
            )

            // Turning sign-up off in the browser hides the sections; their inputs still post as rendered.
            client.post("$ws/authentication/sign-up") {
                append("nameFormat", "FULL_NAME")
                append("emailOtpSignupEnabled", "true")
                append("botCheckEnabled", "true")
                append("botCheckProvider", "TURNSTILE")
                append("botCheckSiteKey", "site-1")
                append("botCheckSecretKey", "")
                append("botCheckFailOpen", "true")
            }

            val after = stored()
            assertFalse(after.registrationEnabled)
            assertTrue(after.securityConfig.emailOtpSignupEnabled)
            assertEquals(
                BotCheckConfig(enabled = true, siteKey = "site-1", secretKey = "secret-1", failOpen = true),
                after.botCheck,
            )

            val closed = client.get("$ws/authentication/sign-up").bodyAsText()
            val section = hiddenSection(closed)
            assertTrue(section.substringBefore(">").contains("hidden"), "hidden while sign-up is off")
            assertFalse(section.contains("disabled"), "hidden, never disabled")
            assertTrue(inputTag(closed, "emailOtpSignupEnabled").contains("checked"))
            assertTrue(inputTag(closed, "botCheckEnabled").contains("checked"))
        }

    @Test
    fun `a post without the bot check fields leaves the bot check as stored`() =
        adminTest { client ->
            tenantRepo.update(stored().copy(botCheck = BotCheckConfig(enabled = true, siteKey = "k", secretKey = "s")))
            auditLogPort.clear()

            client.post("$ws/authentication/sign-up") { append("nameFormat", "FULL_NAME") }

            assertEquals(BotCheckConfig(enabled = true, siteKey = "k", secretKey = "s"), stored().botCheck)
            assertEquals(0, auditLogPort.countOf(AuditEventType.ADMIN_BOT_CHECK_UPDATED))
        }

    @Test
    fun `a blank secret keeps the stored one and a new one replaces it, audited once each`() =
        adminTest { client ->
            tenantRepo.update(
                stored().copy(botCheck = BotCheckConfig(enabled = false, siteKey = "k", secretKey = "s1")),
            )
            auditLogPort.clear()

            val saved =
                client.post("$ws/authentication/sign-up") {
                    append("registrationEnabled", "true")
                    append("botCheckEnabled", "true")
                    append("botCheckProvider", "TURNSTILE")
                    append("botCheckSiteKey", "k")
                    append("botCheckSecretKey", "")
                }
            assertEquals(HttpStatusCode.Found, saved.status)
            assertEquals(BotCheckConfig(enabled = true, siteKey = "k", secretKey = "s1"), stored().botCheck)
            assertEquals(1, auditLogPort.countOf(AuditEventType.ADMIN_BOT_CHECK_UPDATED))
            assertEquals(
                "admin",
                auditLogPort.events
                    .single {
                        it.eventType == AuditEventType.ADMIN_BOT_CHECK_UPDATED
                    }.details["adminUsername"],
            )

            client.post("$ws/authentication/sign-up") {
                append("registrationEnabled", "true")
                append("botCheckEnabled", "true")
                append("botCheckProvider", "TURNSTILE")
                append("botCheckSiteKey", "k")
                append("botCheckSecretKey", "s2")
            }
            assertEquals("s2", stored().botCheck.secretKey)
            assertEquals(2, auditLogPort.countOf(AuditEventType.ADMIN_BOT_CHECK_UPDATED))
        }

    @Test
    fun `turning the bot check on without keys is refused with what was typed and nothing saved`() =
        adminTest { client ->
            val before = stored()
            val response =
                client.post("$ws/authentication/sign-up") {
                    append("registrationEnabled", "true")
                    append("botCheckEnabled", "true")
                    append("botCheckProvider", "TURNSTILE")
                    append("botCheckSiteKey", "only-a-site-key")
                    append("botCheckFailOpen", "true")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val html = response.bodyAsText()
            assertContains(html, EnglishStrings.ADMIN_BOT_CHECK_NEEDS_KEYS)
            assertFalse(html.contains("Your other changes were saved"))
            assertContains(inputTag(html, "botCheckSiteKey"), """value="only-a-site-key"""")
            assertTrue(inputTag(html, "botCheckEnabled").contains("checked"))
            assertTrue(inputTag(html, "botCheckFailOpen").contains("checked"))
            assertEquals(before, stored())
            assertEquals(0, auditLogPort.countOf(AuditEventType.ADMIN_BOT_CHECK_UPDATED))
            assertEquals(0, auditLogPort.countOf(AuditEventType.ADMIN_TENANT_UPDATED))
        }

    @Test
    fun `a 256-character bot check site key is refused and nothing is saved`() =
        adminTest { client ->
            val before = stored()
            val response =
                client.post("$ws/authentication/sign-up") {
                    append("registrationEnabled", "true")
                    append("botCheckEnabled", "true")
                    append("botCheckProvider", "TURNSTILE")
                    append("botCheckSiteKey", "k".repeat(256))
                    append("botCheckSecretKey", "s")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertContains(response.bodyAsText(), EnglishStrings.ADMIN_BOT_CHECK_KEY_TOO_LONG.replace("{max}", "255"))
            assertEquals(before, stored())
            assertEquals(0, auditLogPort.countOf(AuditEventType.ADMIN_TENANT_UPDATED))
        }

    @Test
    fun `a 256-character bot check secret key is refused before the write`() =
        adminTest { client ->
            val before = stored()
            val response =
                client.post("$ws/authentication/sign-up") {
                    append("registrationEnabled", "true")
                    append("botCheckProvider", "TURNSTILE")
                    append("botCheckSiteKey", "site")
                    append("botCheckSecretKey", "s".repeat(256))
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertEquals(before, stored())
            assertEquals(0, auditLogPort.countOf(AuditEventType.ADMIN_TENANT_UPDATED))
        }

    @Test
    fun `a typed secret with a site key, or a stored secret, lets the bot check turn on`() =
        adminTest { client ->
            val typed =
                client.post("$ws/authentication/sign-up") {
                    append("botCheckEnabled", "true")
                    append("botCheckProvider", "TURNSTILE")
                    append("botCheckSiteKey", "site-key")
                    append("botCheckSecretKey", "secret-key")
                }
            assertEquals(HttpStatusCode.Found, typed.status)
            assertTrue(stored().botCheck.enabled)

            val keptSecret =
                client.post("$ws/authentication/sign-up") {
                    append("botCheckEnabled", "true")
                    append("botCheckProvider", "TURNSTILE")
                    append("botCheckSiteKey", "site-key-2")
                }
            assertEquals(HttpStatusCode.Found, keptSecret.status)
            assertEquals("site-key-2", stored().botCheck.siteKey)
        }

    @Test
    fun `an unknown bot check provider is refused and nothing is saved`() =
        adminTest { client ->
            val before = stored()

            val response =
                client.post("$ws/authentication/sign-up") {
                    append("registrationEnabled", "true")
                    append("botCheckProvider", "recaptcha")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertContains(response.bodyAsText(), EnglishStrings.ADMIN_BOT_CHECK_UNKNOWN_PROVIDER)
            assertEquals(before, stored())
        }

    @Test
    fun `the form fields list leaves out Username when the stored identifier is email`() =
        adminTest { client ->
            fun fields(html: String) =
                Regex("""<ul class="form-fields">.*?</ul>""", RegexOption.DOT_MATCHES_ALL).find(html)!!.value

            tenantRepo.update(
                stored().let {
                    it.copy(securityConfig = it.securityConfig.copy(loginIdentifierMode = LoginIdentifierMode.EMAIL))
                },
            )
            val byEmail = client.get("$ws/authentication/sign-up").bodyAsText()
            assertFalse(fields(byEmail).contains(EnglishStrings.SIGN_UP_FIELD_USERNAME))
            assertContains(byEmail, EnglishStrings.SIGN_UP_USERNAME_NOTE)
            assertContains(byEmail, """href="$ws/authentication/sign-in-methods"""")

            for (mode in listOf(LoginIdentifierMode.EITHER, LoginIdentifierMode.USERNAME)) {
                tenantRepo.update(
                    stored().let { it.copy(securityConfig = it.securityConfig.copy(loginIdentifierMode = mode)) },
                )
                val html = client.get("$ws/authentication/sign-up").bodyAsText()
                assertContains(fields(html), EnglishStrings.SIGN_UP_FIELD_USERNAME, message = mode.name)
                assertFalse(html.contains(EnglishStrings.SIGN_UP_USERNAME_NOTE), mode.name)
            }
        }

    @Test
    fun `the bot check settings follow its switch, hidden but still posted while it is off`() =
        adminTest { client ->
            val wrapper = Regex("""<div data-show-when="botCheckEnabled"([^>]*)>""")
            tenantRepo.update(stored().copy(registrationEnabled = true))
            val off = client.get("$ws/authentication/sign-up").bodyAsText()
            assertContains(wrapper.find(off)?.groupValues?.get(1) ?: error("no wrapper"), "hidden")
            assertTrue(off.contains("name=\"botCheckSiteKey\""), "rendered, not removed")

            tenantRepo.update(
                stored().copy(botCheck = BotCheckConfig(enabled = true, siteKey = "site-1", secretKey = "secret-1")),
            )
            val on = client.get("$ws/authentication/sign-up").bodyAsText()
            assertFalse((wrapper.find(on)?.groupValues?.get(1) ?: error("no wrapper")).contains("hidden"))
        }

    @Test
    fun `the form fields list follows the stored name format and the hint follows the open switch`() =
        adminTest { client ->
            val full = client.get("$ws/authentication/sign-up").bodyAsText()
            assertTrue(
                Regex("""<li data-show-when="nameFormat=FULL_NAME"(?![^>]*hidden)[^>]*>""").containsMatchIn(full),
            )
            assertTrue(Regex("""<li data-show-when="nameFormat=GIVEN_FAMILY" hidden[^>]*>""").containsMatchIn(full))
            assertContains(full, "data-hint-for=\"registrationEnabled\"")
            assertContains(full, EnglishStrings.SIGN_UP_OPEN_DESC_OFF)
        }

    // ─── Passwords ──────────────────────────────────────────────────────────

    @Test
    fun `the passwords page renders its own fields`() =
        adminTest { client ->
            val html = client.get("$ws/authentication/passwords").bodyAsText()

            assertEquals(PASSWORD_FIELDS, formFieldNames(html, PASSWORDS_FORM_ID))
            assertContains(html, "content-inner--form")
            assertContains(html, EnglishStrings.PASSWORDS_LOCKOUT_SECTION)
            assertContains(html, "At least 8 characters.")
        }

    @Test
    fun `a passwords save changes only the password fields`() =
        adminTest { client ->
            val before = seedEverythingOn()

            val response =
                client.post("$ws/authentication/passwords") {
                    append("passwordPolicyMinLength", "12")
                    append("passwordPolicyHistoryCount", "5")
                    append("passwordPolicyMaxAgeDays", "30")
                    append("passwordPolicyRequireUppercase", "true")
                    append("lockoutMaxAttempts", "7")
                    append("lockoutDurationMinutes", "20")
                }

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("$ws/authentication/passwords?saved=true", response.headers["Location"])
            assertEquals(
                before.copy(
                    securityConfig =
                        before.securityConfig.copy(
                            passwordMinLength = 12,
                            passwordHistoryCount = 5,
                            passwordMaxAgeDays = 30,
                            passwordRequireUppercase = true,
                            passwordRequireNumber = false,
                            passwordRequireSpecial = false,
                            passwordBlacklistEnabled = false,
                            hibpCheckEnabled = false,
                            lockoutMaxAttempts = 7,
                            lockoutDurationMinutes = 20,
                        ),
                ),
                stored(),
            )
            assertEquals(1, auditLogPort.countOf(AuditEventType.ADMIN_TENANT_UPDATED))
        }

    @Test
    fun `a minimum length below the floor re-renders the passwords page with what was entered`() =
        adminTest { client ->
            val before = stored()

            val response =
                client.post("$ws/authentication/passwords") {
                    append("passwordPolicyMinLength", "2")
                    append("lockoutMaxAttempts", "9")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val html = response.bodyAsText()
            assertContains(html, "Password minimum length must be between 8 and 128.")
            assertContains(html, """id="$PASSWORDS_FORM_ID"""")
            assertContains(inputTag(html, "passwordPolicyMinLength"), """value="2"""")
            assertContains(inputTag(html, "lockoutMaxAttempts"), """value="9"""")
            assertEquals(before, stored())
        }

    @Test
    fun `a lockout duration of zero is refused on the passwords page`() =
        adminTest { client ->
            val response =
                client.post("$ws/authentication/passwords") {
                    append("passwordPolicyMinLength", "8")
                    append("lockoutMaxAttempts", "5")
                    append("lockoutDurationMinutes", "0")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val html = response.bodyAsText()
            assertContains(html, "Lockout duration must be between 1 and 1440 minutes.")
            assertContains(inputTag(html, "lockoutDurationMinutes"), """value="0"""")
        }

    @Test
    fun `the sentence users are told starts as the hosted pages show it and carries its fragments`() =
        adminTest { client ->
            val config = seedEverythingOn().securityConfig
            val ctx = ViewContext.englishOnly(TenantTheme.DEFAULT, "Acme Corp", EnglishOnlyTranslation())
            val html = client.get("$ws/authentication/passwords").bodyAsText()

            assertEquals(passwordHintText(ctx, config), elementText(html, "data-pw-sentence"))
            val holder = Regex("""<[^>]*data-pw-summary[^>]*>""").find(html)!!.value
            assertContains(holder, "data-length=\"${EnglishStrings.PASSWORD_HINT_LENGTH}\"")
            assertContains(holder, "data-length-including=\"${EnglishStrings.PASSWORD_HINT_LENGTH_INCLUDING}\"")
            assertContains(holder, "data-upper=\"${EnglishStrings.PASSWORD_HINT_UPPERCASE}\"")
            assertContains(holder, "data-number=\"${EnglishStrings.PASSWORD_HINT_NUMBER}\"")
            assertContains(holder, "data-special=\"${EnglishStrings.PASSWORD_HINT_SPECIAL}\"")
            assertContains(holder, "data-and=\"${EnglishStrings.PASSWORD_HINT_AND}\"")
        }

    @Test
    fun `a refused passwords save shows the sentence for what was entered`() =
        adminTest { client ->
            seedEverythingOn()

            val response =
                client.post("$ws/authentication/passwords") {
                    append("passwordPolicyMinLength", "3")
                    append("passwordPolicyRequireNumber", "true")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val html = response.bodyAsText()
            assertEquals("At least 3 characters, including a number.", elementText(html, "data-pw-sentence"))
        }

    @Test
    fun `the zero notes and the length advice are rendered`() =
        adminTest { client ->
            val html = client.get("$ws/authentication/passwords").bodyAsText()

            assertContains(html, EnglishStrings.PASSWORDS_NOTE_REUSE)
            assertContains(html, EnglishStrings.PASSWORDS_NOTE_NEVER_EXPIRES)
            assertContains(html, "12 or more is a good default")
            assertContains(html, EnglishStrings.PASSWORDS_HIBP_DESC)
        }

    // ─── Account portal ─────────────────────────────────────────────────────

    @Test
    fun `the account portal page renders its own fields and the portal address`() =
        adminTest { client ->
            val html = client.get("$ws/settings/account-portal").bodyAsText()

            assertEquals(ACCOUNT_PORTAL_FIELDS, formFieldNames(html, ACCOUNT_PORTAL_FORM_ID))
            assertContains(html, "/t/acme/account")
            assertContains(html, """<a href="$ws/settings" class="breadcrumb__link">Settings</a>""")
        }

    @Test
    fun `the portal layout is two real radios in layout choice cards and the cooldown is the constant`() =
        adminTest { client ->
            val html = client.get("$ws/settings/account-portal").bodyAsText()

            val radios = Regex("""<input[^>]*type="radio"[^>]*>""").findAll(html).map { it.value }.toList()
            assertEquals(2, radios.size)
            assertTrue(radios.all { it.contains("""name="portalLayout"""") && it.contains("layout-choice__input") })
            assertEquals(2, Regex("""<label class="layout-choice">""").findAll(html).count())
            assertContains(
                html,
                """<div class="layout-choice-group" role="radiogroup" aria-labelledby="portal-layout-heading">""",
            )
            assertContains(html, """id="portal-layout-heading"""")
            assertEquals(
                2,
                Regex("<svg").findAll(html.substringAfter("layout-choice-group").substringBefore("</form>")).count(),
            )
            assertContains(html, "once every ${UsernameChangeService.COOLDOWN.toDays()} days")
            assertContains(html, EnglishStrings.ACCOUNT_PORTAL_COPY)
            assertContains(html, EnglishStrings.ACCOUNT_PORTAL_OPEN)
            assertFalse(html.contains(" style="), "no inline styles")
        }

    @Test
    fun `an account portal save changes only the layout and the username switch`() =
        adminTest { client ->
            val before = seedEverythingOn()

            val response = client.post("$ws/settings/account-portal") { append("portalLayout", "CENTERED") }

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("$ws/settings/account-portal?saved=true", response.headers["Location"])
            assertEquals(
                before.copy(securityConfig = before.securityConfig.copy(usernameChangeEnabled = false)),
                stored(),
            )
            assertEquals(PortalLayout.CENTERED, portalConfigRepo.findByTenantId(TenantId(2))?.layout)
            val details = auditLogPort.events.filter { it.eventType == AuditEventType.ADMIN_TENANT_UPDATED }
            assertEquals(2, details.size, "one for the settings, one for the layout")
            assertTrue(details.any { it.details["action"] == "portal_layout_updated" })

            client.post("$ws/settings/account-portal") {
                append("portalLayout", "SIDEBAR")
                append("usernameChangeEnabled", "true")
            }
            assertTrue(stored().securityConfig.usernameChangeEnabled)
        }

    @Test
    fun `an unknown portal layout is refused and changes nothing`() =
        adminTest { client ->
            val before = stored()

            val response =
                client.post("$ws/settings/account-portal") {
                    append("portalLayout", "FLOATING")
                    append("usernameChangeEnabled", "true")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val html = response.bodyAsText()
            assertContains(html, EnglishStrings.ACCOUNT_PORTAL_LAYOUT_INVALID)
            assertTrue(inputTag(html, "usernameChangeEnabled").contains("checked"), "the entered switch stays on")
            assertEquals(before, stored())
            assertEquals(null, portalConfigRepo.findByTenantId(TenantId(2)))
        }

    @Test
    fun `a layout the portal store refuses re-renders the page instead of reading Saved`() =
        adminTest(portalConfigured = false) { client ->
            val response =
                client.post("$ws/settings/account-portal") {
                    append("usernameChangeEnabled", "true")
                    append("portalLayout", "CENTERED")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val html = response.bodyAsText()
            assertContains(
                html,
                "Your other changes were saved, but this one was not: Portal config repository not configured.",
            )
            assertTrue(stored().securityConfig.usernameChangeEnabled, "the username setting was saved")
            assertContains(html, """id="$ACCOUNT_PORTAL_FORM_ID"""")
        }

    // ─── Sessions: the per-application limit ───────────────────────────────

    @Test
    fun `the sessions page carries the limit in its own tracked card below the list`() =
        adminTest { client ->
            val html = client.get("$ws/sessions").bodyAsText()

            assertEquals(setOf("maxConcurrentSessions"), formFieldNames(html, SESSION_LIMIT_FORM_ID))
            assertContains(html, "content-inner--wide")
            assertTrue(Regex("""<form[^>]*id="$SESSION_LIMIT_FORM_ID"[^>]*data-dirty-form""").containsMatchIn(html))
            assertTrue(
                Regex("""ov-card__actions.*?<button[^>]*type="submit"[^>]*form="$SESSION_LIMIT_FORM_ID"""")
                    .containsMatchIn(html.replace("\n", "")),
                "the limit keeps its own Save in its card",
            )
            assertTrue(
                html.indexOf(EnglishStrings.EMPTY_WORKSPACE_SESSIONS) < html.indexOf("id=\"session-limit\""),
                "the card sits below the list",
            )
        }

    @Test
    fun `a session limit save sets, keeps and clears the limit and nothing else`() =
        adminTest { client ->
            val before = seedEverythingOn()

            val response = client.post("$ws/sessions/limit") { append("maxConcurrentSessions", "3") }
            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("$ws/sessions?saved=true", response.headers["Location"])
            assertEquals(before.copy(maxConcurrentSessions = 3), stored())
            assertEquals(1, auditLogPort.countOf(AuditEventType.ADMIN_TENANT_UPDATED))
            assertEquals(
                "admin",
                auditLogPort.events
                    .single {
                        it.eventType == AuditEventType.ADMIN_TENANT_UPDATED
                    }.details["adminUsername"],
            )

            client.post("$ws/sessions/limit") { }
            assertEquals(3, stored().maxConcurrentSessions, "an absent field keeps it")

            client.post("$ws/sessions/limit") { append("maxConcurrentSessions", "") }
            assertEquals(before.copy(maxConcurrentSessions = null), stored())
        }

    @Test
    fun `an out-of-range session limit re-renders the sessions page with what was entered`() =
        adminTest { client ->
            val response = client.post("$ws/sessions/limit") { append("maxConcurrentSessions", "-1") }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val html = response.bodyAsText()
            assertContains(html, "Sessions per application must be between 1 and 100")
            assertContains(html, """id="$SESSION_LIMIT_FORM_ID"""")
            assertContains(inputTag(html, "maxConcurrentSessions"), """value="-1"""")
            assertEquals(null, stored().maxConcurrentSessions)

            val garbage = client.post("$ws/sessions/limit") { append("maxConcurrentSessions", "abc") }
            assertEquals(HttpStatusCode.UnprocessableEntity, garbage.status)

            val zero = client.post("$ws/sessions/limit") { append("maxConcurrentSessions", "0") }
            assertEquals(HttpStatusCode.UnprocessableEntity, zero.status, "zero is not a limit; empty means none")
            assertContains(inputTag(zero.bodyAsText(), "maxConcurrentSessions"), """value="0"""")
            assertEquals(null, stored().maxConcurrentSessions)
        }

    // ─── General ────────────────────────────────────────────────────────────

    @Test
    fun `general keeps identity and lifetimes and moves cross-origin credentials under Advanced`() =
        adminTest { client ->
            val html = client.get("$ws/settings").bodyAsText()

            assertEquals(GENERAL_FIELDS, formFieldNames(html, "general-form"))
            listOf("registrationEnabled", "emailVerificationRequired", "nameFormat", "portalLayout").forEach {
                assertFalse(html.contains("name=\"$it\""), "$it moved off General")
            }
            assertFalse(html.contains("id=\"bot-check\""), "the bot check moved to Sign-up")
            val advanced = html.indexOf(">${EnglishStrings.GENERAL_ADVANCED_SECTION}<")
            assertTrue(advanced in 0 until html.indexOf("name=\"corsAllowCredentials\""), "under Advanced")
        }

    @Test
    fun `a general save changes only the general fields`() =
        adminTest { client ->
            val before = seedEverythingOn()

            val response =
                client.post("$ws/settings") {
                    append("displayName", "Acme Renamed")
                    append("publicBaseUrl", "")
                    append("issuerUrl", "")
                    append("tokenExpirySeconds", "600")
                    append("refreshTokenExpirySeconds", "7200")
                }

            assertEquals(HttpStatusCode.Found, response.status)
            assertEquals("$ws/settings?saved=true", response.headers["Location"])
            assertEquals(
                before.copy(
                    displayName = "Acme Renamed",
                    tokenExpirySeconds = 600,
                    refreshTokenExpirySeconds = 7200,
                    securityConfig = before.securityConfig.copy(corsAllowCredentials = false),
                ),
                stored(),
            )
            assertEquals(1, auditLogPort.countOf(AuditEventType.ADMIN_TENANT_UPDATED))
        }

    @Test
    fun `a blank display name re-renders General with what was entered`() =
        adminTest { client ->
            val response =
                client.post("$ws/settings") {
                    append("displayName", " ")
                    append("tokenExpirySeconds", "7200")
                    append("refreshTokenExpirySeconds", "86400")
                    append("corsAllowCredentials", "true")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val html = response.bodyAsText()
            assertContains(html, "Display name is required.")
            assertContains(html, """id="general-form"""")
            assertContains(inputTag(html, "tokenExpirySeconds"), """value="7200"""")
            assertTrue(inputTag(html, "corsAllowCredentials").contains("checked"))
            assertEquals("Acme Corp", stored().displayName)
        }

    @Test
    fun `equal lifetimes are refused with the message and the typed values`() =
        adminTest { client ->
            val before = stored()

            val response =
                client.post("$ws/settings") {
                    append("displayName", "Acme Corp")
                    append("tokenExpirySeconds", "3600")
                    append("refreshTokenExpirySeconds", "3600")
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            val html = response.bodyAsText()
            assertContains(html, "Refresh token expiry must be longer than the access token expiry.")
            assertContains(inputTag(html, "refreshTokenExpirySeconds"), """value="3600"""")
            assertEquals(before, stored())
        }

    @Test
    fun `an unparseable or missing lifetime is refused instead of defaulted`() =
        adminTest { client ->
            val before = stored()

            val typo =
                client.post("$ws/settings") {
                    append("displayName", "Acme Corp")
                    append("tokenExpirySeconds", "1h")
                    append("refreshTokenExpirySeconds", "7200")
                }
            assertEquals(HttpStatusCode.UnprocessableEntity, typo.status)
            val typoHtml = typo.bodyAsText()
            assertContains(typoHtml, EnglishStrings.GENERAL_LIFETIME_INVALID)
            assertContains(inputTag(typoHtml, "tokenExpirySeconds"), """value="1h"""")
            assertContains(inputTag(typoHtml, "refreshTokenExpirySeconds"), """value="7200"""")

            val missing =
                client.post("$ws/settings") {
                    append("displayName", "Acme Corp")
                    append("tokenExpirySeconds", "600")
                }
            assertEquals(HttpStatusCode.UnprocessableEntity, missing.status)
            assertContains(inputTag(missing.bodyAsText(), "tokenExpirySeconds"), """value="600"""")
            assertEquals(before, stored())
            assertEquals(0, auditLogPort.countOf(AuditEventType.ADMIN_TENANT_UPDATED))
        }

    @Test
    fun `general shows a readable duration, the slug and a delete reveal`() =
        adminTest { client ->
            val html = client.get("$ws/settings").bodyAsText()

            assertContains(html, "= 1 hour")
            assertContains(html, "= 1 day")
            assertContains(html, EnglishStrings.GENERAL_SLUG_FIXED)
            assertContains(html, EnglishStrings.GENERAL_TOKENS_INTRO)
            assertContains(html, EnglishStrings.WORKSPACE_DELETE_BUTTON)
            assertTrue(Regex("""<details[^>]*workspace-delete""").containsMatchIn(html), "a disclosure, no JS needed")
            assertContains(html, """name="confirmSlug"""")
            assertFalse("confirmSlug" in formFieldNames(html, "general-form"), "delete stays outside the settings form")
        }

    // ─── Saved state ────────────────────────────────────────────────────────

    @Test
    fun `each page reads Saved straight after its own save`() =
        adminTest { client ->
            val pages =
                listOf(
                    "$ws/authentication/sign-up" to SIGN_UP_FORM_ID,
                    "$ws/authentication/passwords" to PASSWORDS_FORM_ID,
                    "$ws/settings/account-portal" to ACCOUNT_PORTAL_FORM_ID,
                    "$ws/sessions" to SESSION_LIMIT_FORM_ID,
                    "$ws/settings" to "general-form",
                )
            for ((url, formId) in pages) {
                val clean = statusTag(client.get(url).bodyAsText(), formId)
                assertContains(clean, """data-state="clean"""", message = url)

                val body = client.get("$url?saved=true").bodyAsText()
                val status = statusTag(body, formId)
                assertContains(status, """data-state="saved"""", message = url)
                assertTrue(body.contains("$status${EnglishStrings.SAVE_BAR_SAVED}</span>"), "$url must read Saved")
            }
        }

    @Test
    fun `the new pages sit under their rail and sidebar items`() =
        adminTest { client ->
            mapOf(
                "$ws/authentication/sign-up" to EnglishStrings.ADMIN_NAV_SIGN_UP,
                "$ws/authentication/passwords" to EnglishStrings.ADMIN_NAV_PASSWORDS,
                "$ws/settings/account-portal" to EnglishStrings.ADMIN_NAV_ACCOUNT_PORTAL,
                "$ws/sessions" to EnglishStrings.ADMIN_NAV_SESSIONS,
            ).forEach { (url, item) ->
                val html = client.get(url).bodyAsText()
                assertContains(
                    html,
                    """class="sidebar__item sidebar__item--active"><span>$item</span>""",
                    message = url,
                )
            }
        }

    // ─── Helpers ────────────────────────────────────────────────────────────

    /** From the opening tag of the dependent part that holds the bot check to the end of the form. */
    private fun hiddenSection(html: String): String {
        val start =
            html.lastIndexOf(
                "<div data-show-when=\"registrationEnabled\"",
                html.indexOf("name=\"botCheckEnabled\""),
            )
        check(start >= 0) { "no dependent section" }
        return html.substring(start, html.indexOf("</form>", start))
    }

    private fun elementText(
        html: String,
        attribute: String,
    ): String =
        Regex("""<[^>]*$attribute[^>]*>([^<]*)<""")
            .find(html)
            ?.groupValues
            ?.get(1)
            ?.trim() ?: error("no $attribute")

    private fun stored(): Tenant = tenantRepo.findBySlug("acme")!!

    /** Every switch on and every number off its default, so a save that drops a field shows up. */
    private fun seedEverythingOn(): Tenant {
        val current = stored()
        val seeded =
            tenantRepo.update(
                current.copy(
                    registrationEnabled = true,
                    emailVerificationRequired = true,
                    nameFormat = NameFormat.GIVEN_FAMILY,
                    maxConcurrentSessions = 4,
                    tokenExpirySeconds = 1800,
                    refreshTokenExpirySeconds = 36000,
                    portalConfig = PortalConfig(layout = PortalLayout.SIDEBAR),
                    securityConfig =
                        current.securityConfig.copy(
                            passwordMinLength = 10,
                            passwordHistoryCount = 3,
                            passwordMaxAgeDays = 90,
                            passwordRequireUppercase = true,
                            passwordRequireNumber = true,
                            passwordRequireSpecial = true,
                            passwordBlacklistEnabled = true,
                            hibpCheckEnabled = true,
                            lockoutMaxAttempts = 5,
                            lockoutDurationMinutes = 30,
                            emailOtpSignupEnabled = true,
                            corsAllowCredentials = true,
                            usernameChangeEnabled = true,
                            mfaPolicy = "required",
                            magicLinkTokenTtlMinutes = 30,
                            emailOtpLockoutThreshold = 9,
                        ),
                ),
            )
        auditLogPort.clear()
        return seeded
    }

    private fun formFieldNames(
        html: String,
        formId: String,
    ): Set<String> {
        val form = Regex("""<form[^>]*id="$formId".*?</form>""", RegexOption.DOT_MATCHES_ALL).find(html)
        assertNotNull(form, "no form $formId")
        return Regex("""<(?:input|select|textarea)[^>]*name="([^"]+)"""")
            .findAll(form.value)
            .map { it.groupValues[1] }
            .toSet()
    }

    private fun inputTag(
        html: String,
        name: String,
    ): String = Regex("""<input[^>]*name="$name"[^>]*>""").find(html)?.value ?: error("no input $name")

    private fun statusTag(
        html: String,
        formId: String,
    ): String = Regex("""<span[^>]*data-save-status="$formId"[^>]*>""").find(html)?.value ?: error("no status $formId")

    private suspend fun HttpClient.post(
        url: String,
        fields: ParametersBuilder.() -> Unit,
    ): HttpResponse = submitForm(url = url, formParameters = Parameters.build(fields))

    private fun tenant(
        id: Int,
        slug: String,
        name: String,
    ) = Tenant(id = TenantId(id), slug = slug, displayName = name, issuerUrl = null, theme = TenantTheme.DEFAULT)

    private fun adminTest(
        portalConfigured: Boolean = true,
        block: suspend ApplicationTestBuilder.(HttpClient) -> Unit,
    ) = testApplication {
        application { installTestApp(portalConfigured) }
        val client =
            createClient {
                install(HttpCookies)
                followRedirects = false
            }
        client.submitForm(url = "/test-admin-login", formParameters = Parameters.build { })
        block(client)
    }

    private fun io.ktor.server.application.Application.installTestApp(portalConfigured: Boolean) {
        install(ContentNegotiation) { json() }
        install(Sessions) {
            cookie<AdminSession>("KOTAUTH_ADMIN") {
                transform(SessionTransportTransformerMessageAuthentication(ByteArray(32)))
            }
        }
        val credentialFlow =
            CredentialFlowService(
                userRepository = userRepo,
                tenantRepository = tenantRepo,
                sessionRepository = sessionRepo,
                passwordHasher = hasher,
                auditLog = auditLogPort,
                evTokenRepo = FakeEmailVerificationTokenRepository(),
                prTokenRepo = FakePasswordResetTokenRepository(),
                emailPort = FakeEmailPort(),
                emailScope = CoroutineScope(Dispatchers.Unconfined),
            )
        routing {
            post("/test-admin-login") {
                call.sessions.set(AdminSession(userId = 1, tenantId = 1, username = "admin"))
                call.respond(HttpStatusCode.OK, "session set")
            }
            adminRoutes(
                accountService = AdminAccountService(tenantRepo, userRepo, auditLogPort, credentialFlow),
                workspaceSettingsService =
                    WorkspaceSettingsService(
                        tenantRepository = tenantRepo,
                        auditLog = auditLogPort,
                        themeRepository = FakeThemeRepository(),
                        portalConfigRepository = portalConfigRepo.takeIf { portalConfigured },
                        emailBrandingRepository = FakeTenantEmailBrandingRepository(),
                    ),
                adminUserService =
                    AdminUserService(
                        tenantRepository = tenantRepo,
                        userRepository = userRepo,
                        sessionRepository = sessionRepo,
                        passwordHasher = hasher,
                        auditLog = auditLogPort,
                        credentialFlowService = credentialFlow,
                        collisionCheck = IdentifierCollisionCheck(userRepo),
                        usernameGenerator = UsernameGenerator(userRepo),
                    ),
                applicationManagementService =
                    ApplicationManagementService(
                        applicationRepository = appRepo,
                        tenantRepository = tenantRepo,
                        passwordHasher = hasher,
                        auditLog = auditLogPort,
                    ),
                roleGroupService =
                    RoleGroupService(
                        roleRepository = roleRepo,
                        groupRepository = groupRepo,
                        tenantRepository = tenantRepo,
                        userRepository = userRepo,
                        applicationRepository = appRepo,
                        auditLog = auditLogPort,
                    ),
                appInfo = AppInfo(),
                tenantRepository = tenantRepo,
                applicationRepository = appRepo,
                userRepository = userRepo,
                sessionRepository = sessionRepo,
                auditLogSearch = com.kauth.fakes.FakeAuditLogSearch(userRepo, appRepo),
                webhookService = com.kauth.fakes.fakeWebhookService(),
                webhookEndpointService = com.kauth.fakes.fakeWebhookEndpointService(),
                workspaceOverviewService = com.kauth.fakes.fakeWorkspaceOverviewService(userRepo, appRepo, sessionRepo),
                auditLogRepository = FakeAuditLogRepository(),
                keyProvisioningService = KeyProvisioningService(tenantRepo, FakeTenantKeyRepository()),
                encryptionService = EncryptionService("test-secret-key"),
                roleRepository = roleRepo,
                userAttributeService = UserAttributeService(FakeUserAttributeRepository(), userRepo),
                claimMapperService = CachingClaimMapperService(FakeTenantClaimMapperRepository()),
                baseUrl = "https://id.example.test",
                botCheckSettingsService = BotCheckSettingsService(tenantRepo, auditLogPort),
            )
        }
    }

    private companion object {
        val SIGN_UP_FIELDS =
            setOf(
                "registrationEnabled",
                "emailOtpSignupEnabled",
                "nameFormat",
                "emailVerificationRequired",
                "botCheckEnabled",
                "botCheckProvider",
                "botCheckSiteKey",
                "botCheckSecretKey",
                "botCheckFailOpen",
            )
        val PASSWORD_FIELDS =
            setOf(
                "passwordPolicyMinLength",
                "passwordPolicyHistoryCount",
                "passwordPolicyMaxAgeDays",
                "passwordPolicyRequireUppercase",
                "passwordPolicyRequireNumber",
                "passwordPolicyRequireSpecial",
                "passwordPolicyBlacklistEnabled",
                "hibpCheckEnabled",
                "lockoutMaxAttempts",
                "lockoutDurationMinutes",
            )
        val ACCOUNT_PORTAL_FIELDS = setOf("portalLayout", "usernameChangeEnabled")
        val GENERAL_FIELDS =
            setOf(
                "displayName",
                "publicBaseUrl",
                "issuerUrl",
                "tokenExpirySeconds",
                "refreshTokenExpirySeconds",
                "corsAllowCredentials",
            )
    }
}
