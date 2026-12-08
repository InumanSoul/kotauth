package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.GroupId
import com.kauth.domain.model.RoleId
import com.kauth.domain.model.RoleScope
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.UserId
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.UserRepository
import com.kauth.domain.service.AdminResult
import com.kauth.domain.service.RoleGroupService
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.html.respondHtml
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

fun Route.adminRbacRoutes(
    roleGroupService: RoleGroupService,
    applicationRepository: ApplicationRepository,
    userRepository: UserRepository,
) {
    val detail = RbacDetail(roleGroupService, applicationRepository)

    // ===================================================================
    // Roles
    // ===================================================================

    route("/roles") {
        get {
            val session = call.sessions.get<AdminSession>()!!
            val workspace = call.attributes[WorkspaceAttr]
            val wsPairs = call.attributes[WsPairsAttr]
            val roles = roleGroupService.listRoles(workspace.id)
            call.respondHtml(
                HttpStatusCode.OK,
                AdminView.rolesListPage(workspace, roles, wsPairs, session.username),
            )
        }

        get("/create") {
            val session = call.sessions.get<AdminSession>()!!
            val workspace = call.attributes[WorkspaceAttr]
            val wsPairs = call.attributes[WsPairsAttr]
            val apps = applicationRepository.findByTenantId(workspace.id)
            call.respondHtml(
                HttpStatusCode.OK,
                AdminView.createRolePage(workspace, apps, wsPairs, session.username),
            )
        }

        post {
            val workspace = call.attributes[WorkspaceAttr]
            val slug = workspace.slug
            val params = call.receiveParameters()
            val name = params["name"]?.trim() ?: ""
            val desc = params["description"]?.trim()?.takeIf { it.isNotBlank() }
            val scopeStr = params["scope"]?.trim() ?: "tenant"
            val clientId = params.typedId("clientId", ::ApplicationId)

            when (
                val result =
                    roleGroupService.createRole(
                        tenantId = workspace.id,
                        name = name,
                        description = desc,
                        scope = RoleScope.fromValue(scopeStr),
                        clientId = clientId,
                        actor = call.adminActor(),
                    )
            ) {
                is AdminResult.Success ->
                    call.respondRedirect("/admin/workspaces/$slug/roles")
                is AdminResult.Failure -> {
                    val session = call.sessions.get<AdminSession>()!!
                    val wsPairs = call.attributes[WsPairsAttr]
                    val apps = applicationRepository.findByTenantId(workspace.id)
                    call.respondHtml(
                        HttpStatusCode.UnprocessableEntity,
                        AdminView.createRolePage(
                            workspace,
                            apps,
                            wsPairs,
                            session.username,
                            error = result.error.message,
                        ),
                    )
                }
            }
        }

        route("/{roleId}") {
            get {
                val roleId =
                    call.parameters.typedId("roleId", ::RoleId)
                        ?: return@get call.respond(HttpStatusCode.BadRequest)
                val toastMsg =
                    when (call.request.queryParameters["saved"]) {
                        "assigned" -> EnglishStrings.TOAST_ROLE_USER_ASSIGNED
                        "unassigned" -> EnglishStrings.TOAST_ROLE_USER_REMOVED
                        else -> null
                    }
                call.respondRoleDetail(
                    detail,
                    roleId,
                    HttpStatusCode.OK,
                    toastMessage = toastMsg,
                    editing = call.request.queryParameters["edit"] != null,
                )
            }

            get("/search-users") {
                val roleId =
                    call.parameters.typedId("roleId", ::RoleId)
                        ?: return@get call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                respondUserSearch(
                    call,
                    workspace,
                    userRepository,
                    actionUrl = "/admin/workspaces/${workspace.slug}/roles/${roleId.value}/assign-user",
                )
            }

            post("/edit") {
                val roleId =
                    call.parameters.typedId("roleId", ::RoleId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                val params = call.receiveParameters()
                val result =
                    roleGroupService.updateRole(
                        roleId,
                        workspace.id,
                        params["name"]?.trim() ?: "",
                        params["description"]?.trim()?.takeIf { it.isNotBlank() },
                        call.adminActor(),
                    )
                call.redirectOrRefuseRole(
                    result,
                    detail,
                    roleId,
                    "/admin/workspaces/$slug/roles/${roleId.value}",
                    draft = EditDraft(params["name"] ?: "", params["description"]),
                )
            }

            post("/delete") {
                val roleId =
                    call.parameters.typedId("roleId", ::RoleId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                val result = roleGroupService.deleteRole(roleId, workspace.id, call.adminActor())
                call.redirectOrRefuseRole(
                    result,
                    detail,
                    roleId,
                    "/admin/workspaces/$slug/roles",
                    goneIsDone = true,
                )
            }

            post("/children") {
                val roleId =
                    call.parameters.typedId("roleId", ::RoleId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                val childId =
                    call.receiveParameters().typedId("childRoleId", ::RoleId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val result = roleGroupService.addChildRole(roleId, childId, workspace.id)
                call.redirectOrRefuseRole(
                    result,
                    detail,
                    roleId,
                    "/admin/workspaces/$slug/roles/${roleId.value}",
                )
            }

            post("/remove-child") {
                val roleId =
                    call.parameters.typedId("roleId", ::RoleId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                val childId =
                    call.receiveParameters().typedId("childRoleId", ::RoleId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val result = roleGroupService.removeChildRole(roleId, childId, workspace.id)
                call.redirectOrRefuseRole(
                    result,
                    detail,
                    roleId,
                    "/admin/workspaces/$slug/roles/${roleId.value}",
                )
            }

            post("/assign-user") {
                val roleId =
                    call.parameters.typedId("roleId", ::RoleId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                val userId =
                    call.receiveParameters().typedId("userId", ::UserId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val result = roleGroupService.assignRoleToUser(userId, roleId, workspace.id, call.adminActor())
                call.redirectOrRefuseRole(
                    result,
                    detail,
                    roleId,
                    "/admin/workspaces/$slug/roles/${roleId.value}?saved=assigned",
                )
            }

            post("/unassign-user") {
                val roleId =
                    call.parameters.typedId("roleId", ::RoleId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                val userId =
                    call.receiveParameters().typedId("userId", ::UserId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val result = roleGroupService.unassignRoleFromUser(userId, roleId, workspace.id, call.adminActor())
                call.redirectOrRefuseRole(
                    result,
                    detail,
                    roleId,
                    "/admin/workspaces/$slug/roles/${roleId.value}?saved=unassigned",
                )
            }
        }
    }

    // ===================================================================
    // Groups
    // ===================================================================

    route("/groups") {
        get {
            val session = call.sessions.get<AdminSession>()!!
            val workspace = call.attributes[WorkspaceAttr]
            val wsPairs = call.attributes[WsPairsAttr]
            val groups = roleGroupService.listGroups(workspace.id)
            val roles = roleGroupService.listRoles(workspace.id)
            call.respondHtml(
                HttpStatusCode.OK,
                AdminView.groupsListPage(workspace, groups, roles, wsPairs, session.username),
            )
        }

        get("/create") {
            val session = call.sessions.get<AdminSession>()!!
            val workspace = call.attributes[WorkspaceAttr]
            val wsPairs = call.attributes[WsPairsAttr]
            val groups = roleGroupService.listGroups(workspace.id)
            val parentId = call.request.queryParameters.typedId("parent", ::GroupId)
            call.respondHtml(
                HttpStatusCode.OK,
                AdminView.createGroupPage(workspace, groups, wsPairs, session.username, parentId = parentId),
            )
        }

        post {
            val workspace = call.attributes[WorkspaceAttr]
            val slug = workspace.slug
            val params = call.receiveParameters()
            val name = params["name"]?.trim() ?: ""
            val desc = params["description"]?.trim()?.takeIf { it.isNotBlank() }
            val parentId = params.typedId("parentGroupId", ::GroupId)

            when (val result = roleGroupService.createGroup(workspace.id, name, desc, parentId, call.adminActor())) {
                // A subgroup created from its parent's page goes back there.
                is AdminResult.Success ->
                    call.respondRedirect("/admin/workspaces/$slug/groups" + (parentId?.let { "/${it.value}" } ?: ""))
                is AdminResult.Failure -> {
                    val session = call.sessions.get<AdminSession>()!!
                    val wsPairs = call.attributes[WsPairsAttr]
                    val groups = roleGroupService.listGroups(workspace.id)
                    call.respondHtml(
                        HttpStatusCode.UnprocessableEntity,
                        AdminView.createGroupPage(
                            workspace,
                            groups,
                            wsPairs,
                            session.username,
                            error = result.error.message,
                            parentId = parentId,
                        ),
                    )
                }
            }
        }

        route("/{groupId}") {
            get {
                val groupId =
                    call.parameters.typedId("groupId", ::GroupId)
                        ?: return@get call.respond(HttpStatusCode.BadRequest)
                val toastMsg =
                    when (call.request.queryParameters["saved"]) {
                        "member_added" -> EnglishStrings.TOAST_GROUP_MEMBER_ADDED
                        "member_removed" -> EnglishStrings.TOAST_GROUP_MEMBER_REMOVED
                        else -> null
                    }
                call.respondGroupDetail(
                    detail,
                    groupId,
                    HttpStatusCode.OK,
                    toastMessage = toastMsg,
                    editing = call.request.queryParameters["edit"] != null,
                )
            }

            get("/search-users") {
                val groupId =
                    call.parameters.typedId("groupId", ::GroupId)
                        ?: return@get call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                respondUserSearch(
                    call,
                    workspace,
                    userRepository,
                    actionUrl = "/admin/workspaces/${workspace.slug}/groups/${groupId.value}/add-member",
                )
            }

            post("/edit") {
                val groupId =
                    call.parameters.typedId("groupId", ::GroupId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                val params = call.receiveParameters()
                val result =
                    roleGroupService.updateGroup(
                        groupId,
                        workspace.id,
                        name = params["name"]?.trim() ?: "",
                        description = params["description"]?.trim()?.takeIf { it.isNotBlank() },
                        actor = call.adminActor(),
                    )
                call.redirectOrRefuseGroup(
                    result,
                    detail,
                    groupId,
                    "/admin/workspaces/$slug/groups/${groupId.value}",
                    draft = EditDraft(params["name"] ?: "", params["description"]),
                )
            }

            post("/delete") {
                val groupId =
                    call.parameters.typedId("groupId", ::GroupId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                // The delete button is already disabled while subgroups exist; this covers a
                // stale page or a direct POST, so the reason is stated instead of swallowed.
                val result = roleGroupService.deleteGroup(groupId, workspace.id, call.adminActor())
                call.redirectOrRefuseGroup(
                    result,
                    detail,
                    groupId,
                    "/admin/workspaces/$slug/groups",
                    goneIsDone = true,
                )
            }

            post("/assign-role") {
                val groupId =
                    call.parameters.typedId("groupId", ::GroupId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                val roleId =
                    call.receiveParameters().typedId("roleId", ::RoleId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val result = roleGroupService.assignRoleToGroup(groupId, roleId, workspace.id, call.adminActor())
                call.redirectOrRefuseGroup(
                    result,
                    detail,
                    groupId,
                    "/admin/workspaces/$slug/groups/${groupId.value}",
                )
            }

            post("/unassign-role") {
                val groupId =
                    call.parameters.typedId("groupId", ::GroupId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                val roleId =
                    call.receiveParameters().typedId("roleId", ::RoleId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val result = roleGroupService.unassignRoleFromGroup(groupId, roleId, workspace.id, call.adminActor())
                call.redirectOrRefuseGroup(
                    result,
                    detail,
                    groupId,
                    "/admin/workspaces/$slug/groups/${groupId.value}",
                )
            }

            post("/add-member") {
                val groupId =
                    call.parameters.typedId("groupId", ::GroupId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                val userId =
                    call.receiveParameters().typedId("userId", ::UserId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val result = roleGroupService.addUserToGroup(userId, groupId, workspace.id, call.adminActor())
                call.redirectOrRefuseGroup(
                    result,
                    detail,
                    groupId,
                    "/admin/workspaces/$slug/groups/${groupId.value}?saved=member_added",
                )
            }

            post("/remove-member") {
                val groupId =
                    call.parameters.typedId("groupId", ::GroupId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val workspace = call.attributes[WorkspaceAttr]
                val slug = workspace.slug
                val userId =
                    call.receiveParameters().typedId("userId", ::UserId)
                        ?: return@post call.respond(HttpStatusCode.BadRequest)
                val result = roleGroupService.removeUserFromGroup(userId, groupId, workspace.id, call.adminActor())
                call.redirectOrRefuseGroup(
                    result,
                    detail,
                    groupId,
                    "/admin/workspaces/$slug/groups/${groupId.value}?saved=member_removed",
                )
            }
        }
    }
}

/** What the role and group pages read besides the role or group itself. */
private class RbacDetail(
    val roleGroupService: RoleGroupService,
    val applicationRepository: ApplicationRepository,
)

// A refused change re-renders the detail page with the service's reason; the page itself
// answers 404 when the role or group is not in this workspace. With [goneIsDone] (delete), a
// target that is already gone, such as on a double submit, goes to [successUrl] instead. A
// refused edit keeps what the admin typed in [draft].
private suspend fun ApplicationCall.redirectOrRefuseRole(
    result: AdminResult<*>,
    detail: RbacDetail,
    roleId: RoleId,
    successUrl: String,
    draft: EditDraft? = null,
    goneIsDone: Boolean = false,
) = when (result) {
    is AdminResult.Success -> respondRedirect(successUrl)
    is AdminResult.Failure ->
        respondRoleDetail(
            detail,
            roleId,
            HttpStatusCode.UnprocessableEntity,
            error = result.error.message,
            draft = draft,
            goneUrl = successUrl.takeIf { goneIsDone },
        )
}

private suspend fun ApplicationCall.redirectOrRefuseGroup(
    result: AdminResult<*>,
    detail: RbacDetail,
    groupId: GroupId,
    successUrl: String,
    draft: EditDraft? = null,
    goneIsDone: Boolean = false,
) = when (result) {
    is AdminResult.Success -> respondRedirect(successUrl)
    is AdminResult.Failure ->
        respondGroupDetail(
            detail,
            groupId,
            HttpStatusCode.UnprocessableEntity,
            error = result.error.message,
            draft = draft,
            goneUrl = successUrl.takeIf { goneIsDone },
        )
}

private suspend fun ApplicationCall.respondRoleDetail(
    detail: RbacDetail,
    roleId: RoleId,
    status: HttpStatusCode,
    toastMessage: String? = null,
    error: String? = null,
    draft: EditDraft? = null,
    goneUrl: String? = null,
    editing: Boolean = false,
) {
    val workspace = attributes[WorkspaceAttr]
    val service = detail.roleGroupService
    val roles = service.listRoles(workspace.id)
    val role = roles.find { it.id == roleId } ?: return respondGone(goneUrl)
    val groups = service.listGroups(workspace.id)
    val page =
        RoleDetailPage(
            workspace = workspace,
            role = role,
            allRoles = roles,
            holders = service.whoHasRole(workspace.id, roleId, roles, groups, ROLE_HOLDERS_SHOWN),
            groups = groups,
            applications = detail.applicationRepository.findByTenantId(workspace.id),
            allWorkspaces = attributes[WsPairsAttr],
            loggedInAs = sessions.get<AdminSession>()!!.username,
            toastMessage = toastMessage,
            error = error,
            draft = draft ?: if (editing) EditDraft(role.name, role.description) else null,
        )
    respondHtml(status, AdminView.roleDetailPage(page))
}

private suspend fun ApplicationCall.respondGroupDetail(
    detail: RbacDetail,
    groupId: GroupId,
    status: HttpStatusCode,
    toastMessage: String? = null,
    error: String? = null,
    draft: EditDraft? = null,
    goneUrl: String? = null,
    editing: Boolean = false,
) {
    val workspace = attributes[WorkspaceAttr]
    val service = detail.roleGroupService
    val groups = service.listGroups(workspace.id)
    val group = groups.find { it.id == groupId } ?: return respondGone(goneUrl)
    val page =
        GroupDetailPage(
            workspace = workspace,
            group = group,
            allGroups = groups,
            allRoles = service.listRoles(workspace.id),
            members = service.groupMembers(groupId, workspace.id, GROUP_MEMBERS_SHOWN),
            applications = detail.applicationRepository.findByTenantId(workspace.id),
            allWorkspaces = attributes[WsPairsAttr],
            loggedInAs = sessions.get<AdminSession>()!!.username,
            toastMessage = toastMessage,
            error = error,
            draft = draft ?: if (editing) EditDraft(group.name, group.description) else null,
        )
    respondHtml(status, AdminView.groupDetailPage(page))
}

private suspend fun ApplicationCall.respondGone(goneUrl: String?) =
    if (goneUrl != null) respondRedirect(goneUrl) else respond(HttpStatusCode.NotFound)

private const val MAX_SEARCH_QUERY_LENGTH = 100
private const val MAX_SEARCH_RESULTS = 20

private suspend fun respondUserSearch(
    call: ApplicationCall,
    workspace: Tenant,
    userRepository: UserRepository,
    actionUrl: String,
) {
    val q =
        call.request.queryParameters["q"]
            ?.trim()
            ?.take(MAX_SEARCH_QUERY_LENGTH)
            ?.takeIf { it.isNotEmpty() }
    if (q == null) {
        call.respondText("", ContentType.Text.Html)
        return
    }
    val excludeIds =
        call.request.queryParameters["exclude"]
            ?.split(",")
            ?.take(500)
            ?.mapNotNull { it.trim().toIntOrNull()?.let { id -> UserId(id) } }
            ?.toSet() ?: emptySet()
    val users =
        userRepository
            .findByTenantId(workspace.id, q)
            .filter { it.id !in excludeIds }
            .take(MAX_SEARCH_RESULTS)
    call.respondText(
        renderFragment {
            entityPickerResults(
                items =
                    users.mapNotNull { u ->
                        u.id?.let { uid -> uid.value.toString() to "${u.username} (${u.email})" }
                    },
                idField = "userId",
                actionUrl = actionUrl,
            )
        },
        ContentType.Text.Html,
    )
}
