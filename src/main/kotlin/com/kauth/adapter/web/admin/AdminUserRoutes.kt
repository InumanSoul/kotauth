package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.NameFormat
import com.kauth.domain.model.ProviderKey
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.model.UserStatusFilter
import com.kauth.domain.model.by
import com.kauth.domain.port.AuditLogPort
import com.kauth.domain.port.AuditLogRepository
import com.kauth.domain.port.SessionRepository
import com.kauth.domain.port.UserRepository
import com.kauth.domain.service.AdminAccountService
import com.kauth.domain.service.AdminResult
import com.kauth.domain.service.AttributeResult
import com.kauth.domain.service.ImpersonationService
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.RoleGroupService
import com.kauth.domain.service.UnlinkResult
import com.kauth.domain.service.UserAttributeService
import com.kauth.domain.service.WebAuthnError
import com.kauth.domain.service.WebAuthnResult
import com.kauth.domain.service.WebAuthnService
import com.kauth.infrastructure.CachingClaimMapperService
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.html.respondHtml
import io.ktor.server.plugins.origin
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessions

/** Sends a new user's invite and names the detail page's notice by whether the email actually went out. */
private fun com.kauth.domain.service.AdminUserService.newUserInviteOutcome(
    userId: UserId,
    tenantId: TenantId,
    baseUrl: String,
    app: AdminResult<ApplicationId?>,
): String {
    val sent = dispatchPendingInvite(userId, tenantId, baseUrl, (app as? AdminResult.Success)?.value)
    return if ((sent as? AdminResult.Success)?.value == true) "created=invited" else "saved=invite_send_failed"
}

/**
 * The display name a console-created user gets. A first-and-last workspace asks only for the two
 * parts, so the name is built from them the way sign-up builds it.
 */
private fun createdUserName(
    format: NameFormat,
    fullName: String,
    givenName: String?,
    familyName: String?,
): String =
    if (format == NameFormat.GIVEN_FAMILY && fullName.isBlank()) {
        listOfNotNull(givenName, familyName).joinToString(" ")
    } else {
        fullName
    }

/** A user id outside the route's workspace answers 404 before any handler runs: no change, no audit row. */
private fun userInWorkspace(adminUserService: com.kauth.domain.service.AdminUserService) =
    createRouteScopedPlugin("AdminUserInWorkspace") {
        onCall { call ->
            if (call.response.isCommitted) return@onCall
            val userId = call.parameters.typedId("userId", ::UserId) ?: return@onCall
            if (adminUserService.getUser(userId, call.attributes[WorkspaceAttr].id) is AdminResult.Failure) {
                call.respond(HttpStatusCode.NotFound)
            }
        }
    }

fun Route.adminUserRoutes(
    accountService: AdminAccountService,
    adminUserService: com.kauth.domain.service.AdminUserService,
    roleGroupService: RoleGroupService,
    sessionRepository: SessionRepository,
    userAttributeService: UserAttributeService,
    claimMapperService: CachingClaimMapperService,
    impersonationService: ImpersonationService? = null,
    userRepository: UserRepository? = null,
    auditLogRepository: AuditLogRepository? = null,
    webAuthnService: WebAuthnService? = null,
    mfaService: MfaService? = null,
    auditLogPort: AuditLogPort? = null,
    socialAccountRepository: com.kauth.domain.port.SocialAccountRepository? = null,
    consentService: com.kauth.domain.service.ConsentService? = null,
    linkedIdentityService: com.kauth.domain.service.LinkedIdentityService? = null,
    flash: FlashCookies,
) {
    val detail =
        UserDetailLoader(
            adminUserService = adminUserService,
            roleGroupService = roleGroupService,
            sessionRepository = sessionRepository,
            userAttributeService = userAttributeService,
            claimMapperService = claimMapperService,
            flash = flash,
            userRepository = userRepository,
            auditLogRepository = auditLogRepository,
            webAuthnService = webAuthnService,
            socialAccountRepository = socialAccountRepository,
            consentService = consentService,
            linkedIdentityService = linkedIdentityService,
        )
    route("/users") {
        get {
            val ctx = call.adminContext()
            val search =
                call.request.queryParameters["q"]
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
            val status = UserStatusFilter.parseOrNull(call.request.queryParameters["status"])
            val pageSize = DEFAULT_USER_PAGE_SIZE
            val totalCount = adminUserService.countUsers(ctx.workspace.id, search, status)
            val totalPages = ((totalCount + pageSize - 1) / pageSize).toInt().coerceAtLeast(1)
            val page =
                (
                    call.request.queryParameters["page"]
                        ?.toIntOrNull()
                        ?.coerceAtLeast(1) ?: 1
                ).coerceAtMost(totalPages)
            val offset = (page - 1) * pageSize
            val users =
                adminUserService.listUsers(ctx.workspace.id, search, limit = pageSize, offset = offset, status = status)
            call.respondHtml(
                HttpStatusCode.OK,
                AdminView.userListPage(
                    ctx.workspace,
                    users,
                    ctx.wsPairs,
                    ctx.session.username,
                    search,
                    page = page,
                    totalPages = totalPages,
                    totalCount = totalCount,
                    pageSize = pageSize,
                    status = status,
                    passkeyUserIds = webAuthnService?.usersWithPasskey(ctx.workspace.id).orEmpty(),
                ),
            )
        }

        get("/new") {
            val ctx = call.adminContext()
            call.respondHtml(
                HttpStatusCode.OK,
                AdminView.createUserPage(
                    ctx.workspace,
                    ctx.wsPairs,
                    ctx.session.username,
                    inviteApps = adminUserService.inviteApplications(ctx.workspace.id),
                ),
            )
        }

        post {
            val ctx = call.adminContext()
            val params = call.receiveParameters()
            val username = params["username"]?.trim() ?: ""
            val email = params["email"]?.trim() ?: ""
            val fullName = params["fullName"]?.trim() ?: ""
            // A cleared field has to reach the column as null: SCIM reads absent and empty alike,
            // so an empty string here would round-trip back out as a real name part.
            val givenName = params["givenName"]?.trim()?.ifBlank { null }
            val familyName = params["familyName"]?.trim()?.ifBlank { null }
            val setupMode = params["setupMode"] ?: "password"
            val sendInvite = setupMode == "invite"
            val password = if (sendInvite) null else (params["password"] ?: "")
            val name = createdUserName(ctx.workspace.nameFormat, fullName, givenName, familyName)
            val baseUrl = call.resolvedBaseUrl()
            val inviteClientId = params["invite_client_id"].takeIf { sendInvite }
            val app = adminUserService.resolveInviteApplication(ctx.workspace.id, inviteClientId)
            val result =
                when (app) {
                    is AdminResult.Failure -> app
                    is AdminResult.Success ->
                        adminUserService.createUser(
                            ctx.workspace.id,
                            username,
                            email,
                            name,
                            password,
                            sendInvite,
                            baseUrl,
                            givenName = givenName,
                            familyName = familyName,
                            dispatchInvite = false,
                            inviteApplicationId = app.value,
                            actor = call.adminActor(),
                        )
                }
            when (result) {
                is AdminResult.Success -> {
                    val userId = result.value.id!!
                    val outcome =
                        if (sendInvite) {
                            adminUserService.newUserInviteOutcome(userId, ctx.workspace.id, baseUrl, app)
                        } else {
                            "created=true"
                        }
                    if (outcome.startsWith("created=")) {
                        val purpose = userCreatedFlashPurpose(ctx.slug, userId)
                        flash.put(call, purpose, ctx.session.username, outcome.substringAfter("="))
                    }
                    call.respondRedirect("/admin/workspaces/${ctx.slug}/users/${userId.value}?$outcome")
                }
                is AdminResult.Failure -> {
                    val prefill =
                        UserPrefill(
                            username = username,
                            email = email,
                            fullName = fullName,
                            givenName = givenName ?: "",
                            familyName = familyName ?: "",
                            setupMode = if (sendInvite) "invite" else "password",
                        )
                    call.respondHtml(
                        HttpStatusCode.UnprocessableEntity,
                        AdminView.createUserPage(
                            ctx.workspace,
                            ctx.wsPairs,
                            ctx.session.username,
                            error = result.error.message,
                            prefill = prefill,
                            inviteApps = adminUserService.inviteApplications(ctx.workspace.id),
                        ),
                    )
                }
            }
        }

        route("/{userId}") {
            install(userInWorkspace(adminUserService))
            get {
                val userId =
                    call.parameters.typedId("userId", ::UserId)
                        ?: return@get call.respond(HttpStatusCode.BadRequest)
                detail.respond(call, userId, HttpStatusCode.OK, detail.noticesFromRequest(call, userId))
            }

            adminUserAccessRoutes(roleGroupService, detail)

            get("/profile-fragment") {
                val userId =
                    call.parameters.typedId("userId", ::UserId)
                        ?: return@get call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                val user =
                    when (val r = adminUserService.getUser(userId, workspace.id)) {
                        is AdminResult.Success -> r.value
                        is AdminResult.Failure -> return@get call.respond(HttpStatusCode.NotFound)
                    }
                call.respondText(AdminView.userProfileReadFragment(user), ContentType.Text.Html)
            }

            get("/edit-fragment") {
                val userId =
                    call.parameters.typedId("userId", ::UserId)
                        ?: return@get call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                val user =
                    when (val r = adminUserService.getUser(userId, workspace.id)) {
                        is AdminResult.Success -> r.value
                        is AdminResult.Failure -> return@get call.respond(HttpStatusCode.NotFound)
                    }
                call.respondText(
                    AdminView.userProfileEditFragment(workspace, user),
                    ContentType.Text.Html,
                )
            }

            post("/unlock") {
                val userId =
                    call.parameters.typedId("userId", ::UserId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                when (accountService.unlockUser(userId, workspace.id, call.adminActor())) {
                    is AdminResult.Success ->
                        call.respondRedirect("/admin/workspaces/$slug/users/${userId.value}?saved=unlocked")
                    is AdminResult.Failure ->
                        call.respond(HttpStatusCode.NotFound)
                }
            }

            post("/toggle") {
                val userId =
                    call.parameters.typedId("userId", ::UserId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                val user =
                    when (val r = adminUserService.getUser(userId, workspace.id)) {
                        is AdminResult.Success -> r.value
                        is AdminResult.Failure -> return@post call.respond(HttpStatusCode.NotFound)
                    }
                val toastKey = if (user.enabled) "disabled" else "enabled"
                when (adminUserService.toggleUserEnabled(userId, workspace.id, call.adminActor())) {
                    is AdminResult.Success ->
                        call.respondRedirect(
                            "/admin/workspaces/$slug/users/${userId.value}?saved=$toastKey",
                        )
                    is AdminResult.Failure ->
                        call.respond(HttpStatusCode.NotFound)
                }
            }

            post("/edit") {
                val ctx = call.adminContext()
                val userId =
                    call.parameters.typedId("userId", ::UserId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val user =
                    when (val r = adminUserService.getUser(userId, ctx.workspace.id)) {
                        is AdminResult.Success -> r.value
                        is AdminResult.Failure -> return@post call.respond(HttpStatusCode.NotFound)
                    }
                val params = call.receiveParameters()
                val email = params["email"]?.trim() ?: ""
                val fullName = params["fullName"]?.trim() ?: ""
                val username = params["username"]?.trim()
                val givenName = params["givenName"]?.trim()?.ifBlank { null }
                val familyName = params["familyName"]?.trim()?.ifBlank { null }
                val isHtmx = call.request.headers["HX-Request"] == "true"
                // The form submits the whole mutable profile, so a name part left empty means
                // "clear it" — which replaceUserProfile's other parameters treat as authoritative.
                // Username is the one exception: it keeps updateUser's null-means-unchanged
                // convention, but everything (including the rename) still lands in this single
                // write, so a mid-submission failure can never leave the username changed while
                // the rest of the profile — or the form the admin sees next — is not.
                val result =
                    adminUserService.replaceUserProfile(
                        userId = userId,
                        tenantId = ctx.workspace.id,
                        email = email,
                        fullName = fullName,
                        externalId = user.externalId,
                        givenName = givenName,
                        familyName = familyName,
                        username = username,
                        actor = call.adminActor(),
                    )
                when (result) {
                    is AdminResult.Success -> {
                        if (isHtmx) {
                            call.respondText(
                                AdminView.userProfileReadFragment(
                                    result.value,
                                    successMessage = EnglishStrings.TOAST_PROFILE_SAVED,
                                ),
                                ContentType.Text.Html,
                            )
                        } else {
                            call.respondRedirect("/admin/workspaces/${ctx.slug}/users/${userId.value}?saved=true")
                        }
                    }
                    is AdminResult.Failure -> {
                        if (isHtmx) {
                            call.respondText(
                                AdminView.userProfileEditFragment(
                                    ctx.workspace,
                                    user,
                                    editError = result.error.message,
                                ),
                                ContentType.Text.Html,
                                HttpStatusCode.UnprocessableEntity,
                            )
                        } else {
                            detail.respond(
                                call,
                                userId,
                                HttpStatusCode.UnprocessableEntity,
                                UserDetailNotices(error = result.error.message),
                            )
                        }
                    }
                }
            }

            post("/revoke-sessions") {
                val userId =
                    call.parameters.typedId("userId", ::UserId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                sessionRepository.revokeAllForUser(workspace.id, userId)
                call.respondRedirect("/admin/workspaces/$slug/users/${userId.value}?saved=sessions_revoked")
            }

            if (impersonationService != null && userRepository != null) {
                adminUserImpersonationRoute(
                    impersonationService = impersonationService,
                    sessionRepository = sessionRepository,
                    userRepository = userRepository,
                )
            }

            post("/send-verification") {
                val userId =
                    call.parameters.typedId("userId", ::UserId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                val baseUrl = call.resolvedBaseUrl()
                when (accountService.resendVerificationEmail(userId, workspace.id, baseUrl)) {
                    is AdminResult.Success ->
                        call.respondRedirect("/admin/workspaces/$slug/users/${userId.value}?saved=verification_sent")
                    is AdminResult.Failure ->
                        call.respondRedirect(
                            "/admin/workspaces/$slug/users/${userId.value}?saved=verification_failed",
                        )
                }
            }

            post("/send-reset-email") {
                val userId =
                    call.parameters.typedId("userId", ::UserId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                val baseUrl = call.resolvedBaseUrl()
                when (accountService.sendPasswordResetEmail(userId, workspace.id, baseUrl, call.adminActor())) {
                    is AdminResult.Success ->
                        call.respondRedirect("/admin/workspaces/$slug/users/${userId.value}?saved=reset_email_sent")
                    is AdminResult.Failure ->
                        call.respondRedirect(
                            "/admin/workspaces/$slug/users/${userId.value}?saved=reset_email_failed",
                        )
                }
            }

            post("/set-temporary-password") {
                val userId =
                    call.parameters.typedId("userId", ::UserId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val session = call.sessions.get<AdminSession>()!!
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                val baseUrl = call.resolvedBaseUrl()
                when (val result = accountService.setTemporaryPassword(userId, workspace.id, call.adminActor())) {
                    is AdminResult.Success -> {
                        val changeUrl = "${workspace.publicPrefix(baseUrl)}/change-password?token=${result.value}"
                        flash.put(call, tempPasswordFlashPurpose(slug, userId), session.username, changeUrl)
                        call.respondRedirect("/admin/workspaces/$slug/users/${userId.value}?saved=temp_password_set")
                    }
                    is AdminResult.Failure ->
                        call.respondRedirect(
                            "/admin/workspaces/$slug/users/${userId.value}?saved=temp_password_failed",
                        )
                }
            }

            post("/resend-invite") {
                val userId =
                    call.parameters.typedId("userId", ::UserId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                val baseUrl = call.resolvedBaseUrl()
                val clientId = call.receiveParameters()["invite_client_id"]
                val resent =
                    when (val app = adminUserService.resolveInviteApplication(workspace.id, clientId)) {
                        is AdminResult.Failure -> app
                        is AdminResult.Success ->
                            adminUserService.resendInvite(
                                userId,
                                workspace.id,
                                baseUrl,
                                app.value,
                                call.adminActor(),
                            )
                    }
                when (resent) {
                    is AdminResult.Success ->
                        call.respondRedirect("/admin/workspaces/$slug/users/${userId.value}?saved=invite_resent")
                    is AdminResult.Failure ->
                        call.respondRedirect(
                            "/admin/workspaces/$slug/users/${userId.value}?saved=invite_send_failed",
                        )
                }
            }

            // ── Attributes: new form ────────────────────────────────────
            get("/attributes/new") {
                val ctx = call.adminContext()
                val userId =
                    call.parameters.typedId("userId", ::UserId)
                        ?: return@get call.respond(HttpStatusCode.BadRequest)
                val user =
                    when (val r = adminUserService.getUser(userId, ctx.workspace.id)) {
                        is AdminResult.Success -> r.value
                        is AdminResult.Failure -> return@get call.respond(HttpStatusCode.NotFound)
                    }
                call.respondHtml(
                    HttpStatusCode.OK,
                    AdminView.userAttributeFormPage(
                        workspace = ctx.workspace,
                        user = user,
                        allWorkspaces = ctx.wsPairs,
                        loggedInAs = ctx.session.username,
                    ),
                )
            }

            // ── Attributes: edit form ───────────────────────────────────
            get("/attributes/{attrKey}/edit") {
                val ctx = call.adminContext()
                val userId =
                    call.parameters.typedId("userId", ::UserId)
                        ?: return@get call.respond(HttpStatusCode.BadRequest)
                val attrKey =
                    call.parameters["attrKey"]
                        ?: return@get call.respond(HttpStatusCode.BadRequest)
                val user =
                    when (val r = adminUserService.getUser(userId, ctx.workspace.id)) {
                        is AdminResult.Success -> r.value
                        is AdminResult.Failure -> return@get call.respond(HttpStatusCode.NotFound)
                    }
                val existing =
                    (userAttributeService.list(userId, ctx.workspace.id) as? AttributeResult.Success)
                        ?.value
                        ?.get(attrKey)
                        ?: return@get call.respondRedirect(
                            "/admin/workspaces/${ctx.slug}/users/${userId.value}",
                        )
                call.respondHtml(
                    HttpStatusCode.OK,
                    AdminView.userAttributeFormPage(
                        workspace = ctx.workspace,
                        user = user,
                        allWorkspaces = ctx.wsPairs,
                        loggedInAs = ctx.session.username,
                        existingKey = attrKey,
                        prefillKey = attrKey,
                        prefillValue = existing,
                    ),
                )
            }

            // ── Attributes: create (POST) ───────────────────────────────
            post("/attributes") {
                val ctx = call.adminContext()
                val userId =
                    call.parameters.typedId("userId", ::UserId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val params = call.receiveParameters()
                val key = params["key"]?.trim().orEmpty()
                val value = params["value"] ?: ""

                when (val result = userAttributeService.upsert(userId, ctx.workspace.id, key, value)) {
                    is AttributeResult.Success ->
                        call.respondRedirect(
                            "/admin/workspaces/${ctx.slug}/users/${userId.value}?saved=attribute_saved",
                        )
                    else -> {
                        val user =
                            when (val r = adminUserService.getUser(userId, ctx.workspace.id)) {
                                is AdminResult.Success -> r.value
                                is AdminResult.Failure -> return@post call.respond(HttpStatusCode.NotFound)
                            }
                        call.respondHtml(
                            HttpStatusCode.UnprocessableEntity,
                            AdminView.userAttributeFormPage(
                                workspace = ctx.workspace,
                                user = user,
                                allWorkspaces = ctx.wsPairs,
                                loggedInAs = ctx.session.username,
                                prefillKey = key,
                                prefillValue = value,
                                error = attributeErrorMessage(result),
                            ),
                        )
                    }
                }
            }

            // ── Attributes: update (POST to existing key) ───────────────
            post("/attributes/{attrKey}") {
                val ctx = call.adminContext()
                val userId =
                    call.parameters.typedId("userId", ::UserId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val attrKey =
                    call.parameters["attrKey"]
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val params = call.receiveParameters()
                val value = params["value"] ?: ""

                when (val result = userAttributeService.upsert(userId, ctx.workspace.id, attrKey, value)) {
                    is AttributeResult.Success ->
                        call.respondRedirect(
                            "/admin/workspaces/${ctx.slug}/users/${userId.value}?saved=attribute_saved",
                        )
                    else -> {
                        val user =
                            when (val r = adminUserService.getUser(userId, ctx.workspace.id)) {
                                is AdminResult.Success -> r.value
                                is AdminResult.Failure -> return@post call.respond(HttpStatusCode.NotFound)
                            }
                        call.respondHtml(
                            HttpStatusCode.UnprocessableEntity,
                            AdminView.userAttributeFormPage(
                                workspace = ctx.workspace,
                                user = user,
                                allWorkspaces = ctx.wsPairs,
                                loggedInAs = ctx.session.username,
                                existingKey = attrKey,
                                prefillKey = attrKey,
                                prefillValue = value,
                                error = attributeErrorMessage(result),
                            ),
                        )
                    }
                }
            }

            // ── Attributes: delete ──────────────────────────────────────
            post("/attributes/{attrKey}/delete") {
                val ctx = call.adminContext()
                val userId =
                    call.parameters.typedId("userId", ::UserId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val attrKey =
                    call.parameters["attrKey"]
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                userAttributeService.delete(userId, ctx.workspace.id, attrKey)
                call.respondRedirect(
                    "/admin/workspaces/${ctx.slug}/users/${userId.value}?saved=attribute_deleted",
                )
            }

            if (consentService != null) {
                post("/app-access/{appId}/revoke") {
                    val ctx = call.adminContext()
                    val userId =
                        call.parameters.typedId("userId", ::UserId)
                            ?: return@post call.respond(HttpStatusCode.BadRequest)
                    val appId =
                        call.parameters.typedId("appId", ::ApplicationId)
                            ?: return@post call.respond(HttpStatusCode.BadRequest)
                    val revoked =
                        consentService.revokeByAdmin(
                            tenantId = ctx.workspace.id,
                            userId = userId,
                            applicationId = appId,
                            actor = call.adminActor(),
                            ipAddress = call.request.origin.remoteAddress,
                        )
                    if (!revoked) return@post call.respond(HttpStatusCode.NotFound)
                    call.respondRedirect("/admin/workspaces/${ctx.slug}/users/${userId.value}?saved=consent_revoked")
                }
            }

            if (linkedIdentityService != null) {
                post("/identities/{provider}/unlink") {
                    val ctx = call.adminContext()
                    val userId =
                        call.parameters.typedId("userId", ::UserId)
                            ?: return@post call.respond(HttpStatusCode.BadRequest)
                    val provider =
                        call.parameters["provider"]?.let(ProviderKey::of)
                            ?: return@post call.respond(HttpStatusCode.BadRequest)
                    val result =
                        linkedIdentityService.unlinkByAdmin(
                            tenantId = ctx.workspace.id,
                            userId = userId,
                            provider = provider,
                            actor = call.adminActor(),
                            ipAddress = call.request.origin.remoteAddress,
                        )
                    if (result != UnlinkResult.Unlinked) return@post call.respond(HttpStatusCode.NotFound)
                    call.respondRedirect("/admin/workspaces/${ctx.slug}/users/${userId.value}?saved=identity_unlinked")
                }
            }

            // ── Passkeys: revoke single credential ──────────────────────
            if (webAuthnService != null && auditLogPort != null) {
                post("/passkeys/{credId}/revoke") {
                    val ctx = call.adminContext()
                    val userId =
                        call.parameters.typedId("userId", ::UserId)
                            ?: return@post call.respond(HttpStatusCode.BadRequest)
                    val credId =
                        call.parameters["credId"]?.toLongOrNull()
                            ?: return@post call.respond(HttpStatusCode.BadRequest)
                    when (val revokeResult = webAuthnService.revoke(userId, credId, ctx.workspace.id, byAdmin = true)) {
                        is WebAuthnResult.Success -> {
                            auditLogPort.record(
                                AuditEvent(
                                    tenantId = ctx.workspace.id,
                                    userId = userId,
                                    clientId = null,
                                    eventType = AuditEventType.PASSKEY_ADMIN_REVOKED,
                                    ipAddress = call.request.origin.remoteAddress,
                                    userAgent = null,
                                    details =
                                        mapOf(
                                            "targetUser" to userId.value.toString(),
                                            "credentialId" to credId.toString(),
                                        ),
                                ).by(call.adminActor()),
                            )
                            call.respondRedirect(
                                "/admin/workspaces/${ctx.slug}/users/${userId.value}?saved=passkey_revoked",
                            )
                        }
                        is WebAuthnResult.Failure ->
                            if (revokeResult.error is WebAuthnError.CannotRevokeLast) {
                                call.respond(
                                    HttpStatusCode.BadRequest,
                                    mapOf(
                                        "error" to
                                            "Cannot revoke your last passkey on a passwordless tenant. " +
                                            "Enable password sign-in first, or add another passkey.",
                                    ),
                                )
                            } else {
                                call.respond(HttpStatusCode.NotFound)
                            }
                    }
                }

                // ── Passkeys: reset all ──────────────────────────────────
                post("/passkeys/reset-all") {
                    val ctx = call.adminContext()
                    val userId =
                        call.parameters.typedId("userId", ::UserId)
                            ?: return@post call.respond(HttpStatusCode.BadRequest)
                    if (!ctx.workspace.securityConfig.passwordLoginEnabled && !ctx.workspace.isSmtpReady) {
                        return@post call.respond(
                            HttpStatusCode.BadRequest,
                            mapOf("error" to "OperatorLockoutBlocked"),
                        )
                    }
                    webAuthnService.adminResetAll(ctx.workspace.id, userId, call.adminActor())
                    call.respondRedirect(
                        "/admin/workspaces/${ctx.slug}/users/${userId.value}?saved=passkeys_reset",
                    )
                }
            }

            // ── MFA: admin reset ─────────────────────────────────────────
            if (mfaService != null && auditLogPort != null) {
                post("/mfa/reset") {
                    val ctx = call.adminContext()
                    val userId =
                        call.parameters.typedId("userId", ::UserId)
                            ?: return@post call.respond(HttpStatusCode.BadRequest)
                    mfaService.disableMfa(
                        userId = userId,
                        tenantId = ctx.workspace.id,
                        ipAddress = call.request.origin.remoteAddress,
                        byAdmin = true,
                    )
                    auditLogPort.record(
                        AuditEvent(
                            tenantId = ctx.workspace.id,
                            userId = userId,
                            clientId = null,
                            eventType = AuditEventType.MFA_ADMIN_RESET,
                            ipAddress = call.request.origin.remoteAddress,
                            userAgent = null,
                            details = mapOf("targetUser" to userId.value.toString()),
                        ).by(call.adminActor()),
                    )
                    call.respondRedirect(
                        "/admin/workspaces/${ctx.slug}/users/${userId.value}?saved=mfa_reset",
                    )
                }
            }
        }
    }
}

private fun attributeErrorMessage(result: AttributeResult<*>): String =
    when (result) {
        is AttributeResult.Success<*> -> "Unexpected internal state."
        is AttributeResult.ValidationError -> result.reason
        is AttributeResult.NotFound -> "${result.resource} not found."
        is AttributeResult.ReservedClaimName ->
            "Reserved claim name '${result.claimName}'."
        is AttributeResult.DuplicateClaimName ->
            "Duplicate claim name '${result.claimName}'."
        is AttributeResult.LimitReached ->
            "Mapper limit of ${result.max} reached."
    }
