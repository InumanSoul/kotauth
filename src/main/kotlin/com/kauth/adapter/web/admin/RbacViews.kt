package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.Application
import com.kauth.domain.model.Group
import com.kauth.domain.model.GroupId
import com.kauth.domain.model.Role
import com.kauth.domain.model.Tenant
import kotlinx.html.*

internal fun rolesListPageImpl(
    workspace: Tenant,
    roles: List<Role>,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
): HTML.() -> Unit =
    {
        val slug = workspace.slug

        adminShell(
            pageTitle = "Roles · ${workspace.displayName}",
            activeRail = Rail.DIRECTORY,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            activeAppSection = "roles",
            loggedInAs = loggedInAs,
        ) {
            pageBody(PageKind.WIDE) {
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    title = "Roles",
                    subtitle = "${roles.size} role${if (roles.size != 1) "s" else ""} in this workspace",
                    actions = {
                        primaryLink("/admin/workspaces/$slug/roles/create", "Create role", iconName = "plus")
                    },
                )

                if (roles.isEmpty()) {
                    emptyLine(EnglishStrings.EMPTY_ROLES)
                } else {
                    scrollingDataTable {
                        thead {
                            tr {
                                th { +EnglishStrings.COL_NAME }
                                th { +"Scope" }
                                th { +EnglishStrings.COL_DESCRIPTION }
                                th { +"Composite" }
                                th { style = "width:32px;" }
                            }
                        }
                        tbody {
                            roles.forEach { role ->
                                tr {
                                    td {
                                        a(
                                            href = "/admin/workspaces/$slug/roles/${role.id?.value}",
                                            classes = "data-table__name",
                                        ) { +role.name }
                                    }
                                    td {
                                        val isWorkspace = role.scope.value == "tenant"
                                        span("data-table__meta") {
                                            +(if (isWorkspace) "Workspace" else "Application")
                                        }
                                    }
                                    td { span("data-table__name") { +(role.description ?: "\u2014") } }
                                    td {
                                        span("data-table__name") {
                                            +(if (role.childRoleIds.isNotEmpty()) "${role.childRoleIds.size} children" else "\u2014")
                                        }
                                    }
                                    rowChevronCell()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

internal fun createRolePageImpl(
    workspace: Tenant,
    apps: List<Application>,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    error: String? = null,
): HTML.() -> Unit =
    {
        val slug = workspace.slug

        adminShell(
            pageTitle = "Create role · ${workspace.displayName}",
            activeRail = Rail.DIRECTORY,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            activeAppSection = "roles",
            loggedInAs = loggedInAs,
        ) {
            pageBody(PageKind.FORM) {
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    "Roles" to "/admin/workspaces/$slug/roles",
                    title = "Create role",
                    subtitle = "Add a role to ${workspace.displayName}.",
                    sticky = true,
                    actions = {
                        button(type = ButtonType.submit) {
                            classes = setOf("btn", "btn--primary")
                            attributes["form"] = "create-role-form"
                            +"Create role"
                        }
                    },
                )

                if (error != null) {
                    errorNotice(error)
                }

                form(
                    action = "/admin/workspaces/$slug/roles",
                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                    method = FormMethod.post,
                ) {
                    id = "create-role-form"

                    div("ov-card") {
                        h2("ov-card__section-label") { +"Role details" }
                        div("edit-row") {
                            label("edit-row__label") {
                                htmlFor = "field-name"
                                +"Name"
                            }
                            div {
                                input(type = InputType.text, name = "name") {
                                    this.id = "field-name"
                                    classes = setOf("edit-row__field")
                                    required = true
                                    placeholder = "e.g. admin, editor, viewer"
                                    attributes["pattern"] = "[a-zA-Z0-9._-]+"
                                }
                                div("edit-row__hint") { +"Letters, digits, dots, underscores, hyphens only." }
                            }
                        }
                        div("edit-row") {
                            label("edit-row__label") {
                                htmlFor = "field-description"
                                +"Description"
                            }
                            input(type = InputType.text, name = "description") {
                                this.id = "field-description"
                                classes = setOf("edit-row__field")
                                placeholder = "Short description of what this role grants"
                            }
                        }
                        div("edit-row") {
                            label("edit-row__label") {
                                htmlFor = "roleScope"
                                +"Scope"
                            }
                            div {
                                select {
                                    classes = setOf("edit-row__field", "edit-row__field--select")
                                    name = "scope"
                                    id = "roleScope"
                                    attributes["data-scope-toggle"] = "appField"
                                    option {
                                        value = "tenant"
                                        +"Workspace (realm-level)"
                                    }
                                    option {
                                        value = "client"
                                        +"Application (app-scoped)"
                                    }
                                }
                                div("edit-row__hint") {
                                    +"Workspace roles apply across the entire workspace. Application roles are scoped to a specific app."
                                }
                            }
                        }
                        div("edit-row") {
                            id = "appField"
                            style = "display:none;"
                            label("edit-row__label") {
                                htmlFor = "field-clientId"
                                +"Application"
                            }
                            if (apps.isEmpty()) {
                                div("edit-row__hint") { +"No applications in this workspace yet. Create one first." }
                            } else {
                                select {
                                    this.id = "field-clientId"
                                    classes = setOf("edit-row__field", "edit-row__field--select")
                                    name = "clientId"
                                    option {
                                        value = ""
                                        +"\u2014 select application \u2014"
                                    }
                                    apps.forEach { app ->
                                        option {
                                            value = app.id.value.toString()
                                            +app.name
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

internal fun groupsListPageImpl(
    workspace: Tenant,
    groups: List<Group>,
    roles: List<Role>,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
): HTML.() -> Unit =
    {
        val slug = workspace.slug

        adminShell(
            pageTitle = "Groups · ${workspace.displayName}",
            activeRail = Rail.DIRECTORY,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            activeAppSection = "groups",
            loggedInAs = loggedInAs,
        ) {
            pageBody(PageKind.WIDE) {
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    title = "Groups",
                    subtitle = "${groups.size} group${if (groups.size != 1) "s" else ""} in this workspace",
                    actions = {
                        primaryLink("/admin/workspaces/$slug/groups/create", "Create group", iconName = "plus")
                    },
                )

                if (groups.isEmpty()) {
                    emptyLine(EnglishStrings.EMPTY_GROUPS)
                } else {
                    scrollingDataTable {
                        thead {
                            tr {
                                th { +EnglishStrings.COL_NAME }
                                th { +"Parent" }
                                th { +EnglishStrings.COL_ROLES }
                                th { +EnglishStrings.COL_DESCRIPTION }
                                th { style = "width:32px;" }
                            }
                        }
                        tbody {
                            groups.forEach { group ->
                                val parent = groups.find { it.id == group.parentGroupId }
                                val roleNames =
                                    group.roleIds.mapNotNull { rid ->
                                        roles.find { it.id == rid }?.name
                                    }
                                tr {
                                    td {
                                        a(
                                            href = "/admin/workspaces/$slug/groups/${group.id?.value}",
                                            classes = "data-table__name",
                                        ) { +group.name }
                                    }
                                    td { span("data-table__name") { +(parent?.name ?: "\u2014") } }
                                    td {
                                        span("data-table__name") {
                                            +(if (roleNames.isNotEmpty()) roleNames.joinToString(", ") else "\u2014")
                                        }
                                    }
                                    td { span("data-table__name") { +(group.description ?: "\u2014") } }
                                    rowChevronCell()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

internal fun createGroupPageImpl(
    workspace: Tenant,
    groups: List<Group>,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    error: String? = null,
    parentId: GroupId? = null,
): HTML.() -> Unit =
    {
        val slug = workspace.slug

        adminShell(
            pageTitle = "Create group · ${workspace.displayName}",
            activeRail = Rail.DIRECTORY,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            activeAppSection = "groups",
            loggedInAs = loggedInAs,
        ) {
            pageBody(PageKind.FORM) {
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    "Groups" to "/admin/workspaces/$slug/groups",
                    title = "Create group",
                    subtitle = "Add a group to ${workspace.displayName}.",
                    sticky = true,
                    actions = {
                        button(type = ButtonType.submit) {
                            classes = setOf("btn", "btn--primary")
                            attributes["form"] = "create-group-form"
                            +"Create group"
                        }
                    },
                )

                if (error != null) {
                    errorNotice(error)
                }

                form(
                    action = "/admin/workspaces/$slug/groups",
                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                    method = FormMethod.post,
                ) {
                    id = "create-group-form"

                    div("ov-card") {
                        h2("ov-card__section-label") { +"Group details" }
                        div("edit-row") {
                            label("edit-row__label") {
                                htmlFor = "field-name"
                                +"Name"
                            }
                            input(type = InputType.text, name = "name") {
                                this.id = "field-name"
                                classes = setOf("edit-row__field")
                                required = true
                                placeholder = "e.g. engineering, marketing, ops"
                            }
                        }
                        div("edit-row") {
                            label("edit-row__label") {
                                htmlFor = "field-description"
                                +"Description"
                            }
                            input(type = InputType.text, name = "description") {
                                this.id = "field-description"
                                classes = setOf("edit-row__field")
                                placeholder = "What this group represents"
                            }
                        }
                        div("edit-row") {
                            label("edit-row__label") {
                                htmlFor = "field-parentGroupId"
                                +"Parent group"
                            }
                            div {
                                select {
                                    this.id = "field-parentGroupId"
                                    classes = setOf("edit-row__field", "edit-row__field--select")
                                    name = "parentGroupId"
                                    option {
                                        value = ""
                                        +"\u2014 None (top-level) \u2014"
                                    }
                                    groups.forEach { g ->
                                        option {
                                            value = g.id?.value.toString()
                                            selected = g.id == parentId
                                            +g.name
                                        }
                                    }
                                }
                                div("edit-row__hint") { +"Nested groups inherit the roles assigned to their parent." }
                            }
                        }
                    }
                }
            }
        }
    }

/** What the admin typed into a name/description form, shown again when the change is refused. */
data class EditDraft(
    val name: String,
    val description: String?,
)

internal fun FlowContent.editNameCard(
    action: String,
    formId: String,
    heading: String,
    values: EditDraft,
) {
    form(action = action, encType = FormEncType.applicationXWwwFormUrlEncoded, method = FormMethod.post) {
        id = formId
        attributes["data-dirty-form"] = ""

        div("ov-card") {
            h2("ov-card__section-label") { +heading }
            div("edit-row") {
                label("edit-row__label") {
                    htmlFor = "field-name"
                    +"Name"
                }
                input(type = InputType.text, name = "name") {
                    this.id = "field-name"
                    classes = setOf("edit-row__field")
                    required = true
                    value = values.name
                }
            }
            div("edit-row") {
                label("edit-row__label") {
                    htmlFor = "field-description"
                    +"Description"
                }
                input(type = InputType.text, name = "description") {
                    this.id = "field-description"
                    classes = setOf("edit-row__field")
                    value = values.description ?: ""
                }
            }
        }
    }
}
