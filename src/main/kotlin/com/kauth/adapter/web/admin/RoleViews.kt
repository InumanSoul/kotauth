package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.Group
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleHolder
import com.kauth.domain.model.RoleId
import com.kauth.domain.model.RoleReason
import com.kauth.domain.model.RoleScope
import com.kauth.domain.model.Tenant
import com.kauth.domain.service.rolesIncludedBy
import kotlinx.html.*

internal fun roleDetailPageView(page: RoleDetailPage): HTML.() -> Unit =
    {
        val workspace = page.workspace
        adminShell(
            pageTitle = "${page.role.name} · Roles",
            activeRail = Rail.DIRECTORY,
            allWorkspaces = page.allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = workspace.slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            activeAppSection = "roles",
            loggedInAs = page.loggedInAs,
            toastMessage = page.toastMessage,
        ) {
            pageBody(PageKind.WIDE) {
                roleDetailHeader(page)
                page.error?.let { errorNotice(it) }
                page.draft?.let {
                    editNameCard(
                        action = "${page.base}/edit",
                        formId = "edit-role-form",
                        heading = EnglishStrings.ROLE_EDIT_HEADING,
                        values = it,
                    )
                }
                div("detail-columns") {
                    div("detail-columns__main") { roleHoldersCard(page) }
                    div("detail-columns__aside") {
                        roleIncludesCard(page)
                        roleGroupsCard(page)
                        roleTokensCard(page)
                    }
                }
            }
        }
    }

private fun DIV.roleDetailHeader(page: RoleDetailPage) {
    val slug = page.workspace.slug
    val role = page.role
    adminPage(
        "Workspaces" to "/admin",
        slug to "/admin/workspaces/$slug",
        "Roles" to "/admin/workspaces/$slug/roles",
        title = role.name,
        titleSuffix = { span("badge badge--id-muted") { +roleKind(page) } },
        subtitle = role.description ?: EnglishStrings.RBAC_NO_DESCRIPTION,
        sticky = page.draft != null,
        actions = {
            if (page.draft != null) {
                a(page.base, classes = "btn btn--ghost") { +EnglishStrings.RBAC_CANCEL }
                saveBarActions("edit-role-form", saved = false)
            } else {
                a("${page.base}?edit=1", classes = "btn btn--ghost") { +EnglishStrings.RBAC_EDIT }
                dropdownMenu(EnglishStrings.RBAC_MORE_MENU) {
                    post(
                        "${page.base}/delete",
                        EnglishStrings.ROLE_DELETE,
                        confirm = EnglishStrings.ROLE_DELETE_CONFIRM.replace("{role}", role.name),
                        danger = true,
                    )
                }
            }
        },
    )
}

private fun roleKind(page: RoleDetailPage): String {
    if (page.role.scope != RoleScope.CLIENT) return EnglishStrings.ROLE_KIND_WORKSPACE
    val app = page.role.clientId?.let { page.appNames[it] } ?: "—"
    return EnglishStrings.ROLE_KIND_APPLICATION.replace("{app}", app)
}

// ─── Who has this role ──────────────────────────────────────────────────────

private fun DIV.roleHoldersCard(page: RoleDetailPage) {
    val holders = page.holders
    div("ov-card") {
        id = "holders"
        detailCardHead(EnglishStrings.ROLE_HOLDERS_HEADING, holders.size, EnglishStrings.ROLE_HOLDERS_HINT)
        if (holders.isEmpty()) {
            p("detail-card__empty") { +EnglishStrings.ROLE_HOLDERS_EMPTY }
        } else {
            roleHoldersTable(page, holders.take(ROLE_HOLDERS_SHOWN))
            if (holders.size > ROLE_HOLDERS_SHOWN) {
                p("detail-card__empty") {
                    +EnglishStrings.ROLE_HOLDERS_CAPPED
                        .replace("{shown}", ROLE_HOLDERS_SHOWN.toString())
                        .replace("{total}", holders.size.toString())
                }
            }
        }
        val exclude = holders.filter { it.isDirect }.mapNotNull { it.user.id?.value }.joinToString(",")
        div("detail-card__foot") {
            entityPicker(
                pickerId = "role-user-picker",
                searchUrl = "${page.base}/search-users" + if (exclude.isNotEmpty()) "?exclude=$exclude" else "",
                placeholder = EnglishStrings.RBAC_ADD_USER_PLACEHOLDER,
            )
        }
        p("detail-card__note") { +EnglishStrings.ROLE_HOLDERS_ADD_HINT }
    }
}

private fun DIV.roleHoldersTable(
    page: RoleDetailPage,
    holders: List<RoleHolder>,
) {
    table("data-table") {
        thead {
            tr {
                th { +EnglishStrings.ROLE_HOLDERS_COL_USER }
                th { +EnglishStrings.ROLE_HOLDERS_COL_REASON }
                th { attributes["aria-label"] = EnglishStrings.RBAC_REMOVE }
            }
        }
        tbody { holders.forEach { roleHolderRow(page, it) } }
    }
}

private fun TBODY.roleHolderRow(
    page: RoleDetailPage,
    holder: RoleHolder,
) {
    val user = holder.user
    tr {
        td {
            a("/admin/workspaces/${page.workspace.slug}/users/${user.id?.value}", classes = "data-table__name") {
                +user.fullName.ifBlank { user.username }
            }
            span("holder__username") { +user.username }
            if (!user.enabled) userStatusBadge(user)
        }
        td {
            div("reason-tags") {
                holder.reasons.forEach { span("badge badge--id-muted") { +reasonLabel(it, page.appNames) } }
            }
        }
        td {
            if (holder.isDirect) {
                div("data-table__actions") {
                    form(action = "${page.base}/unassign-user", method = FormMethod.post, classes = "inline-form") {
                        input(type = InputType.hidden, name = "userId") { value = user.id?.value.toString() }
                        button(type = ButtonType.submit, classes = "btn btn--danger-text btn--sm") {
                            attributes["data-confirm"] = removeHolderConfirm(page, holder)
                            +EnglishStrings.RBAC_REMOVE
                        }
                    }
                }
            }
        }
    }
}

/** Removing a direct assignment from someone who also has the role another way says they keep it. */
private fun removeHolderConfirm(
    page: RoleDetailPage,
    holder: RoleHolder,
): String {
    val ask = EnglishStrings.RbacRemoveConfirm.roleFromUser(page.role.name, holder.user.username)
    val others = holder.reasons.filter { it != RoleReason.Direct }
    if (others.isEmpty()) return ask
    val keeps =
        EnglishStrings.ROLE_REMOVE_KEEPS
            .replace("{user}", holder.user.username)
            .replace("{reasons}", others.joinToString("; ") { reasonLabel(it, page.appNames) })
    return "$ask $keeps"
}

internal fun reasonLabel(
    reason: RoleReason,
    appNames: Map<ApplicationId, String>,
): String =
    when (reason) {
        RoleReason.Direct -> EnglishStrings.ROLE_REASON_DIRECT
        is RoleReason.ViaGroup ->
            if (reason.grantedBy.id == reason.group.id) {
                EnglishStrings.ROLE_REASON_GROUP.replace("{group}", reason.group.name)
            } else {
                EnglishStrings.ROLE_REASON_GROUP_FROM
                    .replace("{group}", reason.group.name)
                    .replace("{parent}", reason.grantedBy.name)
            }
        is RoleReason.ViaRole -> {
            val role = roleLabel(reason.role, appNames)
            val through = reason.through
            if (through == null) {
                EnglishStrings.ROLE_REASON_ROLE.replace("{role}", role)
            } else {
                EnglishStrings.ROLE_REASON_ROLE_THROUGH.replace("{role}", role).replace("{group}", through.group.name)
            }
        }
    }

// ─── Also grants ────────────────────────────────────────────────────────────

private fun DIV.roleIncludesCard(page: RoleDetailPage) {
    val role = page.role
    val children = role.childRoleIds.mapNotNull { page.rolesById[it] }.sortedBy { it.name.lowercase() }
    val hint =
        if (children.isEmpty()) {
            EnglishStrings.ROLE_INCLUDES_NONE.replace("{role}", role.name)
        } else {
            EnglishStrings.ROLE_INCLUDES_SOME
                .replace("{role}", role.name)
                .replace("{roles}", children.joinToString(", ") { roleLabel(it, page.appNames) })
        }
    div("ov-card") {
        id = "includes"
        detailCardHead(EnglishStrings.ROLE_INCLUDES_HEADING, hint = hint)
        if (children.isNotEmpty()) {
            div {
                children.forEach { child ->
                    div("detail-list__row") {
                        a("/admin/workspaces/${page.workspace.slug}/roles/${child.id?.value}", classes = "detail-list__name detail-list__name--mono") {
                            +roleLabel(child, page.appNames)
                        }
                        form(action = "${page.base}/remove-child", method = FormMethod.post, classes = "inline-form") {
                            input(type = InputType.hidden, name = "childRoleId") { value = child.id?.value.toString() }
                            button(type = ButtonType.submit, classes = "btn btn--danger-text btn--sm") {
                                attributes["data-confirm"] = EnglishStrings.RbacRemoveConfirm.childFromRole(child.name, role.name)
                                +EnglishStrings.RBAC_REMOVE
                            }
                        }
                    }
                }
            }
        }
        val available = page.allRoles.filter { it.id != role.id && it.id !in role.childRoleIds }
        if (available.isNotEmpty()) {
            div("detail-card__foot") {
                form(action = "${page.base}/children", method = FormMethod.post, classes = "detail-add") {
                    select("edit-row__field edit-row__field--select") {
                        name = "childRoleId"
                        attributes["aria-label"] = EnglishStrings.ADMIN_ROLE_CHILD_PICKER_LABEL
                        roleOptions(available, page.appNames)
                    }
                    button(type = ButtonType.submit, classes = "btn btn--ghost btn--sm") { +EnglishStrings.ROLE_INCLUDE }
                }
            }
            p("detail-card__note") { +EnglishStrings.ROLE_INCLUDES_CYCLE_HINT }
        }
    }
}

// ─── Given through groups ───────────────────────────────────────────────────

private fun DIV.roleGroupsCard(page: RoleDetailPage) {
    val giving = page.groups.filter { page.role.id in it.roleIds }.sortedBy { it.name.lowercase() }
    div("ov-card") {
        detailCardHead(EnglishStrings.ROLE_GROUPS_HEADING, hint = EnglishStrings.ROLE_GROUPS_HINT)
        if (giving.isEmpty()) {
            p("detail-card__empty") { +EnglishStrings.ROLE_GROUPS_EMPTY }
            return@div
        }
        div {
            giving.forEach { group ->
                val count =
                    page.holders.count { holder ->
                        holder.reasons.any { it is RoleReason.ViaGroup && it.grantedBy.id == group.id }
                    }
                div("detail-list__row") {
                    a("/admin/workspaces/${page.workspace.slug}/groups/${group.id?.value}", classes = "detail-list__name") {
                        +group.name
                    }
                    span("detail-list__meta") { +memberCount(count) }
                }
            }
        }
    }
}

// ─── In tokens ──────────────────────────────────────────────────────────────

private fun DIV.roleTokensCard(page: RoleDetailPage) {
    val hint =
        if (page.role.scope == RoleScope.CLIENT) {
            EnglishStrings.ROLE_TOKENS_HINT_APPLICATION.replace("{app}", appName(page, page.role))
        } else {
            EnglishStrings.ROLE_TOKENS_HINT_WORKSPACE
        }
    div("ov-card") {
        detailCardHead(EnglishStrings.ROLE_TOKENS_HEADING)
        p("detail-card__body") { +hint }
        tokenClaims(page).forEach { claim ->
            p("token-claim") {
                code("token-claim__path") { +claim.path }
                code("token-claim__value") { +claim.names.joinToString(", ", "[", "]") { "\"${jsonEscape(it)}\"" } }
                claim.onlyFor?.let { span("token-claim__note") { +EnglishStrings.ROLE_TOKENS_ONLY_FOR.replace("{app}", it) } }
            }
        }
    }
}

private fun appName(
    page: RoleDetailPage,
    role: Role,
): String = role.clientId?.let { page.appNames[it] } ?: "\u2014"

/** One claim in the preview; [onlyFor] names the application whose tokens alone carry it. */
internal data class TokenClaim(
    val path: String,
    val names: List<String>,
    val onlyFor: String? = null,
)

/**
 * Where the role and every role it includes land in an access token: workspace roles in
 * `realm_access.roles`, an application's roles in `resource_access.<client id>.roles`. The role's
 * own claim comes first; each list is sorted. Another application's roles are marked as reaching
 * only that application's tokens.
 */
internal fun tokenClaims(page: RoleDetailPage): List<TokenClaim> {
    val clientIds = page.applications.associate { it.id to it.clientId }

    fun claimOf(role: Role): String =
        if (role.scope == RoleScope.CLIENT) {
            "resource_access.${role.clientId?.let { clientIds[it] } ?: "\u2014"}.roles"
        } else {
            "realm_access.roles"
        }
    val own = claimOf(page.role)
    return rolesIncludedBy(page.role, page.allRoles)
        .groupBy { claimOf(it) }
        .map { (path, roles) ->
            val sample = roles.first()
            val elsewhere = sample.scope == RoleScope.CLIENT && sample.clientId != page.role.clientId
            TokenClaim(path, roles.map { it.name }.distinct().sorted(), if (elsewhere) appName(page, sample) else null)
        }.sortedWith(compareBy({ it.path != own }, { it.path }))
}

private fun jsonEscape(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"")
