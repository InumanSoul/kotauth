package com.kauth.adapter.persistence

import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleId
import com.kauth.domain.model.RoleScope
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.port.RoleRepository
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * The `holders(user_id)` of a role, after `WITH RECURSIVE`: the roles that include it (`granting`),
 * the groups holding one of them and every group below those (`granting_groups`), then the users
 * holding such a role directly or through such a group. Takes the tenant id and role name as its
 * two parameters. UNION ends the walk on included roles that loop back on themselves. Holders are
 * not filtered by workspace: join them to the workspace's users.
 */
internal const val EFFECTIVE_ROLE_HOLDERS_CTE = """granting AS (
    SELECT id FROM roles WHERE tenant_id = ? AND name = ?
    UNION
    SELECT crm.parent_role_id FROM composite_role_mappings crm
    JOIN granting g ON crm.child_role_id = g.id
),
granting_groups AS (
    SELECT gr.group_id AS id FROM group_roles gr JOIN granting g ON gr.role_id = g.id
    UNION
    SELECT grp.id FROM groups grp JOIN granting_groups gg ON grp.parent_group_id = gg.id
),
holders AS (
    SELECT ur.user_id FROM user_roles ur JOIN granting g ON ur.role_id = g.id
    UNION
    SELECT ug.user_id FROM user_groups ug JOIN granting_groups gg ON ug.group_id = gg.id
)"""

/**
 * Postgres implementation of [RoleRepository].
 *
 * Handles role CRUD, composite mappings, user assignments, and the critical
 * [resolveEffectiveRoles] query that aggregates direct + group + composite roles
 * for token claim generation.
 */
class PostgresRoleRepository : RoleRepository {
    // -------------------------------------------------------------------------
    // CRUD
    // -------------------------------------------------------------------------

    override fun findById(id: RoleId): Role? =
        transaction {
            RolesTable
                .selectAll()
                .where { RolesTable.id eq id.value }
                .firstOrNull()
                ?.toRole()
        }

    override fun findByName(
        tenantId: TenantId,
        name: String,
        scope: RoleScope,
        clientId: ApplicationId?,
    ): Role? =
        transaction {
            RolesTable
                .selectAll()
                .where {
                    (RolesTable.tenantId eq tenantId.value) and
                        (RolesTable.name eq name) and
                        (RolesTable.scope eq scope.value) and
                        if (clientId !=
                            null
                        ) {
                            (RolesTable.clientId eq clientId.value)
                        } else {
                            (RolesTable.clientId.isNull())
                        }
                }.firstOrNull()
                ?.toRole()
        }

    override fun findByTenantId(tenantId: TenantId): List<Role> =
        transaction {
            RolesTable
                .selectAll()
                .where { RolesTable.tenantId eq tenantId.value }
                .orderBy(RolesTable.name)
                .map { it.toRole() }
        }

    override fun findByClientId(
        tenantId: TenantId,
        clientId: ApplicationId,
    ): List<Role> =
        transaction {
            RolesTable
                .selectAll()
                .where {
                    (RolesTable.tenantId eq tenantId.value) and
                        (RolesTable.clientId eq clientId.value) and
                        (RolesTable.scope eq RoleScope.CLIENT.value)
                }.orderBy(RolesTable.name)
                .map { it.toRole() }
        }

    override fun save(role: Role): Role =
        transaction {
            val id =
                RolesTable.insert {
                    it[tenantId] = role.tenantId.value
                    it[name] = role.name
                    it[description] = role.description
                    it[scope] = role.scope.value
                    it[clientId] = role.clientId?.value
                    it[createdAt] = OffsetDateTime.now(ZoneOffset.UTC)
                } get RolesTable.id

            role.copy(id = RoleId(id))
        }

    override fun update(role: Role): Role =
        transaction {
            RolesTable.update({ RolesTable.id eq role.id!!.value }) {
                it[name] = role.name
                it[description] = role.description
            }
            role
        }

    override fun delete(roleId: RoleId): Unit =
        transaction {
            // Cascade handles composite_role_mappings, user_roles, group_roles via FK
            RolesTable.deleteWhere { id eq roleId.value }
        }

    // -------------------------------------------------------------------------
    // Composite role management
    // -------------------------------------------------------------------------

    override fun addChildRole(
        parentRoleId: RoleId,
        childRoleId: RoleId,
    ): Unit =
        transaction {
            CompositeRoleMappingsTable.insertIgnore {
                it[this.parentRoleId] = parentRoleId.value
                it[this.childRoleId] = childRoleId.value
            }
        }

    override fun removeChildRole(
        parentRoleId: RoleId,
        childRoleId: RoleId,
    ): Unit =
        transaction {
            CompositeRoleMappingsTable.deleteWhere {
                (CompositeRoleMappingsTable.parentRoleId eq parentRoleId.value) and
                    (CompositeRoleMappingsTable.childRoleId eq childRoleId.value)
            }
        }

    override fun findChildRoleIds(roleId: RoleId): List<RoleId> =
        transaction {
            CompositeRoleMappingsTable
                .selectAll()
                .where { CompositeRoleMappingsTable.parentRoleId eq roleId.value }
                .map { RoleId(it[CompositeRoleMappingsTable.childRoleId]) }
        }

    override fun findAllChildMappings(tenantId: TenantId): Map<RoleId, List<RoleId>> =
        transaction {
            val tenantRoleIds =
                RolesTable
                    .selectAll()
                    .where { RolesTable.tenantId eq tenantId.value }
                    .map { it[RolesTable.id] }
                    .toSet()

            if (tenantRoleIds.isEmpty()) return@transaction emptyMap()

            CompositeRoleMappingsTable
                .selectAll()
                .where { CompositeRoleMappingsTable.parentRoleId inList tenantRoleIds }
                .groupBy { RoleId(it[CompositeRoleMappingsTable.parentRoleId]) }
                .mapValues { (_, rows) -> rows.map { RoleId(it[CompositeRoleMappingsTable.childRoleId]) } }
        }

    // -------------------------------------------------------------------------
    // User ↔ Role assignment
    // -------------------------------------------------------------------------

    override fun assignRoleToUser(
        userId: UserId,
        roleId: RoleId,
    ): Unit =
        transaction {
            UserRolesTable.insertIgnore {
                it[this.userId] = userId.value
                it[this.roleId] = roleId.value
                it[this.assignedAt] = OffsetDateTime.now(ZoneOffset.UTC)
            }
        }

    override fun unassignRoleFromUser(
        userId: UserId,
        roleId: RoleId,
    ): Unit =
        transaction {
            UserRolesTable.deleteWhere {
                (UserRolesTable.userId eq userId.value) and (UserRolesTable.roleId eq roleId.value)
            }
        }

    override fun findRolesForUser(userId: UserId): List<Role> =
        transaction {
            (UserRolesTable innerJoin RolesTable)
                .selectAll()
                .where { UserRolesTable.userId eq userId.value }
                .map { it.toRole() }
        }

    override fun findUserIdsForRole(roleId: RoleId): List<UserId> =
        transaction {
            UserRolesTable
                .selectAll()
                .where { UserRolesTable.roleId eq roleId.value }
                .map { UserId(it[UserRolesTable.userId]) }
        }

    // -------------------------------------------------------------------------
    // Effective role resolution (direct + group + composite expansion)
    // -------------------------------------------------------------------------

    override fun resolveEffectiveRoles(
        userId: UserId,
        tenantId: TenantId,
    ): List<Role> =
        transaction {
            // Step 1: direct user roles
            val directRoleIds =
                UserRolesTable
                    .selectAll()
                    .where { UserRolesTable.userId eq userId.value }
                    .map { it[UserRolesTable.roleId] }
                    .toMutableSet()

            // Step 2: roles from group membership (including ancestor groups via CTE)
            val userGroupIds =
                UserGroupsTable
                    .selectAll()
                    .where { UserGroupsTable.userId eq userId.value }
                    .map { it[UserGroupsTable.groupId] }

            val allGroupIds =
                if (userGroupIds.isEmpty()) {
                    emptySet()
                } else {
                    findAllAncestorGroupIds(userGroupIds)
                }

            if (allGroupIds.isNotEmpty()) {
                val groupRoleIds =
                    GroupRolesTable
                        .selectAll()
                        .where { GroupRolesTable.groupId inList allGroupIds }
                        .map { it[GroupRolesTable.roleId] }
                directRoleIds.addAll(groupRoleIds)
            }

            // Step 3: expand composite roles (BFS to prevent cycles)
            val expandedRoleIds = expandCompositeRoles(directRoleIds)

            // Step 4: load all role entities, filter to this tenant
            if (expandedRoleIds.isEmpty()) return@transaction emptyList()

            RolesTable
                .selectAll()
                .where { (RolesTable.id inList expandedRoleIds) and (RolesTable.tenantId eq tenantId.value) }
                .map { it.toRole() }
        }

    /**
     * The users of the workspace holding [roleName] by any path ([EFFECTIVE_ROLE_HOLDERS_CTE]): the
     * same paths [resolveEffectiveRoles] follows, walked from the role instead of the user.
     */
    override fun findUserIdsWithEffectiveRole(
        tenantId: TenantId,
        roleName: String,
    ): Set<UserId> =
        transaction {
            val sql =
                """
                WITH RECURSIVE $EFFECTIVE_ROLE_HOLDERS_CTE
                SELECT h.user_id FROM holders h JOIN users u ON u.id = h.user_id WHERE u.tenant_id = ?
                """.trimIndent()
            val args =
                listOf(
                    IntegerColumnType() to tenantId.value,
                    VarCharColumnType() to roleName,
                    IntegerColumnType() to tenantId.value,
                )
            exec(sql, args, StatementType.SELECT) { rs ->
                val ids = mutableSetOf<UserId>()
                while (rs.next()) ids += UserId(rs.getInt(1))
                ids
            }.orEmpty()
        }

    /**
     * Expands composite roles transitively in a single recursive CTE.
     * UNION prevents infinite cycles on circular role hierarchies.
     */
    private fun expandCompositeRoles(seedRoleIds: Set<Int>): Set<Int> {
        if (seedRoleIds.isEmpty()) return emptySet()
        val ids = seedRoleIds.joinToString(",")
        val sql =
            """
            WITH RECURSIVE role_tree AS (
                SELECT id FROM roles WHERE id IN ($ids)
                UNION
                SELECT crm.child_role_id FROM composite_role_mappings crm
                JOIN role_tree rt ON crm.parent_role_id = rt.id
            )
            SELECT DISTINCT id FROM role_tree
            """.trimIndent()

        val result = mutableSetOf<Int>()
        val conn = TransactionManager.current().connection
        val stmt = conn.prepareStatement(sql, false)
        val rs = stmt.executeQuery()
        while (rs.next()) {
            result.add(rs.result.getInt(1))
        }
        return result
    }

    /**
     * Resolves all ancestor group IDs (including the seeds) in a single recursive CTE.
     * Replaces the N+1 loop that issued one query per ancestor level.
     */
    private fun findAllAncestorGroupIds(seedGroupIds: List<Int>): Set<Int> {
        val ids = seedGroupIds.joinToString(",")
        val sql =
            """
            WITH RECURSIVE ancestors AS (
                SELECT id, parent_group_id FROM groups WHERE id IN ($ids)
                UNION
                SELECT g.id, g.parent_group_id FROM groups g
                JOIN ancestors a ON g.id = a.parent_group_id
            )
            SELECT DISTINCT id FROM ancestors
            """.trimIndent()

        val result = mutableSetOf<Int>()
        val conn = TransactionManager.current().connection
        val stmt = conn.prepareStatement(sql, false)
        val rs = stmt.executeQuery()
        while (rs.next()) {
            result.add(rs.result.getInt(1))
        }
        return result
    }

    // -------------------------------------------------------------------------
    // Client default roles
    // -------------------------------------------------------------------------

    override fun findDefaultRolesForClient(clientId: ApplicationId): List<Role> =
        transaction {
            (ClientDefaultRolesTable innerJoin RolesTable)
                .selectAll()
                .where { ClientDefaultRolesTable.clientId eq clientId.value }
                .orderBy(RolesTable.name)
                .map { it.toRole() }
        }

    override fun setDefaultRolesForClient(
        clientId: ApplicationId,
        roleIds: List<RoleId>,
    ): Unit =
        transaction {
            ClientDefaultRolesTable.deleteWhere { ClientDefaultRolesTable.clientId eq clientId.value }
            if (roleIds.isNotEmpty()) {
                ClientDefaultRolesTable.batchInsert(roleIds.distinct()) { roleId ->
                    this[ClientDefaultRolesTable.clientId] = clientId.value
                    this[ClientDefaultRolesTable.roleId] = roleId.value
                }
            }
        }

    // -------------------------------------------------------------------------
    // Row mapping
    // -------------------------------------------------------------------------

    private fun ResultRow.toRole(): Role =
        Role(
            id = RoleId(this[RolesTable.id]),
            tenantId = TenantId(this[RolesTable.tenantId]),
            name = this[RolesTable.name],
            description = this[RolesTable.description],
            scope = RoleScope.fromValue(this[RolesTable.scope]),
            clientId = this[RolesTable.clientId]?.let { ApplicationId(it) },
            createdAt = this[RolesTable.createdAt].toInstant(),
        )
}
