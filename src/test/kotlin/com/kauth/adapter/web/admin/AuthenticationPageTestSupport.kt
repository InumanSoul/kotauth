package com.kauth.adapter.web.admin

import com.kauth.adapter.web.AppInfo
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.NameFormat
import com.kauth.domain.model.PortalConfig
import com.kauth.domain.model.PortalLayout
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleScope
import com.kauth.domain.model.SignInFlow
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.service.AdminAccountService
import com.kauth.domain.service.AdminUserService
import com.kauth.domain.service.ApplicationManagementService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.IdentifierCollisionCheck
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.RoleGroupService
import com.kauth.domain.service.SecurityMethodsService
import com.kauth.domain.service.UserAttributeService
import com.kauth.domain.service.UsernameGenerator
import com.kauth.domain.service.WebhookEndpointService
import com.kauth.domain.service.WebhookService
import com.kauth.domain.service.WorkspaceOverviewService
import com.kauth.domain.service.WorkspaceSettingsService
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuditLogRepository
import com.kauth.fakes.FakeAuditLogSearch
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakeGroupRepository
import com.kauth.fakes.FakeIdentityProviderRepository
import com.kauth.fakes.FakeMfaOverviewQuery
import com.kauth.fakes.FakeMfaRepository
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
import com.kauth.fakes.FakeWebAuthnCredentialRepository
import com.kauth.fakes.FakeWebhookDeliveryRepository
import com.kauth.fakes.FakeWebhookEndpointRepository
import com.kauth.fakes.FakeWebhookSender
import com.kauth.fakes.FakeWorkspaceOverviewQuery
import com.kauth.infrastructure.CachingClaimMapperService
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.KeyProvisioningService
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.forms.submitForm
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.ParametersBuilder
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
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
import kotlin.test.assertNotNull

/** The admin app with every port the Authentication pages read, all fakes, signed in as an admin. */
abstract class AuthenticationPageTestSupport {
    protected val tenantRepo = FakeTenantRepository()
    protected val userRepo = FakeUserRepository()
    protected val idpRepo = FakeIdentityProviderRepository()
    protected val mfaRepo = FakeMfaRepository()
    protected val passkeyRepo = FakeWebAuthnCredentialRepository()
    protected val auditLogPort = FakeAuditLogPort()
    protected val emailPort = FakeEmailPort()
    protected val appRepo = FakeApplicationRepository()
    protected val sessionRepo = FakeSessionRepository(userRepo, appRepo)
    protected val auditSearch = FakeAuditLogSearch(userRepo, appRepo)
    protected val groupRepo = FakeGroupRepository()
    protected val roleRepo = FakeRoleRepository(groupRepo)
    protected val overviewQuery = FakeMfaOverviewQuery(userRepo, mfaRepo, passkeyRepo, roleRepo)
    protected val workspaceQuery = FakeWorkspaceOverviewQuery(userRepo)
    protected val webhookEndpoints = FakeWebhookEndpointRepository()
    protected val webhookDeliveries = FakeWebhookDeliveryRepository(webhookEndpoints)
    protected val webhookSender = FakeWebhookSender()
    protected val webhookService =
        WebhookService(webhookEndpoints, webhookDeliveries, webhookSender, CoroutineScope(Dispatchers.Unconfined))
    protected val webhookEndpointService = WebhookEndpointService(webhookEndpoints, auditLogPort, webhookSender)
    private val hasher = FakePasswordHasher()

    protected val ws = "/admin/workspaces/acme"

    /** The console session's row in the sessions table, which the real sign-in callback records. */
    protected var adminSessionId: Int? = null
    protected val workspaceId = TenantId(2)

    @BeforeTest
    fun setup() {
        tenantRepo.clear()
        userRepo.clear()
        roleRepo.clear()
        groupRepo.clear()
        idpRepo.clear()
        mfaRepo.clear()
        passkeyRepo.clear()
        auditLogPort.clear()
        tenantRepo.add(
            Tenant(
                id = TenantId(1),
                slug = "master",
                displayName = "Master",
                issuerUrl = null,
                theme = TenantTheme.DEFAULT,
            ),
        )
        tenantRepo.add(
            Tenant(
                id = workspaceId,
                slug = "acme",
                displayName = "Acme Corp",
                issuerUrl = null,
                theme = TenantTheme.DEFAULT,
                smtpHost = "smtp.acme.test",
                smtpFromAddress = "no-reply@acme.test",
                smtpEnabled = true,
            ),
        )
        userRepo.add(user(1, TenantId(1), "admin"))
        val adminRole = roleRepo.add(Role(tenantId = TenantId(1), name = "admin", scope = RoleScope.TENANT))
        roleRepo.assignRoleToUser(UserId(1), adminRole.id!!)
    }

    protected fun stored(): Tenant = tenantRepo.findBySlug("acme")!!

    protected fun user(
        id: Int,
        tenantId: TenantId,
        username: String,
    ) = User(
        id = UserId(id),
        tenantId = tenantId,
        username = username,
        email = "$username@acme.test",
        fullName = username.replaceFirstChar { it.uppercaseChar() },
        passwordHash = hasher.hash("pass"),
        enabled = true,
    )

    /** Every switch on and every number off its default, so a save that drops a field shows up. */
    protected fun seedEverythingOn(): Tenant {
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
                    passkeysEnabled = true,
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
                            passwordLoginEnabled = true,
                            magicLinkEnabled = true,
                            emailOtpLoginEnabled = true,
                            magicLinkTokenTtlMinutes = 30,
                            emailOtpLockoutThreshold = 9,
                            loginIdentifierMode = LoginIdentifierMode.EMAIL,
                            signInFlow = SignInFlow.SINGLE_PAGE,
                        ),
                ),
            )
        auditLogPort.clear()
        return seeded
    }

    protected fun formFieldNames(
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

    protected fun inputTag(
        html: String,
        name: String,
        value: String? = null,
    ): String {
        val valuePart = value?.let { """[^>]*value="$it"""" }.orEmpty()
        return Regex("""<input[^>]*name="$name"$valuePart[^>]*>""").find(html)?.value ?: error("no input $name")
    }

    protected suspend fun HttpClient.post(
        url: String,
        fields: ParametersBuilder.() -> Unit,
    ): HttpResponse = submitForm(url = url, formParameters = Parameters.build(fields))

    protected fun adminTest(block: suspend ApplicationTestBuilder.(HttpClient) -> Unit) =
        testApplication {
            application { installTestApp() }
            val client =
                createClient {
                    install(HttpCookies)
                    followRedirects = false
                }
            client.submitForm(url = "/test-admin-login", formParameters = Parameters.build { })
            block(client)
        }

    private fun Application.installTestApp() {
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
                call.sessions.set(
                    AdminSession(userId = 1, tenantId = 1, username = "admin", adminSessionId = adminSessionId),
                )
                call.respond(HttpStatusCode.OK, "session set")
            }
            adminRoutes(
                accountService = AdminAccountService(tenantRepo, userRepo, auditLogPort, credentialFlow),
                workspaceSettingsService =
                    WorkspaceSettingsService(
                        tenantRepository = tenantRepo,
                        auditLog = auditLogPort,
                        themeRepository = FakeThemeRepository(),
                        portalConfigRepository = FakePortalConfigRepository(),
                        emailBrandingRepository = FakeTenantEmailBrandingRepository(),
                        identityProviderRepository = idpRepo,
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
                        emailPort = emailPort,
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
                auditLogSearch = auditSearch,
                webhookService = webhookService,
                webhookEndpointService = webhookEndpointService,
                workspaceOverviewService =
                    WorkspaceOverviewService(
                        users = userRepo,
                        applications = appRepo,
                        sessions = sessionRepo,
                        overviewQuery = workspaceQuery,
                        mfaOverview = overviewQuery,
                        webhookEndpoints = webhookEndpoints,
                        webhookDeliveries = webhookDeliveries,
                        auditLog = auditSearch,
                    ),
                keyProvisioningService = KeyProvisioningService(tenantRepo, FakeTenantKeyRepository()),
                encryptionService = EncryptionService("test-secret-key"),
                roleRepository = roleRepo,
                userAttributeService = UserAttributeService(FakeUserAttributeRepository(), userRepo),
                claimMapperService = CachingClaimMapperService(FakeTenantClaimMapperRepository()),
                baseUrl = "https://id.example.test",
                mfaRepository = mfaRepo,
                identityProviderRepository = idpRepo,
                webAuthnCredentialRepository = passkeyRepo,
                securityMethodsService = SecurityMethodsService(idpRepo),
                mfaService =
                    MfaService(
                        mfaRepo,
                        userRepo,
                        tenantRepo,
                        hasher,
                        auditLogPort,
                        passkeys = passkeyRepo,
                        overview = overviewQuery,
                    ),
            )
        }
    }
}
