package com.kauth.domain.service

import com.kauth.domain.model.Group
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleHolder
import com.kauth.domain.model.RoleId
import com.kauth.domain.model.RoleReason
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeGroupRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeUserRepository
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RoleGroupServiceWhoHasRoleTest {
    private val roles = FakeRoleRepository()
    private val groups = FakeGroupRepository()
    private val users = FakeUserRepository()

    private val svc =
        RoleGroupService(
            roleRepository = roles,
            groupRepository = groups,
            tenantRepository = FakeTenantRepository(),
            userRepository = users,
            applicationRepository = FakeApplicationRepository(),
            auditLog = FakeAuditLogPort(),
        )

    private val tenant = TenantId(1)
    private val otherTenant = TenantId(2)

    private lateinit var reader: Role
    private lateinit var editor: Role
    private lateinit var admin: Role
    private lateinit var unrelated: Role
    private lateinit var org: Group
    private lateinit var eng: Group
    private lateinit var platform: Group
    private lateinit var ops: Group
    private lateinit var opsOncall: Group
    private lateinit var editors: Group

    @BeforeTest
    fun fixture() {
        reader = roles.add(Role(tenantId = tenant, name = "reader"))
        editor = roles.add(Role(tenantId = tenant, name = "editor"))
        admin = roles.add(Role(tenantId = tenant, name = "admin"))
        unrelated = roles.add(Role(tenantId = tenant, name = "billing"))
        roles.addChildRole(editor.id!!, reader.id!!)
        roles.addChildRole(admin.id!!, editor.id!!)

        // org > eng > platform carries reader from the top; ops > ops-oncall carries it only below.
        org = groups.add(Group(tenantId = tenant, name = "org"))
        eng = groups.add(Group(tenantId = tenant, name = "eng", parentGroupId = org.id))
        platform = groups.add(Group(tenantId = tenant, name = "platform", parentGroupId = eng.id))
        ops = groups.add(Group(tenantId = tenant, name = "ops"))
        opsOncall = groups.add(Group(tenantId = tenant, name = "ops-oncall", parentGroupId = ops.id))
        editors = groups.add(Group(tenantId = tenant, name = "editors"))
        groups.assignRoleToGroup(org.id!!, reader.id!!)
        groups.assignRoleToGroup(opsOncall.id!!, reader.id!!)
        groups.assignRoleToGroup(editors.id!!, admin.id!!)
        groups.assignRoleToGroup(ops.id!!, unrelated.id!!)
    }

    private fun user(
        id: Int,
        name: String,
        tenantId: TenantId = tenant,
    ): User =
        users.add(
            User(
                id = UserId(id),
                tenantId = tenantId,
                username = name,
                email = "$name@example.com",
                fullName = name,
                passwordHash = "x",
            ),
        )

    private fun whoHas(
        roleId: RoleId,
        tenantId: TenantId,
    ): List<RoleHolder> = svc.whoHasRole(tenantId, roleId, limit = Int.MAX_VALUE).shown

    private fun reasonsOf(name: String): List<RoleReason>? =
        whoHas(reader.id!!, tenant).find { it.user.username == name }?.reasons

    @Test
    fun `a direct assignment is Direct`() {
        val alice = user(1, "alice")
        roles.assignRoleToUser(alice.id!!, reader.id!!)

        assertEquals(listOf(RoleReason.Direct), reasonsOf("alice"))
        assertTrue(whoHas(reader.id!!, tenant).single().isDirect)
    }

    @Test
    fun `a member of the group holding the role has it through that group`() {
        val bob = user(2, "bob")
        groups.addUserToGroup(bob.id!!, org.id!!)

        assertEquals(listOf(RoleReason.ViaGroup(withRoles(org))), reasonsOf("bob"))
    }

    @Test
    fun `a role on a parent group reaches subgroup members, naming both groups`() {
        val carol = user(3, "carol")
        groups.addUserToGroup(carol.id!!, platform.id!!)

        assertEquals(listOf(RoleReason.ViaGroup(withRoles(platform), withRoles(org))), reasonsOf("carol"))
    }

    @Test
    fun `a role on a subgroup does not reach members of only the parent`() {
        val dave = user(4, "dave")
        val erin = user(5, "erin")
        groups.addUserToGroup(dave.id!!, ops.id!!)
        groups.addUserToGroup(erin.id!!, opsOncall.id!!)

        assertEquals(null, reasonsOf("dave"))
        assertEquals(listOf(RoleReason.ViaGroup(withRoles(opsOncall))), reasonsOf("erin"))
    }

    @Test
    fun `a role that includes this one, however deep, gives it`() {
        val frank = user(6, "frank")
        val gina = user(7, "gina")
        roles.assignRoleToUser(frank.id!!, admin.id!!)
        groups.addUserToGroup(gina.id!!, editors.id!!)

        assertEquals(listOf(RoleReason.ViaRole(listedRole(admin))), reasonsOf("frank"))
        assertEquals(
            listOf(RoleReason.ViaRole(listedRole(admin), RoleReason.ViaGroup(withRoles(editors)))),
            reasonsOf("gina"),
        )
        assertTrue(whoHas(reader.id!!, tenant).none { it.isDirect })
    }

    @Test
    fun `a user reachable several ways lists each way once`() {
        val henry = user(8, "henry")
        roles.assignRoleToUser(henry.id!!, reader.id!!)
        roles.assignRoleToUser(henry.id!!, editor.id!!)
        groups.addUserToGroup(henry.id!!, org.id!!)
        groups.addUserToGroup(henry.id!!, eng.id!!)

        val reasons = reasonsOf("henry")!!

        assertEquals(reasons.distinct(), reasons)
        assertEquals(
            setOf(
                RoleReason.Direct,
                RoleReason.ViaRole(listedRole(editor)),
                RoleReason.ViaGroup(withRoles(org)),
                RoleReason.ViaGroup(withRoles(eng), withRoles(org)),
            ),
            reasons.toSet(),
        )
        assertEquals(1, whoHas(reader.id!!, tenant).size)
    }

    @Test
    fun `only the workspace's own users and roles count`() {
        val alice = user(1, "alice")
        val ivan = user(9, "ivan", otherTenant)
        roles.assignRoleToUser(alice.id!!, reader.id!!)
        roles.assignRoleToUser(ivan.id!!, reader.id!!)

        assertEquals(listOf("alice"), whoHas(reader.id!!, tenant).map { it.user.username })
        assertEquals(emptyList(), whoHas(reader.id!!, otherTenant))
    }

    @Test
    fun `a role on an ancestor group that includes this one reaches a subgroup member`() {
        val ivy = user(10, "ivy")
        groups.assignRoleToGroup(org.id!!, admin.id!!)
        groups.addUserToGroup(ivy.id!!, platform.id!!)

        val reasons = reasonsOf("ivy")!!

        assertTrue(
            RoleReason.ViaRole(listedRole(admin), RoleReason.ViaGroup(withRoles(platform), withRoles(org))) in reasons,
        )
        assertTrue(RoleReason.ViaGroup(withRoles(platform), withRoles(org)) in reasons, "org also holds reader itself")
    }

    @Test
    fun `the holders are exactly the users whose effective roles include the role`() {
        // A composite on an ancestor group: admin on org reaches everyone in eng and platform.
        groups.assignRoleToGroup(org.id!!, admin.id!!)
        val everyone = (1..14).map { user(it, "user$it") }
        val groupList = listOf(org, eng, platform, ops, opsOncall, editors)
        // Every group, leaves included, has at least one member; some users sit in two.
        groupList.forEachIndexed { i, g -> groups.addUserToGroup(everyone[i].id!!, g.id!!) }
        groups.addUserToGroup(everyone[6].id!!, platform.id!!)
        groups.addUserToGroup(everyone[6].id!!, opsOncall.id!!)
        groups.addUserToGroup(everyone[7].id!!, ops.id!!)
        roles.assignRoleToUser(everyone[8].id!!, admin.id!!)
        roles.assignRoleToUser(everyone[9].id!!, editor.id!!)
        roles.assignRoleToUser(everyone[10].id!!, reader.id!!)
        roles.assignRoleToUser(everyone[10].id!!, unrelated.id!!)
        roles.assignRoleToUser(everyone[11].id!!, unrelated.id!!)
        // everyone[12] and everyone[13] have nothing.

        for (role in listOf(reader, editor, admin, unrelated)) {
            val expected = everyone.filter { role.id!! in effectiveRoleIds(it.id!!) }.map { it.username }.toSet()
            val actual = whoHas(role.id!!, tenant).map { it.user.username }.toSet()
            assertEquals(expected, actual, "holders of ${role.name}")
        }
        val readers = whoHas(reader.id!!, tenant).map { it.user.username }.toSet()
        assertTrue("user3" in readers && "user5" in readers && "user9" in readers, "the fixture reaches every path")
        assertTrue("user4" !in readers && "user13" !in readers)
    }

    @Test
    fun `a role with 150 holders hydrates 100 and reports 150`() {
        // Ids out of name order, so the first 100 by name are not the first 100 by id.
        val everyone = (1..150).map { user(it, "u%03d".format((it * 37) % 150)) }
        everyone.forEachIndexed { i, u ->
            if (i % 2 == 0) roles.assignRoleToUser(u.id!!, reader.id!!) else groups.addUserToGroup(u.id!!, org.id!!)
        }
        users.findByIdsRequests.clear()

        val holders = svc.whoHasRole(tenant, reader.id!!, limit = 100)

        assertEquals(150, holders.total)
        val firstByName = everyone.sortedBy { it.username }.take(100)
        assertEquals(firstByName.map { it.username }, holders.shown.map { it.user.username })
        assertEquals(listOf(firstByName.map { it.id!! }.toSet()), users.findByIdsRequests, "one lookup, 100 users")
        assertEquals(mapOf(org.id!! to 75), holders.viaGroup, "the group count covers holders not shown")
    }

    // How PostgresRoleRepository.resolveEffectiveRoles decides: direct roles plus the roles of
    // every group the user is in and every group above those, expanded through included roles.
    private fun effectiveRoleIds(userId: UserId): Set<RoleId> {
        val memberOf = groups.findGroupsForUser(userId).mapNotNull { it.id }
        val allGroups = memberOf + memberOf.flatMap { groups.findAncestorGroupIds(it) }
        val seeds =
            roles.findRolesForUser(userId).mapNotNull { it.id } +
                allGroups.flatMap { groups.findRoleIdsForGroup(it) }
        val out = mutableSetOf<RoleId>()
        val queue = ArrayDeque(seeds)
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            if (out.add(id)) queue.addAll(roles.findChildRoleIds(id))
        }
        return out.filter { roles.findById(it)?.tenantId == tenant }.toSet()
    }

    private fun withRoles(group: Group): Group = groups.findById(group.id!!)!!

    private fun listedRole(role: Role): Role = svc.listRoles(tenant).first { it.id == role.id }
}
