package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.Group
import com.kauth.domain.model.GroupId
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleId
import com.kauth.domain.model.RoleScope
import kotlinx.html.*

/** An application role reads "name (App)"; a workspace role is its name. */
internal fun roleLabel(
    role: Role,
    appNames: Map<ApplicationId, String>,
): String {
    val app = role.clientId?.let { appNames[it] }
    return if (role.scope == RoleScope.CLIENT && app != null) "${role.name} ($app)" else role.name
}

/** The groups above [group], nearest first; a parent loop stops at the first repeat. */
internal fun ancestorsOf(
    group: Group,
    groupsById: Map<GroupId?, Group>,
): List<Group> {
    val seen = mutableSetOf<GroupId>()
    group.id?.let { seen += it }
    val out = mutableListOf<Group>()
    var current = group.parentGroupId?.let { groupsById[it] }
    while (current != null && current.id != null && seen.add(current.id!!)) {
        out += current
        current = current.parentGroupId?.let { groupsById[it] }
    }
    return out
}

/** The roles [group] adds to its members: its own and those of every group above it. */
internal fun rolesAddedByGroup(
    group: Group,
    groupsById: Map<GroupId?, Group>,
    rolesById: Map<RoleId?, Role>,
): List<Role> {
    val chain = listOf(groupsById[group.id] ?: group) + ancestorsOf(group, groupsById)
    return chain
        .flatMap { it.roleIds }
        .distinct()
        .mapNotNull { rolesById[it] }
        .sortedBy { it.name.lowercase() }
}

/** Workspace roles first, then each application's roles under its name. */
internal fun SELECT.roleOptions(
    roles: List<Role>,
    appNames: Map<ApplicationId, String>,
) {
    val (workspaceRoles, appRoles) = roles.sortedBy { it.name.lowercase() }.partition { it.scope != RoleScope.CLIENT }
    if (workspaceRoles.isNotEmpty()) {
        optGroup(EnglishStrings.USER_ACCESS_WORKSPACE_ROLES) {
            workspaceRoles.forEach { roleOption(it) }
        }
    }
    appRoles
        .groupBy { role -> role.clientId?.let { appNames[it] } ?: "—" }
        .toSortedMap(String.CASE_INSENSITIVE_ORDER)
        .forEach { (appName, rolesOfApp) ->
            optGroup(EnglishStrings.USER_ACCESS_APP_ROLES.replace("{app}", appName)) { rolesOfApp.forEach { roleOption(it) } }
        }
}

private fun OPTGROUP.roleOption(role: Role) {
    option {
        value = role.id?.value.toString()
        +role.name
    }
}

/** A card's heading row: title, an optional count and hint, and an optional action on the right. */
internal fun FlowContent.detailCardHead(
    title: String,
    count: Int? = null,
    hint: String? = null,
    action: (DIV.() -> Unit)? = null,
) {
    div("detail-card__head") {
        div {
            h2("detail-card__title") {
                +title
                count?.let { span("detail-card__count") { +it.toString() } }
            }
            hint?.let { p("detail-card__hint") { +it } }
        }
        action?.invoke(this)
    }
}

/** Under a list cut short: how many it shows of how many there are. */
internal fun DIV.shownOfTotal(
    shown: Int,
    total: Int,
) {
    p("detail-card__empty") {
        +EnglishStrings.RBAC_SHOWN_OF_TOTAL.replace("{shown}", shown.toString()).replace("{total}", total.toString())
    }
}

internal fun memberCount(count: Int): String =
    if (count == 1) EnglishStrings.MEMBER_COUNT_ONE else EnglishStrings.MEMBER_COUNT_MANY.replace("{count}", count.toString())
