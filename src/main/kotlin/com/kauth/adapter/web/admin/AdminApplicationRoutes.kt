package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AccessType
import com.kauth.domain.model.AdminActor
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.RoleId
import com.kauth.domain.model.RoleScope
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.CorsPort
import com.kauth.domain.service.AdminResult
import com.kauth.domain.service.ApplicationManagementService
import com.kauth.domain.service.ConsentService
import com.kauth.domain.service.RoleGroupService
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.html.respondHtml
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessions

fun Route.adminApplicationRoutes(
    applicationManagementService: ApplicationManagementService,
    applicationRepository: ApplicationRepository,
    roleGroupService: RoleGroupService,
    corsPort: CorsPort? = null,
    resourceServerService: com.kauth.domain.service.ResourceServerService? = null,
    flash: FlashCookies,
) {
    route("/applications") {
        get {
            val session = call.sessions.get<AdminSession>()!!
            val workspace = call.attributes[WorkspaceAttr]
            val wsPairs = call.attributes[WsPairsAttr]
            val apps = applicationRepository.findByTenantId(workspace.id)
            val toast = EnglishStrings.TOAST_APP_DELETED.takeIf { call.request.queryParameters["saved"] == "deleted" }
            call.respondHtml(
                HttpStatusCode.OK,
                AdminView.applicationsListPage(workspace, wsPairs, apps, session.username, toast),
            )
        }

        get("/new") {
            val session = call.sessions.get<AdminSession>()!!
            val workspace = call.attributes[WorkspaceAttr]
            val wsPairs = call.attributes[WsPairsAttr]
            call.respondHtml(
                HttpStatusCode.OK,
                AdminView.createApplicationPage(workspace, wsPairs, session.username),
            )
        }

        post {
            val session = call.sessions.get<AdminSession>()!!
            val workspace = call.attributes[WorkspaceAttr]
            val slug = workspace.slug
            val params = call.receiveParameters()
            val clientId = params["clientId"]?.trim()?.lowercase() ?: ""
            val name = params["name"]?.trim() ?: ""
            val desc = params["description"]?.trim()?.takeIf { it.isNotBlank() }
            val accessType = params["accessType"]?.trim() ?: "public"
            val redirectUris =
                params["redirectUris"]
                    ?.lines()
                    ?.map { it.trim() }
                    ?.filter { it.isNotBlank() } ?: emptyList()
            // Dropping unrecognized values here is safe: these are checkboxes this same
            // server rendered, so an unrecognized value can only come from a tampered
            // request, not an operator's honest selection (unlike the REST API, where a
            // caller-supplied grant list must be validated strictly).
            val grantTypes =
                params
                    .getAll("grantTypes")
                    .orEmpty()
                    .mapNotNull { GrantType.fromValue(it) }
                    .toSet()
            val audience = params["audience"]
            val prefill =
                ApplicationPrefill(
                    clientId = clientId,
                    name = name,
                    description = desc ?: "",
                    accessType = accessType,
                    redirectUris = params["redirectUris"] ?: "",
                    grantTypes = grantTypes,
                    audience = audience ?: "",
                    consentRequired = params["consentRequired"] == "true",
                )
            when (
                val result =
                    applicationManagementService.createApplication(
                        tenantId = workspace.id,
                        clientId = clientId,
                        name = name,
                        description = desc,
                        accessType = accessType,
                        redirectUris = redirectUris,
                        grantTypes = grantTypes,
                        audience = audience,
                        consentRequired = params["consentRequired"] == "true",
                        actor = call.adminActor(),
                    )
            ) {
                is AdminResult.Failure -> {
                    val wsPairs = call.attributes[WsPairsAttr]
                    call.respondHtml(
                        HttpStatusCode.UnprocessableEntity,
                        AdminView.createApplicationPage(
                            workspace,
                            wsPairs,
                            session.username,
                            error = result.error.message,
                            prefill = prefill,
                        ),
                    )
                }
                is AdminResult.Success -> {
                    val createdClientId = result.value.application.clientId
                    result.value.plaintextSecret?.let {
                        flash.put(call, clientSecretFlash(slug, createdClientId), session.username, it)
                    }
                    call.respondRedirect("/admin/workspaces/$slug/applications/$createdClientId")
                }
            }
        }

        route("/{clientId}") {
            val detail =
                ApplicationDetailResponder(applicationManagementService, roleGroupService, resourceServerService)

            get {
                val workspace = call.attributes[WorkspaceAttr]
                val clientId =
                    call.parameters["clientId"] ?: return@get call.respond(HttpStatusCode.BadRequest)
                val app =
                    applicationRepository.findByClientId(workspace.id, clientId)
                        ?: return@get call.respond(HttpStatusCode.NotFound)
                val session = call.sessions.get<AdminSession>()!!
                // Only a plain page view takes the one-time secret; a 422 re-render leaves it alone.
                val newSecret = flash.take(call, clientSecretFlash(workspace.slug, clientId), session.username)
                detail.respond(call, app, newSecret = newSecret)
            }

            post("/redirect-uris") {
                val workspace = call.attributes[WorkspaceAttr]
                val clientId =
                    call.parameters["clientId"] ?: return@post call.respond(HttpStatusCode.BadRequest)
                val app =
                    applicationRepository.findByClientId(workspace.id, clientId)
                        ?: return@post call.respond(HttpStatusCode.NotFound)
                val uri = call.receiveParameters()["uri"]?.trim().orEmpty()
                when {
                    uri.isEmpty() -> detail.refuseRedirectUri(call, app, EnglishStrings.APP_REDIRECT_URI_REQUIRED, uri)
                    uri in app.redirectUris -> call.respondRedirect(redirectUrisAnchor(workspace.slug, clientId))
                    else -> detail.saveRedirectUris(call, app, app.redirectUris + uri, draft = uri)
                }
            }

            post("/redirect-uris/remove") {
                val workspace = call.attributes[WorkspaceAttr]
                val clientId =
                    call.parameters["clientId"] ?: return@post call.respond(HttpStatusCode.BadRequest)
                val app =
                    applicationRepository.findByClientId(workspace.id, clientId)
                        ?: return@post call.respond(HttpStatusCode.NotFound)
                val uri = call.receiveParameters()["uri"]?.trim().orEmpty()
                if (uri !in app.redirectUris) {
                    return@post call.respondRedirect(redirectUrisAnchor(workspace.slug, clientId))
                }
                detail.saveRedirectUris(call, app, app.redirectUris - uri, draft = null)
            }

            get("/delete") {
                val workspace = call.attributes[WorkspaceAttr]
                val clientId =
                    call.parameters["clientId"] ?: return@get call.respond(HttpStatusCode.BadRequest)
                val app =
                    applicationRepository.findByClientId(workspace.id, clientId)
                        ?: return@get call.respond(HttpStatusCode.NotFound)
                detail.respondDeletePage(call, app, HttpStatusCode.OK)
            }

            post("/delete") {
                val workspace = call.attributes[WorkspaceAttr]
                val clientId =
                    call.parameters["clientId"] ?: return@post call.respond(HttpStatusCode.BadRequest)
                val app =
                    applicationRepository.findByClientId(workspace.id, clientId)
                        ?: return@post call.respond(HttpStatusCode.NotFound)
                val typed = call.receiveParameters()["confirmClientId"]?.trim().orEmpty()
                if (typed != app.clientId) {
                    return@post detail.respondDeletePage(
                        call,
                        app,
                        HttpStatusCode.UnprocessableEntity,
                        error = EnglishStrings.APP_DELETE_MISMATCH,
                        typed = typed,
                    )
                }
                when (
                    val result =
                        applicationManagementService.deleteApplication(
                            app.id,
                            workspace.id,
                            call.adminActor(),
                        )
                ) {
                    is AdminResult.Success ->
                        call.respondRedirect("/admin/workspaces/${workspace.slug}/applications?saved=deleted")
                    is AdminResult.Failure ->
                        detail.respondDeletePage(
                            call,
                            app,
                            HttpStatusCode.UnprocessableEntity,
                            error = result.error.message,
                            typed = typed,
                        )
                }
            }

            get("/edit") {
                val session = call.sessions.get<AdminSession>()!!
                val workspace = call.attributes[WorkspaceAttr]
                val clientId =
                    call.parameters["clientId"] ?: return@get call.respond(HttpStatusCode.BadRequest)
                val app =
                    applicationRepository.findByClientId(workspace.id, clientId)
                        ?: return@get call.respond(HttpStatusCode.NotFound)
                val wsPairs = call.attributes[WsPairsAttr]
                call.respondHtml(
                    HttpStatusCode.OK,
                    AdminView.editApplicationPage(workspace, app, wsPairs, session.username),
                )
            }

            post("/edit") {
                val session = call.sessions.get<AdminSession>()!!
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                val clientId =
                    call.parameters["clientId"] ?: return@post call.respond(HttpStatusCode.BadRequest)
                val app =
                    applicationRepository.findByClientId(workspace.id, clientId)
                        ?: return@post call.respond(HttpStatusCode.NotFound)
                val params = call.receiveParameters()
                val name = params["name"]?.trim() ?: ""
                val desc = params["description"]?.trim()?.takeIf { it.isNotBlank() }
                val accessType = params["accessType"]?.trim() ?: app.accessType.value
                val redirectUris =
                    params["redirectUris"]
                        ?.lines()
                        ?.map { it.trim() }
                        ?.filter { it.isNotBlank() } ?: emptyList()
                // See the comment on the create-form grantTypes parsing above: dropping
                // unrecognized values is safe here because they come from server-rendered
                // checkboxes, not an untrusted caller-supplied list.
                val grantTypes =
                    params
                        .getAll("grantTypes")
                        .orEmpty()
                        .mapNotNull { GrantType.fromValue(it) }
                        .toSet()
                val launcherUrl = params["launcherUrl"]?.trim().orEmpty()
                val iconUrl = params.submittedImageUrl("iconUrl", app.iconUrl).orEmpty()
                val launcherVisible = params["launcherVisible"] == "true"
                val launcherDisplayOrder =
                    params["launcherDisplayOrder"]?.trim()?.toIntOrNull()?.coerceIn(0, 9999) ?: 0
                val audience = params["audience"]?.trim().orEmpty()
                val loginTagline = params["loginTagline"]?.trim().orEmpty()
                val brandColor = params["brandColor"]?.trim().orEmpty()
                // Blank clears the override (0); anything that is not a number fails the range check.
                val tokenExpiryOverride =
                    params["tokenExpiryOverride"]?.trim()?.let { if (it.isEmpty()) 0 else it.toIntOrNull() ?: -1 }
                when (
                    val result =
                        applicationManagementService.updateApplication(
                            appId = app.id,
                            tenantId = workspace.id,
                            name = name,
                            description = desc,
                            accessType = accessType,
                            redirectUris = redirectUris,
                            grantTypes = grantTypes,
                            launcherUrl = launcherUrl,
                            iconUrl = iconUrl,
                            launcherVisible = launcherVisible,
                            launcherDisplayOrder = launcherDisplayOrder,
                            audience = audience,
                            tokenExpiryOverride = tokenExpiryOverride,
                            loginTagline = loginTagline,
                            brandColor = brandColor,
                            consentRequired =
                                (params["consentRequired"] == "true").takeUnless {
                                    ConsentService
                                        .isBuiltIn(app.clientId)
                                },
                            actor = call.adminActor(),
                        )
                ) {
                    is AdminResult.Success ->
                        call.respondRedirect("/admin/workspaces/$slug/applications/$clientId")
                    is AdminResult.Failure -> {
                        val wsPairs = call.attributes[WsPairsAttr]
                        call.respondHtml(
                            HttpStatusCode.UnprocessableEntity,
                            AdminView.editApplicationPage(
                                workspace,
                                app.copy(
                                    name = name,
                                    description = desc,
                                    accessType =
                                        AccessType.entries.firstOrNull { it.value == accessType } ?: app.accessType,
                                    redirectUris = redirectUris,
                                    grantTypes = grantTypes,
                                    launcherUrl = launcherUrl,
                                    iconUrl = iconUrl,
                                    launcherVisible = launcherVisible,
                                    launcherDisplayOrder = launcherDisplayOrder,
                                    audience = audience,
                                    tokenExpiryOverride = tokenExpiryOverride?.takeIf { it > 0 },
                                    loginTagline = loginTagline,
                                    brandColor = brandColor,
                                    consentRequired =
                                        if (ConsentService.isBuiltIn(app.clientId)) {
                                            app.consentRequired
                                        } else {
                                            params["consentRequired"] == "true"
                                        },
                                ),
                                wsPairs,
                                session.username,
                                error = result.error.message,
                                storedIconUrl = app.iconUrl,
                            ),
                        )
                    }
                }
            }

            post("/toggle") {
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                val clientId =
                    call.parameters["clientId"] ?: return@post call.respond(HttpStatusCode.BadRequest)
                val app =
                    applicationRepository.findByClientId(workspace.id, clientId)
                        ?: return@post call.respond(HttpStatusCode.NotFound)
                applicationManagementService.setApplicationEnabled(
                    app.id,
                    workspace.id,
                    !app.enabled,
                    call.adminActor(),
                )
                call.respondRedirect("/admin/workspaces/$slug/applications/$clientId")
            }

            post("/regenerate-secret") {
                val session = call.sessions.get<AdminSession>()!!
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                val clientId =
                    call.parameters["clientId"] ?: return@post call.respond(HttpStatusCode.BadRequest)
                val app =
                    applicationRepository.findByClientId(workspace.id, clientId)
                        ?: return@post call.respond(HttpStatusCode.NotFound)
                when (
                    val result =
                        applicationManagementService.regenerateClientSecret(
                            app.id,
                            workspace.id,
                            call.adminActor(),
                        )
                ) {
                    is AdminResult.Success -> {
                        flash.put(call, clientSecretFlash(slug, clientId), session.username, result.value)
                        call.respondRedirect("/admin/workspaces/$slug/applications/$clientId")
                    }
                    is AdminResult.Failure ->
                        call.respond(HttpStatusCode.BadRequest, result.error.message)
                }
            }

            post("/default-roles") {
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                val clientId =
                    call.parameters["clientId"] ?: return@post call.respond(HttpStatusCode.BadRequest)
                val app =
                    applicationRepository.findByClientId(workspace.id, clientId)
                        ?: return@post call.respond(HttpStatusCode.NotFound)
                val roleId =
                    call.receiveParameters()["roleId"]?.toIntOrNull()?.let { RoleId(it) }
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                updateDefaultRoles(app.id, workspace.id, roleGroupService, call.adminActor()) { current ->
                    current + roleId
                }
                call.respondRedirect("/admin/workspaces/$slug/applications/$clientId")
            }

            post("/default-roles/remove") {
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                val clientId =
                    call.parameters["clientId"] ?: return@post call.respond(HttpStatusCode.BadRequest)
                val app =
                    applicationRepository.findByClientId(workspace.id, clientId)
                        ?: return@post call.respond(HttpStatusCode.NotFound)
                val roleId =
                    call.receiveParameters()["roleId"]?.toIntOrNull()?.let { RoleId(it) }
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                updateDefaultRoles(app.id, workspace.id, roleGroupService, call.adminActor()) { current ->
                    current - roleId
                }
                call.respondRedirect("/admin/workspaces/$slug/applications/$clientId")
            }

            if (resourceServerService != null) {
                get("/authorized-apis") {
                    val session = call.sessions.get<AdminSession>()!!
                    val workspace = call.attributes[WorkspaceAttr]
                    val wsPairs = call.attributes[WsPairsAttr]
                    val clientId =
                        call.parameters["clientId"]
                            ?: return@get call.respond(HttpStatusCode.BadRequest)
                    val app =
                        applicationRepository.findByClientId(workspace.id, clientId)
                            ?: return@get call.respond(HttpStatusCode.NotFound)
                    val all = resourceServerService.list(workspace.id)
                    val authorizedIds =
                        resourceServerService
                            .listAuthorized(app.id)
                            .mapNotNull { it.id?.value }
                            .toSet()
                    val toast =
                        if (call.request.queryParameters["saved"] == "ok") {
                            com.kauth.adapter.web.EnglishStrings.TOAST_AUTHORIZED_APIS_UPDATED
                        } else {
                            null
                        }
                    call.respondHtml(
                        HttpStatusCode.OK,
                        AdminView.clientAuthorizedApisPage(
                            workspace = workspace,
                            allWorkspaces = wsPairs,
                            loggedInAs = session.username,
                            application = app,
                            allResources = all,
                            authorizedIds = authorizedIds,
                            allowedScopes =
                                resourceServerService
                                    .allowedScopesFor(app.id)
                                    .mapKeys { (k, _) -> k.value },
                            toastMessage = toast,
                        ),
                    )
                }

                post("/authorized-apis") {
                    val session = call.sessions.get<AdminSession>()!!
                    val workspace = call.attributes[WorkspaceAttr]
                    val wsPairs = call.attributes[WsPairsAttr]
                    val slug = workspace.slug
                    val clientId =
                        call.parameters["clientId"]
                            ?: return@post call.respond(HttpStatusCode.BadRequest)
                    val app =
                        applicationRepository.findByClientId(workspace.id, clientId)
                            ?: return@post call.respond(HttpStatusCode.NotFound)
                    val params = call.receiveParameters()
                    val selectedIds =
                        params
                            .getAll("resource")
                            .orEmpty()
                            .mapNotNull { it.toIntOrNull() }
                            .map {
                                com.kauth.domain.model
                                    .ResourceServerId(it)
                            }
                    // A refused save shows what the admin ticked, not what is stored.
                    val postedScopes =
                        selectedIds.associate { it.value to params.getAll("scope:${it.value}").orEmpty().toSet() }
                    when (val result = resourceServerService.setAuthorized(app, selectedIds, call.adminActor())) {
                        is com.kauth.domain.service.ResourceServerResult.Success -> {
                            // Authorizing an API seeds every scope it declares; the operator's
                            // per-scope choices are applied on top. Only for APIs that are actually
                            // authorized — a stale `scope:` field for an unchecked API is ignored
                            // rather than resurrecting a grant.
                            var scopeError: String? = null
                            for (rsId in selectedIds) {
                                val chosen = params.getAll("scope:${rsId.value}").orEmpty().toSet()
                                when (
                                    val r =
                                        resourceServerService.setAllowedScopes(
                                            app,
                                            rsId,
                                            chosen,
                                            call.adminActor(),
                                        )
                                ) {
                                    is com.kauth.domain.service.ResourceServerResult.Success -> Unit
                                    is com.kauth.domain.service.ResourceServerResult.Failure -> {
                                        scopeError = resourceServerErrorMessage(r.error)
                                    }
                                }
                            }
                            if (scopeError != null) {
                                call.respondHtml(
                                    HttpStatusCode.UnprocessableEntity,
                                    AdminView.clientAuthorizedApisPage(
                                        workspace = workspace,
                                        allWorkspaces = wsPairs,
                                        loggedInAs = session.username,
                                        application = app,
                                        allResources = resourceServerService.list(workspace.id),
                                        authorizedIds = selectedIds.map { it.value }.toSet(),
                                        allowedScopes = postedScopes,
                                        error = scopeError,
                                    ),
                                )
                            } else {
                                call.respondRedirect(
                                    "/admin/workspaces/$slug/applications/$clientId/authorized-apis?saved=ok",
                                )
                            }
                        }
                        is com.kauth.domain.service.ResourceServerResult.Failure -> {
                            val all = resourceServerService.list(workspace.id)
                            val errorMessage =
                                when (result.error) {
                                    com.kauth.domain.service.ResourceServerError.CrossTenant ->
                                        "One of the selected APIs belongs to a different workspace."
                                    com.kauth.domain.service.ResourceServerError.NotFound ->
                                        "One of the selected APIs no longer exists. Reload and try again."
                                    else -> "Could not save authorized APIs."
                                }
                            call.respondHtml(
                                HttpStatusCode.UnprocessableEntity,
                                AdminView.clientAuthorizedApisPage(
                                    workspace = workspace,
                                    allWorkspaces = wsPairs,
                                    loggedInAs = session.username,
                                    application = app,
                                    allResources = all,
                                    authorizedIds = selectedIds.map { it.value }.toSet(),
                                    allowedScopes = postedScopes,
                                    error = errorMessage,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Read-modify-write of a client's default roles — the admin console mutates one at a time. */
private fun updateDefaultRoles(
    appId: ApplicationId,
    tenantId: com.kauth.domain.model.TenantId,
    roleGroupService: RoleGroupService,
    actor: AdminActor,
    transform: (List<RoleId>) -> List<RoleId>,
) {
    val current =
        when (val r = roleGroupService.getClientDefaultRoles(tenantId, appId)) {
            is AdminResult.Success -> r.value.mapNotNull { it.id }
            is AdminResult.Failure -> return
        }
    roleGroupService.setClientDefaultRoles(tenantId, appId, transform(current).distinct(), actor)
}

private fun redirectUrisAnchor(
    slug: String,
    clientId: String,
) = "/admin/workspaces/$slug/applications/$clientId#redirect-uris"

/** Renders the application detail and delete pages, and saves inline redirect URI changes. */
private class ApplicationDetailResponder(
    private val applicationManagementService: ApplicationManagementService,
    private val roleGroupService: RoleGroupService,
    private val resourceServerService: com.kauth.domain.service.ResourceServerService?,
) {
    suspend fun respond(
        call: ApplicationCall,
        app: Application,
        status: HttpStatusCode = HttpStatusCode.OK,
        redirectUriError: String? = null,
        redirectUriDraft: String? = null,
        newSecret: String? = null,
    ) {
        val session = call.sessions.get<AdminSession>()!!
        val workspace = call.attributes[WorkspaceAttr]
        val defaultRoles =
            when (val r = roleGroupService.getClientDefaultRoles(workspace.id, app.id)) {
                is AdminResult.Success -> r.value
                is AdminResult.Failure -> emptyList()
            }
        val defaultRoleIds = defaultRoles.mapNotNull { it.id }.toSet()
        // Only tenant-scoped roles and this app's own client-scoped roles are
        // eligible — see RoleGroupService.setClientDefaultRoles scope guard.
        val availableDefaultRoles =
            roleGroupService
                .listRoles(workspace.id)
                .filter { role ->
                    role.id !in defaultRoleIds && (role.scope == RoleScope.TENANT || role.clientId == app.id)
                }
        // The one response that carries a plaintext secret must never be cached.
        if (newSecret != null) call.response.header(HttpHeaders.CacheControl, "no-store")
        call.respondHtml(
            status,
            AdminView.applicationDetailPage(
                ApplicationDetailPage(
                    workspace = workspace,
                    application = app,
                    allWorkspaces = call.attributes[WsPairsAttr],
                    loggedInAs = session.username,
                    newSecret = newSecret,
                    defaultRoles = defaultRoles,
                    availableDefaultRoles = availableDefaultRoles,
                    authorizedApis = resourceServerService?.listAuthorized(app.id),
                    redirectUriError = redirectUriError,
                    redirectUriDraft = redirectUriDraft,
                    deleteRefusal = applicationManagementService.deleteRefusal(app),
                ),
            ),
        )
    }

    suspend fun refuseRedirectUri(
        call: ApplicationCall,
        app: Application,
        message: String,
        draft: String?,
    ) = respond(call, app, HttpStatusCode.UnprocessableEntity, message, draft)

    /** The edit form's path: same validation, CORS refresh and ADMIN_CLIENT_UPDATED event. */
    suspend fun saveRedirectUris(
        call: ApplicationCall,
        app: Application,
        uris: List<String>,
        draft: String?,
    ) {
        val workspace = call.attributes[WorkspaceAttr]
        when (
            val result =
                applicationManagementService.updateApplication(
                    app.id,
                    workspace.id,
                    redirectUris = uris,
                    actor = call.adminActor(),
                )
        ) {
            is AdminResult.Success -> call.respondRedirect(redirectUrisAnchor(workspace.slug, app.clientId))
            is AdminResult.Failure -> refuseRedirectUri(call, app, result.error.message, draft)
        }
    }

    suspend fun respondDeletePage(
        call: ApplicationCall,
        app: Application,
        status: HttpStatusCode,
        error: String? = null,
        typed: String = "",
    ) {
        val session = call.sessions.get<AdminSession>()!!
        val workspace = call.attributes[WorkspaceAttr]
        call.respondHtml(
            status,
            AdminView.applicationDeletePage(
                ApplicationDeletePage(
                    workspace = workspace,
                    application = app,
                    allWorkspaces = call.attributes[WsPairsAttr],
                    loggedInAs = session.username,
                    error = error,
                    refusal = applicationManagementService.deleteRefusal(app),
                    typed = typed,
                ),
            ),
        )
    }
}

private fun clientSecretFlash(
    slug: String,
    clientId: String,
) = "client-secret:$slug/$clientId"
