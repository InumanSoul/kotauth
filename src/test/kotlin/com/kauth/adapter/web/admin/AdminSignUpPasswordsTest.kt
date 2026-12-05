package com.kauth.adapter.web.admin

import com.kauth.adapter.web.AppInfo
import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AuditEventType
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
    fun `the sign-up page renders its own fields and the bot check card`() =
        adminTest { client ->
            val html = client.get("$ws/authentication/sign-up").bodyAsText()

            assertEquals(SIGN_UP_FIELDS, formFieldNames(html, SIGN_UP_FORM_ID))
            assertContains(html, "content-inner--form")
            assertContains(html, """id="bot-check"""")
            assertContains(html, """action="$ws/settings/bot-check"""")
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
            setOf("registrationEnabled", "emailOtpSignupEnabled", "nameFormat", "emailVerificationRequired")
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
