package com.kauth.domain.port

import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleId
import com.kauth.domain.model.RoleScope
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId

/**
 * Port for role persistence — tenant-scoped CRUD + assignment operations.
 *
 * All queries are scoped to a tenant. Cross-tenant role access is architecturally impossible.
 */
interface RoleRepository {
    fun findById(id: RoleId): Role?

    fun findByName(
        tenantId: TenantId,
        name: String,
        scope: RoleScope,
        clientId: ApplicationId? = null,
    ): Role?

    fun findByTenantId(tenantId: TenantId): List<Role>

    fun findByClientId(
        tenantId: TenantId,
        clientId: ApplicationId,
    ): List<Role>

    fun save(role: Role): Role

    fun update(role: Role): Role

    fun delete(roleId: RoleId)

    // Composite role management
    fun addChildRole(
        parentRoleId: RoleId,
        childRoleId: RoleId,
    )

    fun removeChildRole(
        parentRoleId: RoleId,
        childRoleId: RoleId,
    )

    fun findChildRoleIds(roleId: RoleId): List<RoleId>

    /** Returns all parent→children composite mappings for roles in the given tenant (single query). */
    fun findAllChildMappings(tenantId: TenantId): Map<RoleId, List<RoleId>>

    // User ↔ Role assignment
    fun assignRoleToUser(
        userId: UserId,
        roleId: RoleId,
    )

    fun unassignRoleFromUser(
        userId: UserId,
        roleId: RoleId,
    )

    fun findRolesForUser(userId: UserId): List<Role>

    fun findUserIdsForRole(roleId: RoleId): List<UserId>

    /**
     * Resolves all effective roles for a user, including:
     *   - Directly assigned roles
     *   - Roles inherited from groups (and ancestor groups)
     *   - Roles inherited via composite role expansion
     *
     * This is the method that [TokenPort] should use when building token claims.
     */
    fun resolveEffectiveRoles(
        userId: UserId,
        tenantId: TenantId,
    ): List<Role>

    /**
     * Everyone in [tenantId] whose effective roles, resolved as [resolveEffectiveRoles] does,
     * include a role named [roleName] of any scope. One query, not one per user.
     */
    fun findUserIdsWithEffectiveRole(
        tenantId: TenantId,
        roleName: String,
    ): Set<UserId>

    // Client default roles — granted on self-registration through a client

    /** Returns the roles configured as defaults for [clientId]. */
    fun findDefaultRolesForClient(clientId: ApplicationId): List<Role>

    /**
     * Replaces the full set of default roles for [clientId] with [roleIds].
     * Atomic — clears the prior set, then inserts the new one.
     */
    fun setDefaultRolesForClient(
        clientId: ApplicationId,
        roleIds: List<RoleId>,
    )
}
