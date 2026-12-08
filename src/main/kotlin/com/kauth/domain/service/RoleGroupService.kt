package com.kauth.domain.service

import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditActor
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.Group
import com.kauth.domain.model.GroupId
import com.kauth.domain.model.GroupMembers
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleHolderList
import com.kauth.domain.model.RoleId
import com.kauth.domain.model.RoleScope
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.by
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.AuditLogPort
import com.kauth.domain.port.GroupRepository
import com.kauth.domain.port.RoleRepository
import com.kauth.domain.port.TenantRepository
import com.kauth.domain.port.UserRepository

/**
 * Domain service for role and group management.
 *
 * Handles CRUD, assignment, and validation for roles and groups.
 * Composite role cycle detection is enforced here.
 * All mutations are audit-logged.
 */
class RoleGroupService(
    private val roleRepository: RoleRepository,
    private val groupRepository: GroupRepository,
    private val tenantRepository: TenantRepository,
    private val userRepository: UserRepository,
    private val applicationRepository: ApplicationRepository,
    private val auditLog: AuditLogPort,
) {
    // =========================================================================
    // Role CRUD
    // =========================================================================

    fun createRole(
        tenantId: TenantId,
        name: String,
        description: String?,
        scope: RoleScope,
        clientId: ApplicationId?,
        actor: AuditActor? = null,
    ): AdminResult<Role> {
        if (name.isBlank()) {
            return AdminResult.Failure(AdminError.Validation("Role name is required."))
        }
        if (!name.matches(ROLE_NAME_PATTERN)) {
            return AdminResult.Failure(
                AdminError.Validation("Role name may only contain letters, digits, dots, underscores, and hyphens."),
            )
        }
        if (scope == RoleScope.CLIENT && clientId == null) {
            return AdminResult.Failure(AdminError.Validation("Client-scoped roles require a client ID."))
        }
        if (scope == RoleScope.TENANT && clientId != null) {
            return AdminResult.Failure(AdminError.Validation("Tenant-scoped roles must not have a client ID."))
        }

        // Validate client exists in this tenant
        if (clientId != null) {
            val app = applicationRepository.findById(clientId)
            if (app == null || app.tenantId != tenantId) {
                return AdminResult.Failure(AdminError.NotFound("Application not found in this workspace."))
            }
        }

        // Check uniqueness
        if (roleRepository.findByName(tenantId, name, scope, clientId) != null) {
            return AdminResult.Failure(AdminError.Conflict("Role '$name' already exists in this scope."))
        }

        val role =
            roleRepository.save(
                Role(
                    tenantId = tenantId,
                    name = name.trim(),
                    description = description?.trim()?.takeIf { it.isNotBlank() },
                    scope = scope,
                    clientId = clientId,
                ),
            )

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = null,
                clientId = clientId,
                eventType = AuditEventType.ADMIN_ROLE_CREATED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("roleName" to name, "scope" to scope.value),
            ).by(actor),
        )

        return AdminResult.Success(role)
    }

    fun updateRole(
        roleId: RoleId,
        tenantId: TenantId,
        name: String,
        description: String?,
        actor: AuditActor? = null,
    ): AdminResult<Role> {
        val role =
            roleRepository.findById(roleId)
                ?: return AdminResult.Failure(AdminError.NotFound("Role not found."))
        if (role.tenantId != tenantId) {
            return AdminResult.Failure(AdminError.NotFound("Role not found in this workspace."))
        }
        if (name.isBlank()) {
            return AdminResult.Failure(AdminError.Validation("Role name is required."))
        }
        if (!name.matches(ROLE_NAME_PATTERN)) {
            return AdminResult.Failure(
                AdminError.Validation("Role name may only contain letters, digits, dots, underscores, and hyphens."),
            )
        }

        // Check uniqueness if name changed
        if (name != role.name) {
            if (roleRepository.findByName(tenantId, name, role.scope, role.clientId) != null) {
                return AdminResult.Failure(AdminError.Conflict("Role '$name' already exists in this scope."))
            }
        }

        val updated =
            roleRepository.update(
                role.copy(
                    name = name.trim(),
                    description = description?.trim()?.takeIf { it.isNotBlank() },
                ),
            )

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = null,
                clientId = role.clientId,
                eventType = AuditEventType.ADMIN_ROLE_UPDATED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("roleId" to roleId.value.toString(), "roleName" to name),
            ).by(actor),
        )

        return AdminResult.Success(updated)
    }

    fun deleteRole(
        roleId: RoleId,
        tenantId: TenantId,
        actor: AuditActor? = null,
    ): AdminResult<Unit> {
        val role =
            roleRepository.findById(roleId)
                ?: return AdminResult.Failure(AdminError.NotFound("Role not found."))
        if (role.tenantId != tenantId) {
            return AdminResult.Failure(AdminError.NotFound("Role not found in this workspace."))
        }

        roleRepository.delete(roleId)

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = null,
                clientId = role.clientId,
                eventType = AuditEventType.ADMIN_ROLE_DELETED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("roleName" to role.name),
            ).by(actor),
        )

        return AdminResult.Success(Unit)
    }

    fun listRoles(tenantId: TenantId): List<Role> {
        val roles = roleRepository.findByTenantId(tenantId)
        val childMappings = roleRepository.findAllChildMappings(tenantId)
        return roles.map { role ->
            val children = childMappings[role.id]
            if (children != null) role.copy(childRoleIds = children) else role
        }
    }

    fun listClientRoles(
        tenantId: TenantId,
        clientId: ApplicationId,
    ): List<Role> = roleRepository.findByClientId(tenantId, clientId)

    // =========================================================================
    // Composite role management
    // =========================================================================

    fun addChildRole(
        parentRoleId: RoleId,
        childRoleId: RoleId,
        tenantId: TenantId,
    ): AdminResult<Unit> {
        val parent =
            roleRepository.findById(parentRoleId)
                ?: return AdminResult.Failure(AdminError.NotFound("Parent role not found."))
        val child =
            roleRepository.findById(childRoleId)
                ?: return AdminResult.Failure(AdminError.NotFound("Child role not found."))
        if (parent.tenantId != tenantId || child.tenantId != tenantId) {
            return AdminResult.Failure(AdminError.Validation("Both roles must belong to the same workspace."))
        }
        if (parentRoleId == childRoleId) {
            return AdminResult.Failure(AdminError.Validation("A role cannot include itself."))
        }

        // Cycle detection: would adding this edge create a cycle?
        if (wouldCreateCycle(parentRoleId, childRoleId)) {
            return AdminResult.Failure(
                AdminError.Validation("Adding this child role would create a circular dependency."),
            )
        }

        if (childRoleId !in roleRepository.findChildRoleIds(parentRoleId)) {
            roleRepository.addChildRole(parentRoleId, childRoleId)
        }
        return AdminResult.Success(Unit)
    }

    fun removeChildRole(
        parentRoleId: RoleId,
        childRoleId: RoleId,
        tenantId: TenantId,
    ): AdminResult<Unit> {
        val parent =
            roleRepository.findById(parentRoleId)
                ?: return AdminResult.Failure(AdminError.NotFound("Parent role not found."))
        if (parent.tenantId != tenantId) {
            return AdminResult.Failure(AdminError.NotFound("Role not found in this workspace."))
        }

        roleRepository.removeChildRole(parentRoleId, childRoleId)
        return AdminResult.Success(Unit)
    }

    /**
     * Detects if adding parentId → childId would create a cycle.
     * Walks the existing children of [childRoleId] to see if [parentRoleId] is reachable.
     */
    private fun wouldCreateCycle(
        parentRoleId: RoleId,
        childRoleId: RoleId,
    ): Boolean {
        val visited = mutableSetOf(parentRoleId)
        val queue = ArrayDeque(listOf(childRoleId))
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (current == parentRoleId) return true
            if (!visited.add(current)) continue
            queue.addAll(roleRepository.findChildRoleIds(current))
        }
        return false
    }

    // =========================================================================
    // User ↔ Role assignment
    // =========================================================================

    fun assignRoleToUser(
        userId: UserId,
        roleId: RoleId,
        tenantId: TenantId,
        actor: AuditActor? = null,
    ): AdminResult<Unit> {
        val user =
            userRepository.findById(userId, tenantId)
                ?: return AdminResult.Failure(AdminError.NotFound("User not found."))
        val role =
            roleRepository.findById(roleId)
                ?: return AdminResult.Failure(AdminError.NotFound("Role not found."))
        if (role.tenantId != tenantId) {
            return AdminResult.Failure(AdminError.Validation("User and role must belong to the same workspace."))
        }

        // Already held: nothing changes, so nothing is recorded.
        if (holdsRole(userId, roleId)) return AdminResult.Success(Unit)
        roleRepository.assignRoleToUser(userId, roleId)

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = userId,
                clientId = role.clientId,
                eventType = AuditEventType.ADMIN_ROLE_ASSIGNED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("roleName" to role.name, "username" to user.username),
            ).by(actor),
        )

        return AdminResult.Success(Unit)
    }

    fun unassignRoleFromUser(
        userId: UserId,
        roleId: RoleId,
        tenantId: TenantId,
        actor: AuditActor? = null,
    ): AdminResult<Unit> {
        val user =
            userRepository.findById(userId, tenantId)
                ?: return AdminResult.Failure(AdminError.NotFound("User not found."))
        val role =
            roleRepository.findById(roleId)
                ?: return AdminResult.Failure(AdminError.NotFound("Role not found."))
        if (role.tenantId != tenantId) {
            return AdminResult.Failure(AdminError.Validation("User and role must belong to the same workspace."))
        }

        if (!holdsRole(userId, roleId)) return AdminResult.Success(Unit)
        roleRepository.unassignRoleFromUser(userId, roleId)

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = userId,
                clientId = role.clientId,
                eventType = AuditEventType.ADMIN_ROLE_UNASSIGNED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("roleName" to role.name, "username" to user.username),
            ).by(actor),
        )

        return AdminResult.Success(Unit)
    }

    /**
     * Resolves a role reference that is either a numeric role id or a role
     * name. Names are matched tenant-wide; an ambiguous name (the same name
     * used in more than one scope) is rejected so the caller falls back to
     * the numeric id. Lets integrators address roles by stable name instead
     * of an environment-specific SERIAL id.
     */
    fun resolveRole(
        tenantId: TenantId,
        ref: String,
    ): AdminResult<Role> {
        ref.trim().toIntOrNull()?.let { idValue ->
            val role = roleRepository.findById(RoleId(idValue))
            return if (role != null && role.tenantId == tenantId) {
                AdminResult.Success(role)
            } else {
                AdminResult.Failure(AdminError.NotFound("Role not found."))
            }
        }
        val matches = roleRepository.findByTenantId(tenantId).filter { it.name == ref.trim() }
        return when (matches.size) {
            0 -> AdminResult.Failure(AdminError.NotFound("No role named '${ref.trim()}'."))
            1 -> AdminResult.Success(matches.single())
            else ->
                AdminResult.Failure(
                    AdminError.Validation(
                        "Role name '${ref.trim()}' is ambiguous across scopes — use the numeric role id.",
                    ),
                )
        }
    }

    fun getRolesForUser(userId: UserId): List<Role> = roleRepository.findRolesForUser(userId)

    private fun holdsRole(
        userId: UserId,
        roleId: RoleId,
    ): Boolean = roleRepository.findRolesForUser(userId).any { it.id == roleId }

    private fun isMember(
        userId: UserId,
        groupId: GroupId,
    ): Boolean = groupRepository.findGroupsForUser(userId).any { it.id == groupId }

    /**
     * Everyone in [tenantId] who ends up with [roleId], and why; empty when the role is not in [tenantId].
     * Only the first [limit] by username are loaded; the total and the per-group counts cover everyone.
     * A caller that already loaded [listRoles] and [listGroups] passes them to save loading them again.
     */
    fun whoHasRole(
        tenantId: TenantId,
        roleId: RoleId,
        roles: List<Role> = listRoles(tenantId),
        groups: List<Group> = listGroups(tenantId),
        limit: Int,
    ): RoleHolderList =
        RoleHolders(roleRepository, groupRepository, userRepository).of(tenantId, roleId, roles, groups, limit)

    fun getEffectiveRolesForUser(
        userId: UserId,
        tenantId: TenantId,
    ): List<Role> = roleRepository.resolveEffectiveRoles(userId, tenantId)

    // =========================================================================
    // Client default roles — granted automatically on self-registration
    // =========================================================================

    /** Returns the roles configured as registration defaults for [clientId]. */
    fun getClientDefaultRoles(
        tenantId: TenantId,
        clientId: ApplicationId,
    ): AdminResult<List<Role>> {
        val app = applicationRepository.findById(clientId)
        if (app == null || app.tenantId != tenantId) {
            return AdminResult.Failure(AdminError.NotFound("Application not found in this workspace."))
        }
        return AdminResult.Success(roleRepository.findDefaultRolesForClient(clientId))
    }

    /**
     * Replaces the full set of default roles for [clientId].
     *
     * Scope guard: a client-scoped role may only be a default for its own
     * client — otherwise the table becomes a privilege-escalation vector
     * (client A handing out client B's roles to every new user).
     */
    fun setClientDefaultRoles(
        tenantId: TenantId,
        clientId: ApplicationId,
        roleIds: List<RoleId>,
        actor: AuditActor? = null,
    ): AdminResult<Unit> {
        val app = applicationRepository.findById(clientId)
        if (app == null || app.tenantId != tenantId) {
            return AdminResult.Failure(AdminError.NotFound("Application not found in this workspace."))
        }
        val distinct = roleIds.distinct()
        for (roleId in distinct) {
            val role =
                roleRepository.findById(roleId)
                    ?: return AdminResult.Failure(AdminError.NotFound("Role not found."))
            if (role.tenantId != tenantId) {
                return AdminResult.Failure(
                    AdminError.Validation("Role '${role.name}' does not belong to this workspace."),
                )
            }
            if (role.scope == RoleScope.CLIENT && role.clientId != clientId) {
                return AdminResult.Failure(
                    AdminError.Validation(
                        "Role '${role.name}' is scoped to a different application and cannot be a default here.",
                    ),
                )
            }
        }

        roleRepository.setDefaultRolesForClient(clientId, distinct)

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = null,
                clientId = clientId,
                eventType = AuditEventType.ADMIN_CLIENT_UPDATED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("change" to "default_roles", "count" to distinct.size.toString()),
            ).by(actor),
        )

        return AdminResult.Success(Unit)
    }

    // =========================================================================
    // Group CRUD
    // =========================================================================

    fun createGroup(
        tenantId: TenantId,
        name: String,
        description: String?,
        parentGroupId: GroupId?,
        actor: AuditActor? = null,
    ): AdminResult<Group> {
        if (name.isBlank()) {
            return AdminResult.Failure(AdminError.Validation("Group name is required."))
        }

        // Validate parent group if specified
        if (parentGroupId != null) {
            val parent = groupRepository.findById(parentGroupId)
            if (parent == null || parent.tenantId != tenantId) {
                return AdminResult.Failure(AdminError.NotFound("Parent group not found in this workspace."))
            }
        }

        // Check uniqueness within siblings
        if (groupRepository.findByName(tenantId, name, parentGroupId) != null) {
            return AdminResult.Failure(AdminError.Conflict("Group '$name' already exists at this level."))
        }

        val group =
            groupRepository.save(
                Group(
                    tenantId = tenantId,
                    name = name.trim(),
                    description = description?.trim()?.takeIf { it.isNotBlank() },
                    parentGroupId = parentGroupId,
                ),
            )

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = null,
                clientId = null,
                eventType = AuditEventType.ADMIN_GROUP_CREATED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("groupName" to name),
            ).by(actor),
        )

        return AdminResult.Success(group)
    }

    fun updateGroup(
        groupId: GroupId,
        tenantId: TenantId,
        name: String,
        description: String?,
        actor: AuditActor? = null,
    ): AdminResult<Group> {
        val group =
            groupRepository.findById(groupId)
                ?: return AdminResult.Failure(AdminError.NotFound("Group not found."))
        if (group.tenantId != tenantId) {
            return AdminResult.Failure(AdminError.NotFound("Group not found in this workspace."))
        }
        if (name.isBlank()) {
            return AdminResult.Failure(AdminError.Validation("Group name is required."))
        }

        if (name != group.name) {
            if (groupRepository.findByName(tenantId, name, group.parentGroupId) != null) {
                return AdminResult.Failure(AdminError.Conflict("Group '$name' already exists at this level."))
            }
        }

        val updated =
            groupRepository.update(
                group.copy(
                    name = name.trim(),
                    description = description?.trim()?.takeIf { it.isNotBlank() },
                ),
            )

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = null,
                clientId = null,
                eventType = AuditEventType.ADMIN_GROUP_UPDATED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("groupId" to groupId.value.toString(), "groupName" to name),
            ).by(actor),
        )

        return AdminResult.Success(updated)
    }

    fun deleteGroup(
        groupId: GroupId,
        tenantId: TenantId,
        actor: AuditActor? = null,
    ): AdminResult<Unit> {
        val group =
            groupRepository.findById(groupId)
                ?: return AdminResult.Failure(AdminError.NotFound("Group not found."))
        if (group.tenantId != tenantId) {
            return AdminResult.Failure(AdminError.NotFound("Group not found in this workspace."))
        }

        // The database refuses this delete too (V61), but a constraint violation tells an
        // operator nothing about which subgroups are in the way.
        val children = groupRepository.findChildren(groupId)
        if (children.isNotEmpty()) {
            return AdminResult.Failure(
                AdminError.Conflict(
                    childGroupsBlockDeleteMessage(group.name, children),
                    kind = ConflictKind.DEPENDENT_RESOURCES,
                ),
            )
        }

        groupRepository.delete(groupId)

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = null,
                clientId = null,
                eventType = AuditEventType.ADMIN_GROUP_DELETED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("groupName" to group.name),
            ).by(actor),
        )

        return AdminResult.Success(Unit)
    }

    fun listGroups(tenantId: TenantId): List<Group> = groupRepository.findByTenantId(tenantId)

    // =========================================================================
    // Group ↔ Role assignment
    // =========================================================================

    fun assignRoleToGroup(
        groupId: GroupId,
        roleId: RoleId,
        tenantId: TenantId,
        actor: AuditActor? = null,
    ): AdminResult<Unit> {
        val group =
            groupRepository.findById(groupId)
                ?: return AdminResult.Failure(AdminError.NotFound("Group not found."))
        val role =
            roleRepository.findById(roleId)
                ?: return AdminResult.Failure(AdminError.NotFound("Role not found."))
        if (group.tenantId != tenantId || role.tenantId != tenantId) {
            return AdminResult.Failure(AdminError.Validation("Group and role must belong to the same workspace."))
        }

        if (roleId in groupRepository.findRoleIdsForGroup(groupId)) return AdminResult.Success(Unit)
        groupRepository.assignRoleToGroup(groupId, roleId)

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = null,
                clientId = role.clientId,
                eventType = AuditEventType.ADMIN_GROUP_ROLE_ASSIGNED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("groupName" to group.name, "roleName" to role.name),
            ).by(actor),
        )

        return AdminResult.Success(Unit)
    }

    fun unassignRoleFromGroup(
        groupId: GroupId,
        roleId: RoleId,
        tenantId: TenantId,
        actor: AuditActor? = null,
    ): AdminResult<Unit> {
        val group =
            groupRepository.findById(groupId)
                ?: return AdminResult.Failure(AdminError.NotFound("Group not found."))
        if (group.tenantId != tenantId) {
            return AdminResult.Failure(AdminError.NotFound("Group not found in this workspace."))
        }

        val assigned = roleId in groupRepository.findRoleIdsForGroup(groupId)
        groupRepository.unassignRoleFromGroup(groupId, roleId)
        if (!assigned) return AdminResult.Success(Unit)

        val role = roleRepository.findById(roleId)
        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = null,
                clientId = role?.clientId,
                eventType = AuditEventType.ADMIN_GROUP_ROLE_UNASSIGNED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("groupName" to group.name, "roleName" to role?.name.orEmpty()),
            ).by(actor),
        )
        return AdminResult.Success(Unit)
    }

    // =========================================================================
    // User ↔ Group membership
    // =========================================================================

    fun addUserToGroup(
        userId: UserId,
        groupId: GroupId,
        tenantId: TenantId,
        actor: AuditActor? = null,
    ): AdminResult<Unit> {
        val user =
            userRepository.findById(userId, tenantId)
                ?: return AdminResult.Failure(AdminError.NotFound("User not found."))
        val group =
            groupRepository.findById(groupId)
                ?: return AdminResult.Failure(AdminError.NotFound("Group not found."))
        if (group.tenantId != tenantId) {
            return AdminResult.Failure(AdminError.Validation("User and group must belong to the same workspace."))
        }

        if (isMember(userId, groupId)) return AdminResult.Success(Unit)
        groupRepository.addUserToGroup(userId, groupId)

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = userId,
                clientId = null,
                eventType = AuditEventType.ADMIN_GROUP_MEMBER_ADDED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("groupName" to group.name, "username" to user.username),
            ).by(actor),
        )

        return AdminResult.Success(Unit)
    }

    fun removeUserFromGroup(
        userId: UserId,
        groupId: GroupId,
        tenantId: TenantId,
        actor: AuditActor? = null,
    ): AdminResult<Unit> {
        val user =
            userRepository.findById(userId, tenantId)
                ?: return AdminResult.Failure(AdminError.NotFound("User not found."))
        val group =
            groupRepository.findById(groupId)
                ?: return AdminResult.Failure(AdminError.NotFound("Group not found."))
        if (group.tenantId != tenantId) {
            return AdminResult.Failure(AdminError.Validation("User and group must belong to the same workspace."))
        }

        if (!isMember(userId, groupId)) return AdminResult.Success(Unit)
        groupRepository.removeUserFromGroup(userId, groupId)

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = userId,
                clientId = null,
                eventType = AuditEventType.ADMIN_GROUP_MEMBER_REMOVED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("groupName" to group.name, "username" to user.username),
            ).by(actor),
        )

        return AdminResult.Success(Unit)
    }

    fun getGroupsForUser(userId: UserId): List<Group> = groupRepository.findGroupsForUser(userId)

    fun getUserIdsInGroup(groupId: GroupId): List<UserId> = groupRepository.findUserIdsInGroup(groupId)

    fun getUserIdsForRole(roleId: RoleId): List<UserId> = roleRepository.findUserIdsForRole(roleId)

    /** The first [limit] direct members of [groupId] in [tenantId] by username, and how many there are. */
    fun groupMembers(
        groupId: GroupId,
        tenantId: TenantId,
        limit: Int,
    ): GroupMembers {
        val (first, all) = userRepository.firstByUsername(groupRepository.findUserIdsInGroup(groupId), tenantId, limit)
        return GroupMembers(first, all.size)
    }

    /** Returns hydrated User objects assigned to a role. Single batch query. */
    fun getUsersForRole(
        roleId: RoleId,
        tenantId: TenantId,
    ): List<User> {
        val ids = roleRepository.findUserIdsForRole(roleId)
        return if (ids.isEmpty()) emptyList() else userRepository.findByIds(ids, tenantId)
    }
}

// A group with hundreds of children would otherwise put every name in one error string.
private const val NAMED_CHILD_GROUPS_LIMIT = 5

internal fun childGroupsBlockDeleteMessage(
    groupName: String,
    children: List<Group>,
): String {
    val named = children.take(NAMED_CHILD_GROUPS_LIMIT).joinToString(", ") { it.name }
    val remaining = children.size - minOf(children.size, NAMED_CHILD_GROUPS_LIMIT)
    val listed = if (remaining > 0) "$named and $remaining more" else named
    return "Group '$groupName' has ${children.size} subgroup(s): $listed. " +
        "Delete or reparent them before deleting this group."
}

/** The characters a role name may use. */
internal val ROLE_NAME_PATTERN = Regex("[a-zA-Z0-9._-]+")
