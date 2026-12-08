package com.kauth.adapter.web.admin

import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.Group
import com.kauth.domain.model.GroupId
import com.kauth.domain.model.GroupMembers
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleHolderList
import com.kauth.domain.model.RoleId
import com.kauth.domain.model.Tenant

/** The role page shows this many holders; the rest are counted, not listed. */
internal const val ROLE_HOLDERS_SHOWN = 100

/** The group page shows this many members; the rest are counted, not listed. */
internal const val GROUP_MEMBERS_SHOWN = 100

data class RoleDetailPage(
    val workspace: Tenant,
    val role: Role,
    /** Every role in the workspace, with its included roles filled in. */
    val allRoles: List<Role>,
    val holders: RoleHolderList,
    val groups: List<Group>,
    val applications: List<Application>,
    val allWorkspaces: List<WorkspaceStub>,
    val loggedInAs: String,
    val toastMessage: String? = null,
    val error: String? = null,
    /** Non-null while editing; holds the stored values or, after a refusal, what the admin typed. */
    val draft: EditDraft? = null,
) {
    val base: String get() = "/admin/workspaces/${workspace.slug}/roles/${role.id?.value}"
    val appNames: Map<ApplicationId, String> by lazy { applications.associate { it.id to it.name } }
    val rolesById: Map<RoleId?, Role> by lazy { allRoles.associateBy { it.id } }
}

data class GroupDetailPage(
    val workspace: Tenant,
    val group: Group,
    val allGroups: List<Group>,
    val allRoles: List<Role>,
    val members: GroupMembers,
    val applications: List<Application>,
    val allWorkspaces: List<WorkspaceStub>,
    val loggedInAs: String,
    val toastMessage: String? = null,
    val error: String? = null,
    /** Non-null while editing; holds the stored values or, after a refusal, what the admin typed. */
    val draft: EditDraft? = null,
) {
    val slug: String get() = workspace.slug
    val base: String get() = "/admin/workspaces/$slug/groups/${group.id?.value}"
    val appNames: Map<ApplicationId, String> by lazy { applications.associate { it.id to it.name } }
    val groupsById: Map<GroupId?, Group> by lazy { allGroups.associateBy { it.id } }
    val rolesById: Map<RoleId?, Role> by lazy { allRoles.associateBy { it.id } }
    val subgroups: List<Group> by lazy {
        allGroups.filter { it.parentGroupId == group.id }.sortedBy { it.name.lowercase() }
    }
    val parent: Group? get() = group.parentGroupId?.let { groupsById[it] }
}
