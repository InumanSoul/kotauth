package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.BotCheckPatch
import com.kauth.domain.model.BotCheckProvider
import com.kauth.domain.model.DEFAULT_OIDC_SCOPES
import com.kauth.domain.model.LoginLayout
import com.kauth.domain.model.PortalLayout
import com.kauth.domain.model.ProviderKey
import com.kauth.domain.model.ProviderKind
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WorkspaceSettingsUpdate
import com.kauth.domain.port.AuditLogRepository
import com.kauth.domain.port.IdentityProviderRepository
import com.kauth.domain.port.MfaRepository
import com.kauth.domain.port.TranslationPort
import com.kauth.domain.port.UserRepository
import com.kauth.domain.service.AdminAccountService
import com.kauth.domain.service.AdminError
import com.kauth.domain.service.AdminResult
import com.kauth.domain.service.BotCheckSettingsService
import com.kauth.domain.service.IdentityProviderProbeService
import com.kauth.domain.service.IdentityProviderService
import com.kauth.domain.service.SMTP_PORT_RANGE
import com.kauth.domain.service.WorkspaceDeletionService
import com.kauth.domain.service.WorkspaceSettingsService
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.log
import io.ktor.server.html.respondHtml
import io.ktor.server.plugins.origin
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessions

fun Route.adminSettingsRoutes(
    accountService: AdminAccountService,
    workspaceSettingsService: WorkspaceSettingsService,
    adminUserService: com.kauth.domain.service.AdminUserService,
    userRepository: UserRepository,
    identityProviderRepository: IdentityProviderRepository?,
    identityProviderService: IdentityProviderService?,
    mfaRepository: MfaRepository?,
    translationPort: TranslationPort,
    webAuthnCredentialRepository: com.kauth.domain.port.WebAuthnCredentialRepository? = null,
    securityMethodsService: com.kauth.domain.service.SecurityMethodsService? = null,
    auditLogRepository: AuditLogRepository? = null,
    identityProviderProbeService: IdentityProviderProbeService? = null,
    baseUrl: String = "",
    workspaceDeletionService: WorkspaceDeletionService? = null,
    botCheckSettingsService: BotCheckSettingsService? = null,
) {
    // -------------------------------------------------------------------
    // General workspace settings
    // -------------------------------------------------------------------

    get("/settings") {
        val session = call.sessions.get<AdminSession>()!!
        call.respondHtml(
            HttpStatusCode.OK,
            AdminView.workspaceSettingsPage(
                call.attributes[WorkspaceAttr],
                call.attributes[WsPairsAttr],
                session.username,
                saved = call.request.queryParameters["saved"] == "true",
            ),
        )
    }

    post("/settings") {
        val session = call.sessions.get<AdminSession>()!!
        val workspace = call.attributes[WorkspaceAttr]
        val params = call.receiveParameters()
        val rawAccess = params["tokenExpirySeconds"]?.trim().orEmpty()
        val rawRefresh = params["refreshTokenExpirySeconds"]?.trim().orEmpty()
        val access = rawAccess.toLongOrNull()
        val refresh = rawRefresh.toLongOrNull()
        val values =
            WorkspaceSettingsUpdate.from(workspace).copy(
                displayName = params["displayName"]?.trim() ?: "",
                issuerUrl = params["issuerUrl"]?.trim()?.takeIf { it.isNotBlank() },
                publicBaseUrl = params["publicBaseUrl"]?.trim()?.takeIf { it.isNotBlank() },
                tokenExpirySeconds = access ?: workspace.tokenExpirySeconds,
                refreshTokenExpirySeconds = refresh ?: workspace.refreshTokenExpirySeconds,
                corsAllowCredentials = params.switch("corsAllowCredentials"),
            )
        // A lifetime the form could not parse is refused, never swapped for a default.
        val unparsed = access == null || refresh == null
        val lifetimeError = if (unparsed) null else lifetimeError(values)
        // General stays strict: a lifetime with an inline error is refused here even when unchanged.
        val refusal =
            when {
                unparsed -> EnglishStrings.GENERAL_LIFETIME_INVALID
                lifetimeError?.second == EnglishStrings.GENERAL_LIFETIME_ORDER ->
                    EnglishStrings.GENERAL_LIFETIME_ORDER_REFUSED
                lifetimeError != null -> lifetimeError.second
                else -> null
            }
        call.saveWorkspaceSettings(
            workspaceSettingsService,
            values,
            savedUrl = "/admin/workspaces/${workspace.slug}/settings?saved=true",
            refusal = refusal,
        ) { error ->
            AdminView.workspaceSettingsPage(
                workspace,
                call.attributes[WsPairsAttr],
                session.username,
                values,
                error,
                typedLifetimes = (rawAccess to rawRefresh).takeIf { unparsed },
                lifetimeError = lifetimeError,
            )
        }
    }

    // -------------------------------------------------------------------
    // Account portal
    // -------------------------------------------------------------------

    get("/settings/account-portal") {
        val session = call.sessions.get<AdminSession>()!!
        val workspace = call.attributes[WorkspaceAttr]
        call.respondHtml(
            HttpStatusCode.OK,
            AdminView.accountPortalPage(
                workspace,
                call.attributes[WsPairsAttr],
                session.username,
                portalUrl = "${workspace.publicOrigin(baseUrl)}/t/${workspace.slug}/account",
                saved = call.request.queryParameters["saved"] == "true",
            ),
        )
    }

    post("/settings/account-portal") {
        val session = call.sessions.get<AdminSession>()!!
        val workspace = call.attributes[WorkspaceAttr]
        val params = call.receiveParameters()
        val layoutRaw = params["portalLayout"]
        val layout = layoutRaw?.let { raw -> PortalLayout.entries.firstOrNull { it.name == raw } }
        val usernameChange = params.switch("usernameChangeEnabled")
        call.saveWorkspaceSettings(
            workspaceSettingsService,
            WorkspaceSettingsUpdate.from(workspace).copy(usernameChangeEnabled = usernameChange),
            savedUrl = "/admin/workspaces/${workspace.slug}/settings/account-portal?saved=true",
            refusal = EnglishStrings.ACCOUNT_PORTAL_LAYOUT_INVALID.takeIf { layoutRaw != null && layout == null },
            afterSave = {
                layout?.let {
                    workspaceSettingsService.updatePortalLayout(
                        workspace.slug,
                        it,
                        call.adminActor(),
                    )
                }
            },
        ) { error ->
            AdminView.accountPortalPage(
                workspace,
                call.attributes[WsPairsAttr],
                session.username,
                portalUrl = "${workspace.publicOrigin(baseUrl)}/t/${workspace.slug}/account",
                layout = layout ?: workspace.portalConfig.layout,
                usernameChange = usernameChange,
                error = error,
            )
        }
    }

    // -------------------------------------------------------------------
    // Register-page bot check (Sign-up page)
    // -------------------------------------------------------------------

    if (botCheckSettingsService != null) {
        post("/settings/bot-check") {
            val session = call.sessions.get<AdminSession>()!!
            val workspace = call.attributes[WorkspaceAttr]
            val params = call.receiveParameters()
            val providerRaw = params["provider"]
            val provider =
                BotCheckProvider.parseOrNull(providerRaw)
            val patch =
                BotCheckPatch(
                    enabled = params["enabled"] == "true",
                    provider = provider,
                    siteKey = params["siteKey"].orEmpty(),
                    secretKey = params["secretKey"],
                    failOpen = params["failOpen"] == "true",
                )
            val result =
                if (providerRaw != null && provider == null) {
                    AdminResult.Failure(AdminError.Validation("Unknown bot check provider."))
                } else {
                    botCheckSettingsService.update(workspace.id, patch, actor = call.adminActor())
                }
            when (result) {
                is AdminResult.Success ->
                    call.respondRedirect(
                        "/admin/workspaces/${workspace.slug}/authentication/sign-up?saved=true",
                    )
                is AdminResult.Failure ->
                    call.respondHtml(
                        HttpStatusCode.UnprocessableEntity,
                        AdminView.signUpPage(
                            workspace,
                            call.attributes[WsPairsAttr],
                            session.username,
                            error = result.error.message,
                        ),
                    )
            }
        }
    }

    // -------------------------------------------------------------------
    // Delete the workspace (General settings → Danger zone)
    // -------------------------------------------------------------------

    if (workspaceDeletionService != null) {
        post("/settings/delete") {
            val session = call.sessions.get<AdminSession>()!!
            val workspace = call.attributes[WorkspaceAttr]
            val params = call.receiveParameters()
            val result =
                workspaceDeletionService.delete(
                    slug = workspace.slug,
                    confirmSlug = params["confirmSlug"]?.trim(),
                    actor =
                        WorkspaceDeletionService.Actor(
                            via = "console",
                            userId = UserId(session.userId),
                            ipAddress = call.request.origin.remoteAddress,
                            userAgent = call.request.headers["User-Agent"],
                        ),
                )
            when (result) {
                is AdminResult.Success -> {
                    call.application.log.info(
                        "Workspace '{}' deleted by {} ({} sessions revoked)",
                        workspace.slug,
                        session.username,
                        result.value.sessionsRevoked,
                    )
                    call.respondRedirect("/admin/workspaces?deleted=true")
                }
                is AdminResult.Failure ->
                    call.respondHtml(
                        HttpStatusCode.UnprocessableEntity,
                        AdminView.workspaceSettingsPage(
                            workspace,
                            call.attributes[WsPairsAttr],
                            session.username,
                            error = result.error.message,
                            deleteTyped = params["confirmSlug"].orEmpty(),
                        ),
                    )
            }
        }
    }

    // -------------------------------------------------------------------
    // Email delivery (SMTP)
    // -------------------------------------------------------------------

    get("/settings/email") {
        val session = call.sessions.get<AdminSession>()!!
        val workspace = call.attributes[WorkspaceAttr]
        val wsPairs = call.attributes[WsPairsAttr]
        val savedParam = call.request.queryParameters["saved"]
        call.respondHtml(
            HttpStatusCode.OK,
            AdminView.smtpSettingsPage(workspace, wsPairs, session.username, savedParam = savedParam),
        )
    }

    post("/settings/email") {
        val session = call.sessions.get<AdminSession>()!!
        val workspace = call.attributes[WorkspaceAttr]
        val slug = workspace.slug
        val params = call.receiveParameters()
        val values =
            SmtpFormValues(
                enabled = params.switch("smtpEnabled"),
                host = params["smtpHost"]?.trim().orEmpty(),
                port = params["smtpPort"]?.trim().orEmpty(),
                tls = params.switch("smtpTlsEnabled"),
                username = params["smtpUsername"]?.trim().orEmpty(),
                fromAddress = params["smtpFromAddress"]?.trim().orEmpty(),
                fromName = params["smtpFromName"]?.trim().orEmpty(),
            )
        // A port that is not a valid port number is refused, never swapped for 587, enabled or not.
        val port = values.port.toIntOrNull()?.takeIf { it in SMTP_PORT_RANGE }
        val failure: String? =
            if (port == null) {
                EnglishStrings.EMAIL_DELIVERY_PORT_INVALID
            } else {
                (
                    accountService.updateSmtpConfig(
                        slug = slug,
                        smtpHost = values.host.takeIf { it.isNotBlank() },
                        smtpPort = port,
                        smtpUsername = values.username.takeIf { it.isNotBlank() },
                        smtpPassword = params["smtpPassword"]?.takeIf { it.isNotBlank() },
                        smtpFromAddress = values.fromAddress.takeIf { it.isNotBlank() },
                        smtpFromName = values.fromName.takeIf { it.isNotBlank() },
                        smtpTlsEnabled = values.tls,
                        smtpEnabled = values.enabled,
                        actor = call.adminActor(),
                    ) as? AdminResult.Failure
                )?.error?.message
            }
        if (failure == null) {
            call.respondRedirect("/admin/workspaces/$slug/settings/email?saved=true")
        } else {
            call.respondHtml(
                HttpStatusCode.UnprocessableEntity,
                AdminView.smtpSettingsPage(
                    workspace,
                    call.attributes[WsPairsAttr],
                    session.username,
                    error = failure,
                    values = values,
                ),
            )
        }
    }

    post("/settings/email/test") {
        val session = call.sessions.get<AdminSession>()!!
        val workspace = call.attributes[WorkspaceAttr]
        val slug = workspace.slug
        val adminUser =
            (
                adminUserService.getUser(
                    UserId(session.userId),
                    TenantId(session.tenantId),
                ) as? AdminResult.Success
            )?.value
        val recipientEmail = adminUser?.email ?: "${session.username}@localhost"
        when (val result = adminUserService.sendTestEmail(workspace.id, recipientEmail, call.adminActor())) {
            is AdminResult.Success ->
                call.respondRedirect("/admin/workspaces/$slug/settings/email?saved=test_sent")
            is AdminResult.Failure -> {
                val wsPairs = call.attributes[WsPairsAttr]
                call.respondHtml(
                    HttpStatusCode.UnprocessableEntity,
                    AdminView.smtpSettingsPage(
                        workspace,
                        wsPairs,
                        session.username,
                        error = result.error.message,
                    ),
                )
            }
        }
    }

    // -------------------------------------------------------------------
    // Identity Providers
    // -------------------------------------------------------------------

    // One validation point for both surfaces. The form used to write the repository directly,
    // so the REST API's rules (issuer required for OIDC, https-only URLs, an immutable key)
    // did not apply here; every write below now goes through the same service.
    val idpService = identityProviderService

    // Declared before the {provider} route so the literal segment wins the match.
    get("/settings/identity-providers/new") {
        val session = call.sessions.get<AdminSession>()!!
        val workspace = call.attributes[WorkspaceAttr]
        call.respondHtml(
            HttpStatusCode.OK,
            AdminView.identityProviderDetailPage(
                workspace = workspace,
                provider = null,
                existing = null,
                allWorkspaces = call.attributes[WsPairsAttr],
                loggedInAs = session.username,
                baseUrl = workspace.publicOrigin(baseUrl),
            ),
        )
    }

    // A provider gets its own page whether or not it is configured: the reserved keys are a
    // fixed set, so their page exists before anything is stored against it.
    get("/settings/identity-providers/{provider}") {
        val provName = call.parameters["provider"] ?: return@get call.respond(HttpStatusCode.BadRequest)
        val provider =
            ProviderKey.of(provName)
                ?: return@get call.respond(HttpStatusCode.NotFound)
        val session = call.sessions.get<AdminSession>()!!
        val workspace = call.attributes[WorkspaceAttr]
        val existing = idpService?.get(workspace.id, provider)
        // An unconfigured key that is not one of the built-ins has no page to show.
        if (existing == null && provider !in ProviderKey.RESERVED) {
            return@get call.respondRedirect(
                "/admin/workspaces/${workspace.slug}/authentication/sign-in-methods#providers",
            )
        }
        call.respondHtml(
            HttpStatusCode.OK,
            AdminView.identityProviderDetailPage(
                workspace = workspace,
                provider = provider,
                existing = existing,
                allWorkspaces = call.attributes[WsPairsAttr],
                loggedInAs = session.username,
                saved = call.request.queryParameters["saved"] == "true",
                failures = auditLogRepository.recentSignInFailures(workspace.id)[provider].orEmpty(),
                baseUrl = workspace.publicOrigin(baseUrl),
            ),
        )
    }

    // The enable switch is its own write. As a checkbox in the edit form it looked like it
    // applied on click while doing nothing until a Save far below it.
    post("/settings/identity-providers/{provider}/enabled") {
        val provName = call.parameters["provider"] ?: return@post call.respond(HttpStatusCode.BadRequest)
        val provider =
            ProviderKey.of(provName)
                ?: return@post call.respond(HttpStatusCode.BadRequest)
        val service =
            idpService ?: return@post call.respond(
                HttpStatusCode.NotImplemented,
                "Identity provider repository not configured",
            )
        val workspace = call.attributes[WorkspaceAttr]
        val stored =
            service.get(workspace.id, provider)
                ?: return@post call.respond(HttpStatusCode.NotFound)
        val params = call.receiveParameters()
        val enabled = params["enabled"] == "true"
        val result =
            service.save(
                tenantId = workspace.id,
                key = provider,
                clientId = stored.clientId,
                clientSecret = null,
                kind = stored.kind,
                enabled = enabled,
                displayName = stored.displayName,
                issuer = stored.issuer,
                authorizationEndpoint = stored.authorizationEndpoint,
                tokenEndpoint = stored.tokenEndpoint,
                jwksUri = stored.jwksUri,
                scopes = stored.scopes,
                jitEnabled = stored.jitEnabled,
                trustEmailClaim = stored.trustEmailClaim,
                jitAllowedDomains = stored.jitAllowedDomains,
            )
        if (result is AdminResult.Failure) {
            return@post call.respondIdentityProviderError(
                service,
                provider,
                result.error.message,
                auditLogRepository,
                baseUrl,
            )
        }
        // The sign-in methods list has the same switch; a press there comes back there.
        val returnTo =
            if (params["from"] == "sign-in-methods") {
                "authentication/sign-in-methods?providerSaved=true#providers"
            } else {
                "settings/identity-providers/${provider.value}"
            }
        call.respondRedirect("/admin/workspaces/${workspace.slug}/$returnTo")
    }

    // Two entry points, one handler: the add form has no key in its URL yet, so it posts the
    // collection and names the key in the body.
    post("/settings/identity-providers") {
        val service =
            idpService ?: return@post call.respond(
                HttpStatusCode.NotImplemented,
                "Identity provider repository not configured",
            )
        val params = call.receiveParameters()
        val provName = params["providerKey"]?.trim() ?: ""
        val provider =
            ProviderKey.of(provName)
                ?: return@post call.respondIdentityProviderError(
                    service,
                    null,
                    EnglishStrings.IDP_KEY_INVALID,
                    auditLogRepository,
                    baseUrl,
                )
        call.saveIdentityProvider(service, provider, params, auditLogRepository, baseUrl)
    }

    post("/settings/identity-providers/{provider}") {
        val provName = call.parameters["provider"] ?: return@post call.respond(HttpStatusCode.BadRequest)
        // Any key the pattern accepts is configurable: the reserved two reach a compiled-in
        // adapter, everything else is brokered over OIDC.
        val provider =
            ProviderKey.of(provName)
                ?: return@post call.respond(HttpStatusCode.BadRequest, "Unsupported provider: $provName")

        val service =
            idpService ?: return@post call.respond(
                HttpStatusCode.NotImplemented,
                "Identity provider repository not configured",
            )
        call.saveIdentityProvider(service, provider, call.receiveParameters(), auditLogRepository, baseUrl)
    }

    // A read, not a write: it resolves the issuer so an operator can see the endpoints before a
    // person does. POST rather than GET only so a prefetch cannot fire an outbound fetch for them.
    post("/settings/identity-providers/{provider}/test-discovery") {
        val provName = call.parameters["provider"] ?: return@post call.respond(HttpStatusCode.BadRequest)
        val provider =
            ProviderKey.of(provName)
                ?: return@post call.respond(HttpStatusCode.BadRequest)
        val service =
            idpService ?: return@post call.respond(
                HttpStatusCode.NotImplemented,
                "Identity provider repository not configured",
            )
        val probeService =
            identityProviderProbeService ?: return@post call.respond(
                HttpStatusCode.NotImplemented,
                "OIDC discovery not configured",
            )
        val workspace = call.attributes[WorkspaceAttr]
        val stored =
            service.get(workspace.id, provider)
                ?: return@post call.respond(HttpStatusCode.NotFound)

        val session = call.sessions.get<AdminSession>()!!
        // Rendered on the provider's own page, so the result appears in the viewport the test
        // was triggered from rather than deep inside a list of every provider.
        call.respondHtml(
            HttpStatusCode.OK,
            AdminView.identityProviderDetailPage(
                workspace = workspace,
                provider = provider,
                existing = stored,
                allWorkspaces = call.attributes[WsPairsAttr],
                loggedInAs = session.username,
                failures = auditLogRepository.recentSignInFailures(workspace.id)[provider].orEmpty(),
                baseUrl = workspace.publicOrigin(baseUrl),
                probe = probeService.probe(stored),
            ),
        )
    }

    post("/settings/identity-providers/{provider}/delete") {
        val provName = call.parameters["provider"] ?: return@post call.respond(HttpStatusCode.BadRequest)
        val provider =
            ProviderKey.of(provName)
                ?: return@post call.respond(HttpStatusCode.BadRequest)
        val workspace = call.attributes[WorkspaceAttr]
        // A delete of a row that is already gone is what the operator asked for, so the
        // service's NotFound is not worth a page of its own.
        val result = idpService?.delete(workspace.id, provider)
        if (idpService != null && result is AdminResult.Failure && result.error !is AdminError.NotFound) {
            return@post call.respondIdentityProviderError(
                idpService,
                provider,
                result.error.message,
                auditLogRepository,
                baseUrl,
            )
        }
        call.respondRedirect(
            "/admin/workspaces/${workspace.slug}/authentication/sign-in-methods?deleted=true#providers",
        )
    }

    // -------------------------------------------------------------------
    // Branding
    // -------------------------------------------------------------------

    get("/settings/branding") {
        val session = call.sessions.get<AdminSession>()!!
        val workspace = call.attributes[WorkspaceAttr]
        val wsPairs = call.attributes[WsPairsAttr]
        val saved = call.request.queryParameters["saved"] == "true"
        call.respondHtml(
            HttpStatusCode.OK,
            AdminView.brandingPage(
                workspace,
                wsPairs,
                session.username,
                availableLocales = translationPort.availableLocales,
                saved = saved,
            ),
        )
    }

    post("/settings/branding") {
        val session = call.sessions.get<AdminSession>()!!
        val workspace = call.attributes[WorkspaceAttr]
        val slug = workspace.slug
        val params = call.receiveParameters()
        val rawLocale = params["themeDefaultLocale"]?.trim()?.lowercase()
        val resolvedLocale =
            rawLocale
                ?.takeIf { it.isNotBlank() && translationPort.availableLocales.contains(it) }
        val theme =
            TenantTheme(
                accentColor = params["themeAccentColor"]?.trim() ?: workspace.theme.accentColor,
                accentHoverColor = params["themeAccentHover"]?.trim() ?: workspace.theme.accentHoverColor,
                accentForeground = params["themeAccentForeground"]?.trim() ?: workspace.theme.accentForeground,
                bgDeep = params["themeBgDeep"]?.trim() ?: workspace.theme.bgDeep,
                surface = params["themeSurface"]?.trim() ?: workspace.theme.surface,
                fontFamily = params["themeFontFamily"]?.trim() ?: workspace.theme.fontFamily,
                bgInput = params["themeBgInput"]?.trim() ?: workspace.theme.bgInput,
                borderColor = params["themeBorderColor"]?.trim() ?: workspace.theme.borderColor,
                borderRadius = params["themeBorderRadius"]?.trim() ?: workspace.theme.borderRadius,
                textPrimary = params["themeTextPrimary"]?.trim() ?: workspace.theme.textPrimary,
                textMuted = params["themeTextMuted"]?.trim() ?: workspace.theme.textMuted,
                logoUrl = params.submittedImageUrl("themeLogoUrl", workspace.theme.logoUrl)?.takeIf { it.isNotBlank() },
                faviconUrl =
                    params.submittedImageUrl("themeFaviconUrl", workspace.theme.faviconUrl)?.takeIf { it.isNotBlank() },
                defaultLocale = resolvedLocale,
                loginLayout =
                    params["themeLoginLayout"]?.let {
                        runCatching { LoginLayout.valueOf(it.uppercase()) }.getOrNull()
                    } ?: workspace.theme.loginLayout,
                loginBackgroundUrl =
                    params
                        .submittedImageUrl("themeLoginBackgroundUrl", workspace.theme.loginBackgroundUrl)
                        ?.takeIf { it.isNotBlank() },
                loginTagline = params["themeLoginTagline"]?.trim()?.takeIf { it.isNotBlank() },
                errorColor = params["themeErrorColor"]?.trim() ?: workspace.theme.errorColor,
                successColor = params["themeSuccessColor"]?.trim() ?: workspace.theme.successColor,
                // A checkbox: absent from the form means off.
                showSignInApp = params["themeShowSignInApp"] == "true",
            )
        when (val result = workspaceSettingsService.updateTheme(slug, theme, call.adminActor())) {
            is AdminResult.Success -> {
                val existingBranding = workspace.emailBranding
                val emailBrandingResult =
                    workspaceSettingsService.updateEmailBranding(
                        slug,
                        existingBranding?.copy(
                            supportEmail = params["emailSupportEmail"]?.trim()?.takeIf { it.isNotBlank() },
                        ) ?: com.kauth.domain.model.TenantEmailBranding(
                            tenantId = workspace.id,
                            supportEmail = params["emailSupportEmail"]?.trim()?.takeIf { it.isNotBlank() },
                        ),
                        call.adminActor(),
                    )
                if (emailBrandingResult is AdminResult.Failure) {
                    val wsPairs = call.attributes[WsPairsAttr]
                    call.respondHtml(
                        HttpStatusCode.UnprocessableEntity,
                        AdminView.brandingPage(
                            workspace,
                            wsPairs,
                            session.username,
                            availableLocales = translationPort.availableLocales,
                            error = emailBrandingResult.error.message,
                        ),
                    )
                } else {
                    call.respondRedirect("/admin/workspaces/$slug/settings/branding?saved=true")
                }
            }
            is AdminResult.Failure -> {
                val wsPairs = call.attributes[WsPairsAttr]
                call.respondHtml(
                    HttpStatusCode.UnprocessableEntity,
                    AdminView.brandingPage(
                        workspace,
                        wsPairs,
                        session.username,
                        availableLocales = translationPort.availableLocales,
                        error = result.error.message,
                    ),
                )
            }
        }
    }

    // Sign-in methods lists the identity providers, so it is wired here, beside their service.
    route("/authentication") {
        signInMethodsRoutes(workspaceSettingsService, securityMethodsService, idpService, auditLogRepository)
    }
}

/**
 * The one identity-provider write the admin UI performs. Both the add form and a provider's
 * own edit form land here, so the service's rules reach every write from this surface.
 */
private suspend fun ApplicationCall.saveIdentityProvider(
    service: IdentityProviderService,
    provider: ProviderKey,
    params: io.ktor.http.Parameters,
    auditLogRepository: AuditLogRepository?,
    baseUrl: String,
) {
    val workspace = attributes[WorkspaceAttr]
    val existing = service.get(workspace.id, provider)
    val kind =
        params["kind"]?.trim()?.lowercase()?.let { ProviderKind.of(it) }
            ?: existing?.kind
            ?: if (provider in ProviderKey.RESERVED) ProviderKind.OAUTH2 else ProviderKind.OIDC

    val result =
        service.save(
            tenantId = workspace.id,
            key = provider,
            clientId = params["clientId"] ?: "",
            clientSecret = params["clientSecret"],
            kind = kind,
            enabled = params["enabled"] == "true",
            displayName = params["displayName"],
            issuer = params["issuer"],
            authorizationEndpoint = params["authorizationEndpoint"],
            tokenEndpoint = params["tokenEndpoint"],
            jwksUri = params["jwksUri"],
            scopes = params["scopes"] ?: existing?.scopes ?: DEFAULT_OIDC_SCOPES,
            jitEnabled = params["jitEnabled"] == "true",
            trustEmailClaim = params["trustEmailClaim"] == "true",
            // The ticked chips are the list. An unticked chip is a removal, so falling back to
            // what the row already held would make the empty list unreachable from the form —
            // and the empty list is precisely how an operator switches auto-creation off.
            jitAllowedDomains = params.allowedDomains(),
        )

    when (result) {
        is AdminResult.Success ->
            respondRedirect(
                "/admin/workspaces/${workspace.slug}/settings/identity-providers/${provider.value}?saved=true",
            )
        is AdminResult.Failure ->
            respondIdentityProviderError(service, provider, result.error.message, auditLogRepository, baseUrl)
    }
}

/**
 * Re-renders the failing provider's own page with [error] at 422.
 *
 * [provider] is null when the key itself was rejected, which can only happen on the add form.
 * Rendering on the provider's page is what makes the message unambiguous: it used to appear once
 * at the top of a page listing every provider, naming none of them.
 */
private suspend fun ApplicationCall.respondIdentityProviderError(
    service: IdentityProviderService,
    provider: ProviderKey?,
    error: String,
    auditLogRepository: AuditLogRepository?,
    baseUrl: String,
) {
    val workspace = attributes[WorkspaceAttr]
    respondHtml(
        HttpStatusCode.UnprocessableEntity,
        AdminView.identityProviderDetailPage(
            workspace = workspace,
            provider = provider,
            existing = provider?.let { service.get(workspace.id, it) },
            allWorkspaces = attributes[WsPairsAttr],
            loggedInAs = sessions.get<AdminSession>()!!.username,
            error = error,
            failures = provider?.let { auditLogRepository.recentSignInFailures(workspace.id)[it] }.orEmpty(),
            baseUrl = workspace.publicOrigin(baseUrl),
        ),
    )
}

/**
 * The allowed domains one submit of the provider form asks for: every chip still ticked, plus the
 * one typed into the add field.
 *
 * Nothing is normalised here on purpose — [IdentityProviderService] trims, lower-cases, drops
 * empties and de-duplicates on write, and a second normaliser in the adapter is a second set of
 * rules to drift from the first.
 */
private fun io.ktor.http.Parameters.allowedDomains(): List<String> =
    getAll("jitAllowedDomains").orEmpty() + listOfNotNull(this["jitAllowedDomainToAdd"])

/**
 * The brokered sign-in failures this workspace has recorded lately, grouped by provider.
 *
 * One tenant-scoped read for the whole page: a per-card query would be one round trip per provider
 * for a panel that is usually empty.
 */
internal fun AuditLogRepository?.recentSignInFailures(tenantId: TenantId) =
    this
        ?.findByTenant(
            tenantId = tenantId,
            eventType = AuditEventType.SOCIAL_LOGIN_FAILED,
            limit = RECENT_SIGN_IN_FAILURES,
        )?.groupSignInFailuresByProvider()
        .orEmpty()

/** Read across every provider, then trimmed per provider by the view. */
private const val RECENT_SIGN_IN_FAILURES = 200

/** The lifetime field a General save would fail on and its inline message, or null. */
private fun lifetimeError(values: WorkspaceSettingsUpdate): Pair<String, String>? =
    when {
        values.tokenExpirySeconds < MIN_LIFETIME_SECONDS ->
            "tokenExpirySeconds" to EnglishStrings.GENERAL_LIFETIME_MIN
        values.refreshTokenExpirySeconds < MIN_LIFETIME_SECONDS ->
            "refreshTokenExpirySeconds" to EnglishStrings.GENERAL_LIFETIME_MIN
        values.refreshTokenExpirySeconds <= values.tokenExpirySeconds ->
            "refreshTokenExpirySeconds" to EnglishStrings.GENERAL_LIFETIME_ORDER
        else -> null
    }

private const val MIN_LIFETIME_SECONDS = 60L
