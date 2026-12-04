package com.kauth.domain.service

import com.kauth.domain.model.Group
import com.kauth.domain.model.GroupId
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleHolder
import com.kauth.domain.model.RoleId
import com.kauth.domain.model.RoleReason
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.port.GroupRepository
import com.kauth.domain.port.RoleRepository
import com.kauth.domain.port.UserRepository

/**
 * Who ends up with a role, by the same rules as `RoleRepository.resolveEffectiveRoles`: a role
 * assigned to the user or to any group they are in or below, expanded through included roles.
 */
internal class RoleHolders(
    private val roleRepository: RoleRepository,
    private val groupRepository: GroupRepository,
    private val userRepository: UserRepository,
) {
    /** [roles] and [groups] are the workspace's, roles with included roles and groups with roles filled in. */
    fun of(
        tenantId: TenantId,
        roleId: RoleId,
        roles: List<Role>,
        groups: List<Group>,
    ): List<RoleHolder> {
        val tenantRoles = roles.filter { it.tenantId == tenantId }
        if (tenantRoles.none { it.id == roleId }) return emptyList()
        val granting = rolesGranting(roleId, tenantRoles)
        val reasons = mutableMapOf<UserId, LinkedHashSet<RoleReason>>()

        fun add(
            userId: UserId,
            held: Role,
            through: RoleReason.ViaGroup?,
        ) {
            val reason = if (held.id == roleId) through ?: RoleReason.Direct else RoleReason.ViaRole(held, through)
            reasons.getOrPut(userId) { linkedSetOf() }.add(reason)
        }

        granting.values.forEach { held ->
            roleRepository.findUserIdsForRole(held.id!!).forEach { add(it, held, null) }
        }
        val tenantGroups = groups.filter { it.tenantId == tenantId }
        groupGrants(tenantGroups, granting).forEach { (userId, held, via) -> add(userId, held, via) }

        if (reasons.isEmpty()) return emptyList()
        return userRepository
            .findByIds(reasons.keys, tenantId)
            .mapNotNull { user -> reasons[user.id]?.let { RoleHolder(user, it.toList()) } }
            .sortedBy { it.user.username.lowercase() }
    }

    private data class GroupGrant(
        val userId: UserId,
        val held: Role,
        val via: RoleReason.ViaGroup,
    )

    private fun groupGrants(
        groups: List<Group>,
        granting: Map<RoleId, Role>,
    ): List<GroupGrant> {
        val childrenOf = groups.groupBy { it.parentGroupId }
        val grantingGroups = groups.filter { g -> g.roleIds.any { it in granting } }
        if (grantingGroups.isEmpty()) return emptyList()

        val reach = grantingGroups.associateWith { subtree(it, childrenOf) }
        val members =
            groupRepository.findUserIdsForGroups(
                reach.values
                    .flatten()
                    .mapNotNull { it.id }
                    .distinct(),
            )
        return grantingGroups.flatMap { grantedBy ->
            val held = grantedBy.roleIds.mapNotNull { granting[it] }
            reach.getValue(grantedBy).flatMap { group ->
                val via = RoleReason.ViaGroup(group, grantedBy)
                members[group.id].orEmpty().flatMap { userId -> held.map { GroupGrant(userId, it, via) } }
            }
        }
    }

    /** [root] and every group below it; a parent loop stops at the first repeat. */
    private fun subtree(
        root: Group,
        childrenOf: Map<GroupId?, List<Group>>,
    ): List<Group> {
        val seen = mutableSetOf<GroupId>()
        val out = mutableListOf<Group>()
        val queue = ArrayDeque(listOf(root))
        while (queue.isNotEmpty()) {
            val group = queue.removeFirst()
            val id = group.id ?: continue
            if (!seen.add(id)) continue
            out += group
            queue.addAll(childrenOf[id].orEmpty())
        }
        return out
    }
}

/** Every role whose included roles, followed all the way down, reach [roleId]; [roleId] itself too. */
internal fun rolesGranting(
    roleId: RoleId,
    roles: List<Role>,
): Map<RoleId, Role> {
    val byId = roles.filter { it.id != null }.associateBy { it.id!! }
    val parentsOf = mutableMapOf<RoleId, MutableList<RoleId>>()
    byId.values.forEach { parent ->
        parent.childRoleIds.forEach { parentsOf.getOrPut(it) { mutableListOf() } += parent.id!! }
    }
    val found = linkedMapOf<RoleId, Role>()
    val queue = ArrayDeque(listOf(roleId))
    while (queue.isNotEmpty()) {
        val id = queue.removeFirst()
        val role = byId[id] ?: continue
        if (found.put(id, role) != null) continue
        queue.addAll(parentsOf[id].orEmpty())
    }
    return found
}

/** [role] and every role it includes, followed all the way down; a loop stops at the first repeat. */
fun rolesIncludedBy(
    role: Role,
    roles: List<Role>,
): List<Role> {
    val byId = roles.filter { it.id != null }.associateBy { it.id!! }
    val found = linkedMapOf<RoleId, Role>()
    val queue = ArrayDeque(listOf(role))
    while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        val id = current.id ?: continue
        if (found.put(id, current) != null) continue
        queue.addAll(current.childRoleIds.mapNotNull { byId[it] })
    }
    return found.values.toList()
}
