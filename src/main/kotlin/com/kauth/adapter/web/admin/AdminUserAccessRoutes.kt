package com.kauth.adapter.web.admin

import com.kauth.domain.model.GroupId
import com.kauth.domain.model.RoleId
import com.kauth.domain.model.UserId
import com.kauth.domain.service.AdminError
import com.kauth.domain.service.AdminResult
import com.kauth.domain.service.RoleGroupService
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.post

/**
 * A user's roles and groups, managed from the user's own page (mounted under `/users/{userId}`).
 *
 * A role or group outside this workspace answers 404, as the role and group pages do; a change
 * the service refuses re-renders the user page with its reason (422).
 */
internal fun Route.adminUserAccessRoutes(
    roleGroupService: RoleGroupService,
    detail: UserDetailLoader,
) {
    post("/roles") {
        val userId = call.parameters.typedId("userId", ::UserId) ?: return@post call.respond(HttpStatusCode.BadRequest)
        val roleId =
            call.receiveParameters().typedId("roleId", ::RoleId)
                ?: return@post call.respond(HttpStatusCode.BadRequest)
        val tenantId = call.adminContext().workspace.id
        if (roleGroupService.listRoles(tenantId).none { it.id == roleId }) {
            return@post call.respond(HttpStatusCode.NotFound)
        }
        call.afterAccessChange(
            roleGroupService.assignRoleToUser(userId, roleId, tenantId, call.adminActor()),
            userId,
            detail,
        )
    }

    post("/roles/{roleId}/remove") {
        val userId = call.parameters.typedId("userId", ::UserId) ?: return@post call.respond(HttpStatusCode.BadRequest)
        val roleId = call.parameters.typedId("roleId", ::RoleId) ?: return@post call.respond(HttpStatusCode.BadRequest)
        val tenantId = call.adminContext().workspace.id
        if (roleGroupService.listRoles(tenantId).none { it.id == roleId }) {
            return@post call.respond(HttpStatusCode.NotFound)
        }
        call.afterAccessChange(
            roleGroupService.unassignRoleFromUser(userId, roleId, tenantId, call.adminActor()),
            userId,
            detail,
        )
    }

    post("/groups") {
        val userId = call.parameters.typedId("userId", ::UserId) ?: return@post call.respond(HttpStatusCode.BadRequest)
        val groupId =
            call.receiveParameters().typedId("groupId", ::GroupId)
                ?: return@post call.respond(HttpStatusCode.BadRequest)
        val tenantId = call.adminContext().workspace.id
        if (roleGroupService.listGroups(tenantId).none { it.id == groupId }) {
            return@post call.respond(HttpStatusCode.NotFound)
        }
        call.afterAccessChange(
            roleGroupService.addUserToGroup(userId, groupId, tenantId, call.adminActor()),
            userId,
            detail,
        )
    }

    post("/groups/{groupId}/remove") {
        val userId = call.parameters.typedId("userId", ::UserId) ?: return@post call.respond(HttpStatusCode.BadRequest)
        val groupId =
            call.parameters.typedId("groupId", ::GroupId) ?: return@post call.respond(HttpStatusCode.BadRequest)
        val tenantId = call.adminContext().workspace.id
        if (roleGroupService.listGroups(tenantId).none { it.id == groupId }) {
            return@post call.respond(HttpStatusCode.NotFound)
        }
        call.afterAccessChange(
            roleGroupService.removeUserFromGroup(userId, groupId, tenantId, call.adminActor()),
            userId,
            detail,
        )
    }
}

private suspend fun ApplicationCall.afterAccessChange(
    result: AdminResult<Unit>,
    userId: UserId,
    detail: UserDetailLoader,
) = when (result) {
    is AdminResult.Success ->
        respondRedirect("/admin/workspaces/${adminContext().slug}/users/${userId.value}#roles")
    is AdminResult.Failure ->
        if (result.error is AdminError.NotFound) {
            respond(HttpStatusCode.NotFound)
        } else {
            detail.respond(
                this,
                userId,
                HttpStatusCode.UnprocessableEntity,
                UserDetailNotices(accessError = result.error.message),
            )
        }
}
