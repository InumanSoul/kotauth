package com.kauth.adapter.web.admin

import com.kauth.adapter.web.AppInfo
import com.kauth.adapter.web.decodeJwtPayload
import com.kauth.adapter.web.generatePkceChallenge
import com.kauth.adapter.web.generatePkceVerifier
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.AuditLogPort
import com.kauth.domain.port.AuditLogRepository
import com.kauth.domain.port.BackupEncryptionPort
import com.kauth.domain.port.CorsPort
import com.kauth.domain.port.IdentityProviderRepository
import com.kauth.domain.port.MfaRepository
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.port.RoleRepository
import com.kauth.domain.port.SessionRepository
import com.kauth.domain.port.TenantKeyRepository
import com.kauth.domain.port.TenantRepository
import com.kauth.domain.port.TranslationPort
import com.kauth.domain.port.UserRepository
import com.kauth.domain.service.AccountSelfService
import com.kauth.domain.service.AdminAccountService
import com.kauth.domain.service.AdminResult
import com.kauth.domain.service.ApiKeyService
import com.kauth.domain.service.BackupExporterService
import com.kauth.domain.service.BackupImporterService
import com.kauth.domain.service.BotCheckSettingsService
import com.kauth.domain.service.BrandingAssetService
import com.kauth.domain.service.KeyRotationService
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.OAuthResult
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.RoleGroupService
import com.kauth.domain.service.WebAuthnService
import com.kauth.domain.service.WebhookEndpointService
import com.kauth.domain.service.WebhookService
import com.kauth.domain.service.WorkspaceOverviewService
import com.kauth.infrastructure.AdminClientProvisioning
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.KeyProvisioningService
import com.kauth.infrastructure.PortalClientProvisioning
import com.kauth.infrastructure.TenantProvisioner
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.html.respondHtml
import io.ktor.server.plugins.origin
import io.ktor.server.request.receiveParameters
import io.ktor.server.request.uri
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.sessions.clear
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessions
import io.ktor.server.sessions.set
import java.time.Instant

@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
fun Route.adminRoutes(
    accountService: AdminAccountService,
    workspaceSettingsService: com.kauth.domain.service.WorkspaceSettingsService,
    adminUserService: com.kauth.domain.service.AdminUserService,
    applicationManagementService: com.kauth.domain.service.ApplicationManagementService,
    roleGroupService: RoleGroupService,
    appInfo: AppInfo,
    tenantRepository: TenantRepository,
    applicationRepository: ApplicationRepository,
    userRepository: UserRepository,
    sessionRepository: SessionRepository,
    auditLogRepository: AuditLogRepository,
    auditLogSearch: com.kauth.domain.port.AuditLogSearch,
    workspaceOverviewService: WorkspaceOverviewService,
    keyProvisioningService: KeyProvisioningService,
    mfaRepository: MfaRepository? = null,
    workspaceCreationService: com.kauth.domain.service.WorkspaceCreationService? = null,
    portalClientProvisioning: PortalClientProvisioning? = null,
    identityProviderRepository: IdentityProviderRepository? = null,
    identityProviderService: com.kauth.domain.service.IdentityProviderService? = null,
    apiKeyService: ApiKeyService? = null,
    webhookService: WebhookService,
    webhookEndpointService: WebhookEndpointService,
    encryptionService: EncryptionService,
    oauthService: OAuthService? = null,
    accountSelfService: AccountSelfService? = null,
    roleRepository: RoleRepository? = null,
    keyRotationService: KeyRotationService? = null,
    tenantKeyRepository: TenantKeyRepository? = null,
    userAttributeService: com.kauth.domain.service.UserAttributeService,
    claimMapperService: com.kauth.infrastructure.CachingClaimMapperService,
    resourceServerService: com.kauth.domain.service.ResourceServerService? = null,
    impersonationService: com.kauth.domain.service.ImpersonationService? = null,
    backupExporterService: BackupExporterService? = null,
    backupImporterService: BackupImporterService? = null,
    backupEncryptionPort: BackupEncryptionPort? = null,
    flywaySchemaVersion: Int = 0,
    maxImportBodyBytes: Long = com.kauth.config.EnvironmentConfig.DEFAULT_MAX_BACKUP_IMPORT_BODY_BYTES,
    corsPort: CorsPort? = null,
    baseUrl: String = "",
    translationPort: TranslationPort = com.kauth.infrastructure.EnglishOnlyTranslation(),
    webAuthnCredentialRepository: com.kauth.domain.port.WebAuthnCredentialRepository? = null,
    webAuthnService: WebAuthnService? = null,
    mfaService: MfaService? = null,
    auditLogPort: AuditLogPort? = null,
    securityMethodsService: com.kauth.domain.service.SecurityMethodsService? = null,
    identityProviderProbeService: com.kauth.domain.service.IdentityProviderProbeService? = null,
    socialAccountRepository: com.kauth.domain.port.SocialAccountRepository? = null,
    consentService: com.kauth.domain.service.ConsentService? = null,
    linkedIdentityService: com.kauth.domain.service.LinkedIdentityService? = null,
    workspaceDeletionService: com.kauth.domain.service.WorkspaceDeletionService? = null,
    botCheckSettingsService: BotCheckSettingsService? = null,
    brandingAssetService: BrandingAssetService? = null,
    imageUploadRateLimiter: RateLimiterPort? = null,
) {
    val flash = FlashCookies(encryptionService, secure = baseUrl.startsWith("https://", ignoreCase = true))
    val brandingPage = BrandingPageRenderer(translationPort, applicationRepository, identityProviderRepository)
    AdminView.setShellAppInfo(appInfo)
    val workspaceCreation =
        workspaceCreationService
            ?: com.kauth.domain.service.WorkspaceCreationService(
                workspaceSettingsService = workspaceSettingsService,
                roleGroupService = roleGroupService,
                tenantProvisioning = TenantProvisioner(keyProvisioningService, portalClientProvisioning),
            )

    route("/admin") {
        if (impersonationService != null) adminImpersonationStopRoute(impersonationService)

        // ---------------------------------------------------------------
        // Login — OAuth PKCE flow
        // ---------------------------------------------------------------

        get("/login") {
            if (call.sessions.get<AdminSession>() != null) {
                call.respondRedirect("/admin")
                return@get
            }
            // OAuth PKCE redirect to master tenant auth endpoint
            val verifier = generatePkceVerifier()
            val challenge = generatePkceChallenge(verifier)
            val state = generatePkceVerifier()
            val cookieVal = encryptionService.signCookie("$verifier|${System.currentTimeMillis()}|$state")
            call.response.cookies.append(
                name = "KOTAUTH_ADMIN_PKCE",
                value = cookieVal,
                maxAge = 300L,
                httpOnly = true,
                secure = baseUrl.startsWith("https://", ignoreCase = true),
                path = "/admin",
            )
            val redirectUri = "$baseUrl/admin/callback"
            val authUrl =
                buildString {
                    append("/t/master/authorize")
                    append("?response_type=code")
                    append("&client_id=").append(AdminClientProvisioning.ADMIN_CLIENT_ID)
                    append("&redirect_uri=").append(java.net.URLEncoder.encode(redirectUri, "UTF-8"))
                    append("&scope=openid+profile+email")
                    append("&code_challenge=").append(challenge)
                    append("&code_challenge_method=S256")
                    append("&state=").append(state)
                }
            call.respondRedirect(authUrl)
        }

        // ---------------------------------------------------------------
        // OAuth callback — exchanges authorization code for session
        // ---------------------------------------------------------------

        get("/callback") {
            val rawPkce = call.request.cookies["KOTAUTH_ADMIN_PKCE"]
            if (rawPkce.isNullOrBlank()) {
                call.respondHtml(
                    HttpStatusCode.BadRequest,
                    AdminView.errorPage("Session expired. Please try again.", "/admin/login"),
                )
                return@get
            }
            val pkcePayload = encryptionService.verifyCookie(rawPkce)
            if (pkcePayload == null) {
                call.respondHtml(
                    HttpStatusCode.BadRequest,
                    AdminView.errorPage("Invalid session. Please try again.", "/admin/login"),
                )
                return@get
            }
            val pkceParts = pkcePayload.split("|")
            if (pkceParts.size != 3) {
                call.respondHtml(
                    HttpStatusCode.BadRequest,
                    AdminView.errorPage("Session mismatch. Please try again.", "/admin/login"),
                )
                return@get
            }
            val verifier = pkceParts[0]
            val timestamp = pkceParts[1].toLongOrNull() ?: 0L
            val state = pkceParts[2]
            if (System.currentTimeMillis() - timestamp > 300_000) {
                call.respondHtml(
                    HttpStatusCode.BadRequest,
                    AdminView.errorPage("Login session expired. Please try again.", "/admin/login"),
                )
                return@get
            }
            val callbackState = call.request.queryParameters["state"]
            if (callbackState != state) {
                call.respondHtml(
                    HttpStatusCode.BadRequest,
                    AdminView.errorPage("Invalid state parameter. Please try again.", "/admin/login"),
                )
                return@get
            }

            // Clear the PKCE cookie
            call.response.cookies.append(
                name = "KOTAUTH_ADMIN_PKCE",
                value = "",
                maxAge = 0L,
                path = "/admin",
                httpOnly = true,
            )

            // Handle OAuth error responses
            val errorParam = call.request.queryParameters["error"]
            if (errorParam != null) {
                val errorMsg =
                    when (errorParam) {
                        "access_denied" -> "Access denied. Your account may not have admin console access."
                        "invalid_client" -> "Admin console configuration error. Contact your administrator."
                        else -> "Authentication failed. Please try again."
                    }
                call.respondHtml(
                    HttpStatusCode.Unauthorized,
                    AdminView.errorPage(errorMsg, "/admin/login"),
                )
                return@get
            }

            val code = call.request.queryParameters["code"]
            if (code.isNullOrBlank()) {
                call.respondHtml(
                    HttpStatusCode.BadRequest,
                    AdminView.errorPage("Missing authorization code. Please try again.", "/admin/login"),
                )
                return@get
            }

            val redirectUri = "$baseUrl/admin/callback"
            val ipAddress = call.request.origin.remoteAddress
            val userAgent = call.request.headers["User-Agent"]
            val tokenResult =
                oauthService?.exchangeAuthorizationCode(
                    tenantSlug = Tenant.MASTER_SLUG,
                    code = code,
                    clientId = AdminClientProvisioning.ADMIN_CLIENT_ID,
                    redirectUri = redirectUri,
                    codeVerifier = verifier,
                    clientSecret = null,
                    ipAddress = ipAddress,
                    userAgent = userAgent,
                )

            if (tokenResult == null || tokenResult is OAuthResult.Failure) {
                call.respondHtml(
                    HttpStatusCode.Unauthorized,
                    AdminView.errorPage("Token exchange failed. Please try again.", "/admin/login"),
                )
                return@get
            }

            val tokenValue = (tokenResult as OAuthResult.Success).value
            val accessToken = tokenValue.access_token
            val idToken = tokenValue.id_token ?: ""
            val claims = decodeJwtPayload(accessToken)
            val username = claims["preferred_username"] ?: ""
            val masterTenant = tenantRepository.findBySlug(Tenant.MASTER_SLUG)
            val userId =
                masterTenant?.let { t -> claims["sub"]?.let { userRepository.findBySubject(t.id, it) } }?.id?.value

            if (userId == null || masterTenant == null) {
                call.respondHtml(
                    HttpStatusCode.InternalServerError,
                    AdminView.errorPage("Could not establish admin session.", "/admin/login"),
                )
                return@get
            }

            // Verify user has admin role on master tenant
            val userRoles = roleRepository?.findRolesForUser(UserId(userId)) ?: emptyList()
            val hasAdminRole = userRoles.any { it.name == "admin" && it.tenantId == masterTenant.id }
            if (!hasAdminRole) {
                call.respondHtml(
                    HttpStatusCode.Forbidden,
                    AdminView.errorPage(
                        "Your account does not have admin console access. " +
                            "Contact your administrator to request the admin role.",
                        "/admin/login",
                    ),
                )
                return@get
            }

            // Find the session record created by the token exchange
            val latestSession =
                accountSelfService
                    ?.getActiveSessions(UserId(userId), masterTenant.id)
                    ?.maxByOrNull { it.createdAt }

            call.sessions.set(
                AdminSession(
                    userId = userId,
                    tenantId = masterTenant.id.value,
                    username = username,
                    accessToken = accessToken,
                    idToken = idToken,
                    adminSessionId = latestSession?.id?.value,
                ),
            )
            call.respondRedirect("/admin")
        }

        // ---------------------------------------------------------------
        // Logout — revoke session + OIDC end-session
        // ---------------------------------------------------------------

        post("/logout") {
            val session = call.sessions.get<AdminSession>()
            if (session?.adminSessionId != null) {
                accountSelfService?.revokeSession(
                    UserId(session.userId),
                    TenantId(session.tenantId),
                    com.kauth.domain.model
                        .SessionId(session.adminSessionId),
                )
            }
            call.sessions.clear<AdminSession>()
            // Relative, so the end-session endpoint's same-origin check passes whatever the proxy chain.
            val postLogoutUri = java.net.URLEncoder.encode("/admin/login", "UTF-8")
            val idTokenHint =
                if (session?.idToken?.isNotBlank() == true) {
                    "&id_token_hint=${java.net.URLEncoder.encode(session.idToken, "UTF-8")}"
                } else {
                    ""
                }
            call.respondRedirect(
                "/t/master/protocol/openid-connect/logout?post_logout_redirect_uri=$postLogoutUri$idTokenHint",
            )
        }

        // ---------------------------------------------------------------
        // Session guard
        // ---------------------------------------------------------------

        val adminSessionGuardPlugin =
            createRouteScopedPlugin("AdminSessionGuardPlugin") {
                onCall { call ->
                    val uri = call.request.uri
                    if (uri.startsWith("/admin/login") || uri.startsWith("/admin/callback")) return@onCall
                    val session = call.sessions.get<AdminSession>()
                    if (session == null) {
                        call.respondRedirect("/admin/login")
                        return@onCall
                    }
                    // Validate the backing DB session hasn't been revoked
                    val dbSessionId = session.adminSessionId
                    if (dbSessionId != null) {
                        val dbSession =
                            sessionRepository.findById(
                                com.kauth.domain.model
                                    .SessionId(dbSessionId),
                            )
                        if (dbSession == null || dbSession.revokedAt != null) {
                            call.sessions.clear<AdminSession>()
                            call.respondRedirect("/admin/login")
                        }
                    }
                }
            }
        install(adminSessionGuardPlugin)

        // ---------------------------------------------------------------
        // Smart redirect: last workspace → first workspace → create
        // ---------------------------------------------------------------

        get {
            val workspaces = tenantRepository.findAll().filter { !it.isMaster }
            if (workspaces.isEmpty()) {
                call.respondRedirect("/admin/workspaces/new")
                return@get
            }
            // Prefer last-visited workspace (cookie), fall back to first available
            val lastSlug = call.request.cookies["kotauth_last_ws"]
            val target = workspaces.firstOrNull { it.slug == lastSlug } ?: workspaces.first()
            call.respondRedirect("/admin/workspaces/${target.slug}")
        }

        // ===============================================================
        // Workspaces
        // ===============================================================

        route("/workspaces") {
            get {
                val session = call.sessions.get<AdminSession>()!!
                val workspaces = tenantRepository.findAll()
                val wsPairs = workspaces.map { WorkspaceStub(it.slug, it.displayName, it.theme.logoUrl) }
                val toast =
                    if (call.request.queryParameters["deleted"] == "true") {
                        com.kauth.adapter.web.EnglishStrings.TOAST_WORKSPACE_DELETED
                    } else {
                        null
                    }
                call.respondHtml(
                    HttpStatusCode.OK,
                    AdminView.workspaceListPage(workspaces, wsPairs, session.username, toastMessage = toast),
                )
            }

            if (backupImporterService != null && backupEncryptionPort != null) {
                adminBackupImportRoutes(
                    tenantRepository = tenantRepository,
                    backupImporterService = backupImporterService,
                    backupEncryptionPort = backupEncryptionPort,
                    currentSchemaVersion = flywaySchemaVersion,
                    maxImportBodyBytes = maxImportBodyBytes,
                    auditLogPort = auditLogPort,
                )
            }

            get("/new") {
                val session = call.sessions.get<AdminSession>()!!
                val wsPairs =
                    tenantRepository.findAll().map {
                        WorkspaceStub(it.slug, it.displayName, it.theme.logoUrl)
                    }
                call.respondHtml(
                    HttpStatusCode.OK,
                    AdminView.createWorkspacePage(loggedInAs = session.username, allWorkspaces = wsPairs),
                )
            }

            post {
                val session = call.sessions.get<AdminSession>()!!
                val params = call.receiveParameters()
                val slug = params["slug"]?.trim()?.lowercase() ?: ""
                val displayName = params["displayName"]?.trim() ?: ""
                val issuerUrl = params["issuerUrl"]?.trim()?.takeIf { it.isNotBlank() }
                val prefill =
                    WorkspacePrefill(
                        slug = slug,
                        displayName = displayName,
                        issuerUrl = issuerUrl ?: "",
                        registrationEnabled = params["registrationEnabled"] == "true",
                        emailVerificationRequired = params["emailVerificationRequired"] == "true",
                    )
                val created =
                    workspaceCreation.create(
                        slug = slug,
                        displayName = displayName,
                        issuerUrl = issuerUrl,
                        registrationEnabled = prefill.registrationEnabled,
                        emailVerificationRequired = prefill.emailVerificationRequired,
                        actor = call.adminActor(),
                    )
                when (val result = created) {
                    is AdminResult.Failure -> {
                        val wsPairs =
                            tenantRepository.findAll().map {
                                WorkspaceStub(it.slug, it.displayName, it.theme.logoUrl)
                            }
                        return@post call.respondHtml(
                            HttpStatusCode.UnprocessableEntity,
                            AdminView.createWorkspacePage(
                                loggedInAs = session.username,
                                allWorkspaces = wsPairs,
                                error = result.error.message,
                                prefill = prefill,
                            ),
                        )
                    }
                    is AdminResult.Success -> call.respondRedirect("/admin/workspaces/$slug")
                }
            }

            // -----------------------------------------------------------
            // Per-workspace routes
            // -----------------------------------------------------------

            route("/{slug}") {
                // Resolve workspace + sidebar pairs once per request
                val workspaceResolverPlugin =
                    createRouteScopedPlugin("WorkspaceResolverPlugin") {
                        onCall { call ->
                            // `onCall` hooks do not short-circuit. When the session guard above
                            // responds with a redirect to the login page, this still runs — and
                            // appending a cookie to an already-committed response throws under
                            // Netty, so the caller gets a 500 instead of the redirect (#124).
                            if (call.response.isCommitted) return@onCall
                            val slug =
                                call.parameters["slug"]
                                    ?: return@onCall call.respond(HttpStatusCode.BadRequest)
                            val workspace =
                                tenantRepository.findBySlug(slug)
                                    ?: return@onCall call.respond(HttpStatusCode.NotFound)
                            val wsPairs =
                                tenantRepository.findAll().map {
                                    WorkspaceStub(it.slug, it.displayName, it.theme.logoUrl)
                                }
                            call.attributes.put(WorkspaceAttr, workspace)
                            call.attributes.put(WsPairsAttr, wsPairs)
                            // Remember last-visited workspace for the /admin redirect
                            call.response.cookies.append(
                                "kotauth_last_ws",
                                slug,
                                path = "/admin",
                                maxAge = 86400 * 30L,
                            )
                        }
                    }
                install(workspaceResolverPlugin)

                get { call.respondOverviewPage(workspaceOverviewService, identityProviderRepository) }

                adminSettingsRoutes(
                    accountService = accountService,
                    workspaceSettingsService = workspaceSettingsService,
                    adminUserService = adminUserService,
                    userRepository = userRepository,
                    identityProviderRepository = identityProviderRepository,
                    identityProviderService =
                        identityProviderService
                            ?: identityProviderRepository?.let {
                                com.kauth.domain.service
                                    .IdentityProviderService(it, tenantRepository)
                            },
                    mfaRepository = mfaRepository,
                    translationPort = translationPort,
                    webAuthnCredentialRepository = webAuthnCredentialRepository,
                    securityMethodsService = securityMethodsService,
                    auditLogRepository = auditLogRepository,
                    identityProviderProbeService = identityProviderProbeService,
                    baseUrl = baseUrl,
                    workspaceDeletionService = workspaceDeletionService,
                    botCheckSettingsService = botCheckSettingsService,
                )
                adminBrandingRoutes(
                    workspaceSettingsService = workspaceSettingsService,
                    brandingPage = brandingPage,
                    applicationRepository = applicationRepository,
                    identityProviderRepository = identityProviderRepository,
                    translationPort = translationPort,
                )

                // Sign-in methods lists the identity providers, so it takes their service.
                route("/authentication") {
                    signInMethodsRoutes(
                        workspaceSettingsService,
                        securityMethodsService,
                        identityProviderService
                            ?: identityProviderRepository?.let {
                                com.kauth.domain.service
                                    .IdentityProviderService(it, tenantRepository)
                            },
                        auditLogRepository,
                        mfaService,
                    )
                }

                adminLegacyRedirects()

                adminAuthenticationRoutes(
                    workspaceSettingsService = workspaceSettingsService,
                    sessionRepository = sessionRepository,
                    botCheckSettingsService = botCheckSettingsService,
                    mfaService = mfaService,
                    baseUrl = baseUrl,
                )

                adminApplicationRoutes(
                    applicationManagementService = applicationManagementService,
                    applicationRepository = applicationRepository,
                    roleGroupService = roleGroupService,
                    corsPort = corsPort,
                    resourceServerService = resourceServerService,
                    flash = flash,
                )

                if (brandingAssetService != null) {
                    adminImageUploadRoutes(
                        brandingAssetService = brandingAssetService,
                        uploadRateLimiter = imageUploadRateLimiter,
                        applicationRepository = applicationRepository,
                        brandingPageRenderer = brandingPage,
                    )
                }

                adminUserRoutes(
                    accountService = accountService,
                    adminUserService = adminUserService,
                    roleGroupService = roleGroupService,
                    sessionRepository = sessionRepository,
                    userAttributeService = userAttributeService,
                    claimMapperService = claimMapperService,
                    impersonationService = impersonationService,
                    userRepository = userRepository,
                    auditLogRepository = auditLogRepository,
                    webAuthnService = webAuthnService,
                    mfaService = mfaService,
                    auditLogPort = auditLogPort,
                    socialAccountRepository = socialAccountRepository,
                    consentService = consentService,
                    linkedIdentityService = linkedIdentityService,
                    flash = flash,
                )

                adminSessionAuditRoutes(
                    sessionRepository = sessionRepository,
                    auditLogSearch = auditLogSearch,
                    adminUserService = adminUserService,
                )

                adminRbacRoutes(
                    roleGroupService = roleGroupService,
                    applicationRepository = applicationRepository,
                    userRepository = userRepository,
                )

                adminApiKeyRoutes(
                    apiKeyService = apiKeyService,
                )

                adminScimRoutes(
                    apiKeyService = apiKeyService,
                    baseUrl = baseUrl,
                    flash = flash,
                )

                adminWebhookRoutes(
                    webhookService = webhookService,
                    webhookEndpointService = webhookEndpointService,
                    flash = flash,
                )

                if (keyRotationService != null && tenantKeyRepository != null) {
                    adminKeyRotationRoutes(
                        keyRotationService = keyRotationService,
                        tenantKeyRepository = tenantKeyRepository,
                    )
                }

                adminClaimMapperRoutes(
                    claimMapperService = claimMapperService,
                )

                if (resourceServerService != null) {
                    adminResourceServerRoutes(resourceServerService)
                }

                if (backupExporterService != null && backupEncryptionPort != null) {
                    adminBackupExportRoutes(
                        tenantRepository = tenantRepository,
                        backupExporterService = backupExporterService,
                        backupEncryptionPort = backupEncryptionPort,
                        appInfo = appInfo,
                        currentSchemaVersion = flywaySchemaVersion,
                        auditLogPort = auditLogPort,
                    )
                }
            }
        }
    }
}

/** The workspace Overview, with the toast a backup import redirects here with (`?saved=imported`). */
private suspend fun ApplicationCall.respondOverviewPage(
    service: WorkspaceOverviewService,
    identityProviders: IdentityProviderRepository?,
) {
    val session = sessions.get<AdminSession>()!!
    val workspace = attributes[WorkspaceAttr]
    val query = request.queryParameters
    val toast =
        if (query["saved"] == "imported") {
            com.kauth.adapter.web.EnglishStrings.toastBackupImported(
                rewrites = query["rewrites"]?.toIntOrNull() ?: 0,
                newSubjects = query["newsubjects"]?.toIntOrNull() ?: 0,
                clearedImages = query["clearedimages"]?.toIntOrNull() ?: 0,
            )
        } else {
            null
        }
    respondHtml(
        HttpStatusCode.OK,
        AdminView.workspaceDetailPage(
            workspace = workspace,
            allWorkspaces = attributes[WsPairsAttr],
            overview = service.overview(workspace, Instant.now()),
            loggedInAs = session.username,
            identityProviders = identityProviders?.findAllByTenant(workspace.id).orEmpty(),
            toastMessage = toast,
        ),
    )
}
