package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.Group
import com.kauth.domain.model.GroupId
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleId
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.User
import kotlinx.html.*

internal fun groupDetailPageView(page: GroupDetailPage): HTML.() -> Unit =
    {
        adminShell(
            pageTitle = "${page.group.name} · Groups",
            activeRail = Rail.DIRECTORY,
            allWorkspaces = page.allWorkspaces,
            workspaceName = page.workspace.displayName,
            workspaceSlug = page.slug,
            workspaceLogoUrl = page.workspace.theme.logoUrl,
            activeAppSection = "groups",
            loggedInAs = page.loggedInAs,
            toastMessage = page.toastMessage,
        ) {
            pageBody(PageKind.WIDE) {
                groupDetailHeader(page)
                page.error?.let { errorNotice(it) }
                page.draft?.let {
                    editNameCard(
                        action = "${page.base}/edit",
                        formId = "edit-group-form",
                        heading = EnglishStrings.GROUP_EDIT_HEADING,
                        values = it,
                    )
                }
                div("detail-columns") {
                    div("detail-columns__main") {
                        groupMembersCard(page)
                        subgroupsCard(page)
                    }
                    div("detail-columns__aside") {
                        groupRolesCard(page)
                        inheritedRolesCard(page)
                        provisioningCard(page)
                    }
                }
            }
        }
    }

private fun DIV.groupDetailHeader(page: GroupDetailPage) {
    val group = page.group
    adminPage(
        "Workspaces" to "/admin",
        page.slug to "/admin/workspaces/${page.slug}",
        "Groups" to "/admin/workspaces/${page.slug}/groups",
        title = group.name,
        titleSuffix = if (group.externalId != null) ({ idpManagedBadge() }) else null,
        subtitleContent = {
            val parent = page.parent
            if (parent == null) {
                +EnglishStrings.GROUP_TOP_LEVEL
            } else {
                +EnglishStrings.GROUP_INSIDE
                a("/admin/workspaces/${page.slug}/groups/${parent.id?.value}") { +parent.name }
            }
            +" · ${group.description ?: EnglishStrings.RBAC_NO_DESCRIPTION}"
        },
        sticky = page.draft != null,
        actions = {
            if (page.draft != null) {
                a(page.base, classes = "btn btn--ghost") { +EnglishStrings.RBAC_CANCEL }
                saveBarActions("edit-group-form", saved = false)
            } else {
                a("${page.base}?edit=1", classes = "btn btn--ghost") { +EnglishStrings.RBAC_EDIT }
                dropdownMenu(EnglishStrings.RBAC_MORE_MENU) {
                    post(
                        "${page.base}/delete",
                        EnglishStrings.GROUP_DELETE,
                        confirm = EnglishStrings.groupDeleteConfirm(group.name),
                        danger = true,
                        disabledReason = EnglishStrings.GROUP_DELETE_BLOCKED.takeIf { page.subgroups.isNotEmpty() },
                    )
                }
            }
        },
    )
}

// ─── Members ────────────────────────────────────────────────────────────────

private fun DIV.groupMembersCard(page: GroupDetailPage) {
    val members = page.members.shown
    val total = page.members.total
    div("ov-card") {
        id = "members"
        detailCardHead(EnglishStrings.GROUP_MEMBERS_HEADING, total)
        if (members.isEmpty()) {
            p("detail-card__empty") { +EnglishStrings.GROUP_MEMBERS_EMPTY }
        } else {
            div { members.forEach { memberRow(page, it) } }
            if (total > members.size) shownOfTotal(members.size, total)
        }
        val exclude = members.mapNotNull { it.id?.value }.joinToString(",")
        div("detail-card__foot") {
            entityPicker(
                pickerId = "group-member-picker",
                searchUrl = "${page.base}/search-users" + if (exclude.isNotEmpty()) "?exclude=$exclude" else "",
                placeholder = EnglishStrings.RBAC_ADD_USER_PLACEHOLDER,
            )
        }
    }
}

private fun DIV.memberRow(
    page: GroupDetailPage,
    user: User,
) {
    div("detail-list__row") {
        div("detail-list__main") {
            a("/admin/workspaces/${page.slug}/users/${user.id?.value}", classes = "detail-list__name") {
                +user.fullName.ifBlank { user.username }
            }
            span("holder__username") { +user.username }
        }
        form(action = "${page.base}/remove-member", method = FormMethod.post, classes = "inline-form") {
            input(type = InputType.hidden, name = "userId") { value = user.id?.value.toString() }
            button(type = ButtonType.submit, classes = "btn btn--danger-text btn--sm") {
                attributes["data-confirm"] = EnglishStrings.RbacRemoveConfirm.memberFromGroup(user.username, page.group.name)
                +EnglishStrings.RBAC_REMOVE
            }
        }
    }
}

// ─── Subgroups ──────────────────────────────────────────────────────────────

private fun DIV.subgroupsCard(page: GroupDetailPage) {
    div("ov-card") {
        id = "subgroups"
        detailCardHead(EnglishStrings.GROUP_SUBGROUPS_HEADING, hint = EnglishStrings.GROUP_SUBGROUPS_HINT) {
            a("/admin/workspaces/${page.slug}/groups/create?parent=${page.group.id?.value}", classes = "btn btn--ghost btn--sm") {
                +EnglishStrings.GROUP_CREATE_SUBGROUP
            }
        }
        if (page.subgroups.isEmpty()) {
            p("detail-card__empty") { +EnglishStrings.GROUP_SUBGROUPS_EMPTY }
            return@div
        }
        div {
            page.subgroups.forEach { sub ->
                div("detail-list__row") {
                    a("/admin/workspaces/${page.slug}/groups/${sub.id?.value}", classes = "detail-list__name") { +sub.name }
                    sub.description?.let { span("detail-list__meta") { +it } }
                }
            }
        }
    }
}

// ─── Roles every member gets ────────────────────────────────────────────────

private fun DIV.groupRolesCard(page: GroupDetailPage) {
    val group = page.group
    val roles = group.roleIds.mapNotNull { page.rolesById[it] }.sortedBy { it.name.lowercase() }
    val note =
        if (roles.isEmpty()) {
            EnglishStrings.GROUP_ROLES_NONE
        } else {
            (if (page.members.total == 1) EnglishStrings.GROUP_ROLES_NOTE_ONE else EnglishStrings.GROUP_ROLES_NOTE_MANY)
                .replace("{count}", page.members.total.toString())
                .replace("{roles}", roles.joinToString(", ") { roleLabel(it, page.appNames) })
        }
    div("ov-card") {
        id = "roles"
        detailCardHead(EnglishStrings.GROUP_ROLES_HEADING, hint = note)
        if (roles.isNotEmpty()) {
            div { roles.forEach { groupRoleRow(page, it) } }
        }
        val available = page.allRoles.filter { it.id !in group.roleIds }
        if (available.isNotEmpty()) {
            div("detail-card__foot") {
                form(action = "${page.base}/assign-role", method = FormMethod.post, classes = "detail-add") {
                    select("edit-row__field edit-row__field--select") {
                        name = "roleId"
                        attributes["aria-label"] = EnglishStrings.ADMIN_GROUP_ROLE_PICKER_LABEL
                        roleOptions(available, page.appNames)
                    }
                    button(type = ButtonType.submit, classes = "btn btn--ghost btn--sm") { +EnglishStrings.RBAC_ADD }
                }
            }
        }
    }
}

private fun DIV.groupRoleRow(
    page: GroupDetailPage,
    role: Role,
) {
    div("detail-list__row") {
        a("/admin/workspaces/${page.slug}/roles/${role.id?.value}", classes = "detail-list__name detail-list__name--mono") {
            +roleLabel(role, page.appNames)
        }
        form(action = "${page.base}/unassign-role", method = FormMethod.post, classes = "inline-form") {
            input(type = InputType.hidden, name = "roleId") { value = role.id?.value.toString() }
            button(type = ButtonType.submit, classes = "btn btn--danger-text btn--sm") {
                attributes["data-confirm"] = EnglishStrings.RbacRemoveConfirm.roleFromGroup(role.name, page.group.name)
                +EnglishStrings.RBAC_REMOVE
            }
        }
    }
}

// ─── Inherited from parent ──────────────────────────────────────────────────

private fun DIV.inheritedRolesCard(page: GroupDetailPage) {
    val inherited =
        ancestorsOf(page.group, page.groupsById).flatMap { ancestor ->
            ancestor.roleIds.mapNotNull { page.rolesById[it] }.map { it to ancestor }
        }.distinctBy { it.first.id }
    div("ov-card") {
        detailCardHead(EnglishStrings.GROUP_INHERITED_HEADING)
        when {
            page.parent == null -> p("detail-card__empty") { +EnglishStrings.GROUP_INHERITED_TOP_LEVEL }
            inherited.isEmpty() -> p("detail-card__empty") { +EnglishStrings.GROUP_INHERITED_NONE }
            else ->
                div {
                    inherited.forEach { (role, ancestor) ->
                        div("detail-list__row") {
                            a("/admin/workspaces/${page.slug}/roles/${role.id?.value}", classes = "detail-list__name detail-list__name--mono") {
                                +roleLabel(role, page.appNames)
                            }
                            a("/admin/workspaces/${page.slug}/groups/${ancestor.id?.value}", classes = "detail-list__meta") {
                                +EnglishStrings.GROUP_INHERITED_FROM.replace("{group}", ancestor.name)
                            }
                        }
                    }
                }
        }
    }
}

// ─── Provisioning ───────────────────────────────────────────────────────────

private fun DIV.provisioningCard(page: GroupDetailPage) {
    val externalId = page.group.externalId
    if (externalId != null) {
        // Roles are the editable exception: SCIM carries no roles, so this page is the only place they are set.
        idpManagedCard(externalId, alsoEditable = EnglishStrings.SCIM_IDP_MANAGED_ROLES_EDITABLE)
        return
    }
    div("ov-card") {
        detailCardHead(EnglishStrings.GROUP_PROVISIONING_HEADING)
        p("detail-card__body") {
            +EnglishStrings.GROUP_PROVISIONING_LOCAL_BEFORE
            a("/admin/workspaces/${page.slug}/provisioning") { +EnglishStrings.GROUP_PROVISIONING_LOCAL_LINK }
            +EnglishStrings.GROUP_PROVISIONING_LOCAL_AFTER
        }
    }
}
