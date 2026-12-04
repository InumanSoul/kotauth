package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AuthorizedApplication
import com.kauth.domain.model.ResourceServer
import com.kauth.domain.model.ResourceServerId
import com.kauth.domain.model.Tenant
import kotlinx.html.*

private const val LIST_SCOPES_SHOWN = 3
private const val LIST_APPS_SHOWN = 2

internal fun resourceServersListPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    resources: List<ResourceServer>,
    usedBy: Map<ResourceServerId, List<AuthorizedApplication>> = emptyMap(),
    toastMessage: String? = null,
): HTML.() -> Unit =
    {
        val slug = workspace.slug
        adminShell(
            pageTitle = "${EnglishStrings.API_PAGE_TITLE} · ${workspace.displayName}",
            activeRail = Rail.APPS,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            activeAppSection = "apis",
            toastMessage = toastMessage,
        ) {
            pageBody(PageKind.WIDE) {
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    crumb = EnglishStrings.API_NAV_LABEL,
                    title = EnglishStrings.API_PAGE_TITLE,
                    titleSuffix = { span("api-list__count") { +resources.size.toString() } },
                    subtitle = EnglishStrings.API_PAGE_SUBTITLE,
                    actions = { primaryLink("/admin/workspaces/$slug/apis/new", EnglishStrings.API_ADD, "plus") },
                )
                if (resources.isEmpty()) {
                    emptyLine(EnglishStrings.API_EMPTY_LINE) {
                        a("/admin/workspaces/$slug/apis/new", classes = "empty-line__action") {
                            +EnglishStrings.API_EMPTY_ACTION
                        }
                    }
                } else {
                    apiTable(slug, resources, usedBy)
                    if (resources.any { it.scopes.isEmpty() }) {
                        p("api-list__note") {
                            span("api-list__any-scope") { +EnglishStrings.API_LIST_ANY_SCOPE }
                            +" ${EnglishStrings.API_LIST_ANY_SCOPE_NOTE}"
                        }
                    }
                }
            }
        }
    }

private fun FlowContent.apiTable(
    slug: String,
    resources: List<ResourceServer>,
    usedBy: Map<ResourceServerId, List<AuthorizedApplication>>,
) {
    scrollingDataTable {
        thead {
            tr {
                th { +EnglishStrings.API_LIST_COLUMN_API }
                th { +EnglishStrings.API_LIST_COLUMN_SCOPES }
                th { +EnglishStrings.API_LIST_COLUMN_USED_BY }
                th { +EnglishStrings.API_LIST_COLUMN_STATUS }
                th { style = "width:32px;" }
            }
        }
        tbody {
            resources.forEach { rs ->
                val id = rs.id ?: return@forEach
                tr {
                    td {
                        a(href = "/admin/workspaces/$slug/apis/${id.value}/edit", classes = "data-table__name") {
                            +rs.name
                        }
                        span("data-table__meta api-list__identifier") { +rs.identifier }
                    }
                    td { apiScopesCell(rs.scopes) }
                    td { apiUsedByCell(usedBy[id].orEmpty()) }
                    td { apiStatusBadge(rs.enabled) }
                    rowChevronCell()
                }
            }
        }
    }
}

private fun TD.apiScopesCell(scopes: List<String>) {
    if (scopes.isEmpty()) {
        span("badge badge--warn") { +EnglishStrings.API_LIST_ANY_SCOPE }
        return
    }
    div("badge-row") {
        scopes.take(LIST_SCOPES_SHOWN).forEach { span("badge badge--muted") { +it } }
        if (scopes.size > LIST_SCOPES_SHOWN) {
            span("api-list__more") {
                +EnglishStrings.API_LIST_MORE.replace("{count}", (scopes.size - LIST_SCOPES_SHOWN).toString())
            }
        }
    }
}

private fun TD.apiUsedByCell(apps: List<AuthorizedApplication>) {
    if (apps.isEmpty()) {
        span("api-list__none") {
            attributes["title"] = EnglishStrings.API_LIST_NOT_USED_LABEL
            attributes["aria-label"] = EnglishStrings.API_LIST_NOT_USED_LABEL
            +EnglishStrings.API_LIST_NOT_USED
        }
        return
    }
    apps.take(LIST_APPS_SHOWN).forEachIndexed { index, app ->
        if (index > 0) +", "
        span("api-list__app") { +app.name }
        if (!app.enabled) span("api-list__app-disabled") { +" ${EnglishStrings.API_APP_DISABLED}" }
    }
    if (apps.size > LIST_APPS_SHOWN) {
        span("api-list__more") {
            +" "
            +EnglishStrings.API_LIST_MORE_APPS.replace("{count}", (apps.size - LIST_APPS_SHOWN).toString())
        }
    }
}

internal fun FlowContent.apiStatusBadge(enabled: Boolean) {
    if (enabled) {
        span("badge badge--active") { +EnglishStrings.API_STATUS_ENABLED }
    } else {
        span("badge badge--inactive") { +EnglishStrings.API_STATUS_DISABLED }
    }
}

internal fun clientAuthorizedApisPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    application: com.kauth.domain.model.Application,
    allResources: List<ResourceServer>,
    authorizedIds: Set<Int>,
    /** Per resource-server id, the scopes this client may request. See ADR-23. */
    allowedScopes: Map<Int, Set<String>> = emptyMap(),
    error: String? = null,
    toastMessage: String? = null,
): HTML.() -> Unit =
    {
        val slug = workspace.slug
        adminShell(
            pageTitle = "${EnglishStrings.API_AUTHORIZED_CLIENTS_HEADING} · ${application.name}",
            activeRail = Rail.APPS,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            activeAppSection = "applications",
            toastMessage = toastMessage,
        ) {
            pageBody(PageKind.FORM) {
                val formId = "authorized-apis-form"
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    EnglishStrings.ADMIN_NAV_APPLICATIONS to "/admin/workspaces/$slug/applications",
                    application.clientId to "/admin/workspaces/$slug/applications/${application.clientId}",
                    title = EnglishStrings.API_AUTHORIZED_CLIENTS_HEADING,
                    sticky = true,
                    actions = {
                        a(
                            href = "/admin/workspaces/$slug/applications/${application.clientId}",
                            classes = "btn btn--ghost",
                        ) { +"Cancel" }
                        if (allResources.isNotEmpty()) {
                            // The only toast this page shows is the one for a save.
                            saveBarActions(formId, saved = toastMessage != null)
                        }
                    },
                )

                if (error != null) {
                    errorNotice(error)
                }

                if (allResources.isEmpty()) {
                    div("ov-card") {
                        emptyLine(EnglishStrings.API_AUTHORIZED_CLIENTS_EMPTY_LINE) {
                            a("/admin/workspaces/$slug/apis/new", classes = "empty-line__action") {
                                +EnglishStrings.API_AUTHORIZED_CLIENTS_EMPTY_CTA
                            }
                        }
                    }
                } else {
                    val gridId = "authorized-apis-grid"
                    val totalSelectable = allResources.count { it.enabled }
                    form(
                        action =
                            "/admin/workspaces/$slug/applications/" +
                                "${application.clientId}/authorized-apis",
                        method = FormMethod.post,
                        classes = "edit-form",
                    ) {
                        id = formId
                        attributes["data-dirty-form"] = ""
                        div("ov-card") {
                            div("chip-grid__header") {
                                span("chip-grid__header-label") { +EnglishStrings.API_AUTHORIZED_CLIENTS_HINT }
                                div("chip-grid__header-actions") {
                                    span("chip-grid__count") {
                                        id = "$gridId-count"
                                        +"${authorizedIds.size} / $totalSelectable selected"
                                    }
                                    button(type = ButtonType.button) {
                                        classes = setOf("chip-grid__toggle")
                                        attributes["data-chips-all"] = gridId
                                        +EnglishStrings.API_AUTHORIZED_CLIENTS_ALL
                                    }
                                    button(type = ButtonType.button) {
                                        classes = setOf("chip-grid__toggle")
                                        attributes["data-chips-none"] = gridId
                                        +EnglishStrings.API_AUTHORIZED_CLIENTS_NONE
                                    }
                                }
                            }
                            div("chip-grid") {
                                id = gridId
                                allResources.forEach { rs ->
                                    val rsId = rs.id?.value ?: return@forEach
                                    label("scope-chip${if (!rs.enabled) " scope-chip--disabled" else ""}") {
                                        input(type = InputType.checkBox, name = "resource") {
                                            value = rsId.toString()
                                            if (rsId in authorizedIds) {
                                                attributes["checked"] = "checked"
                                            }
                                            if (!rs.enabled) {
                                                attributes["disabled"] = "disabled"
                                            }
                                        }
                                        span("scope-chip__label") { +rs.name }
                                        span("badge badge--id") { +rs.identifier }
                                        if (!rs.enabled) {
                                            span("badge badge--inactive") { +"Disabled" }
                                        }
                                    }
                                    // Authorizing a client against an API no longer grants every
                                    // scope that API declares — the operator chooses which. A newly
                                    // authorized API arrives with all of them checked, matching what
                                    // this client could already request before the change.
                                    if (rs.scopes.isNotEmpty()) {
                                        val granted = allowedScopes[rsId] ?: rs.scopes.toSet()
                                        div("chip-grid") {
                                            rs.scopes.sorted().forEach { sc ->
                                                label(
                                                    "scope-chip" +
                                                        if (!rs.enabled) " scope-chip--disabled" else "",
                                                ) {
                                                    input(
                                                        type = InputType.checkBox,
                                                        name = "scope:$rsId",
                                                    ) {
                                                        value = sc
                                                        if (sc in granted) {
                                                            attributes["checked"] = "checked"
                                                        }
                                                        if (!rs.enabled) {
                                                            attributes["disabled"] = "disabled"
                                                        }
                                                    }
                                                    span("scope-chip__label") { +sc }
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
        }
    }
