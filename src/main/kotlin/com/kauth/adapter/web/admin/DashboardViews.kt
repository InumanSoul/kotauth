package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.domain.model.Tenant
import kotlinx.html.*

/**
 * Workspace management list — accessible via "Manage workspaces" in the
 * topbar dropdown. Shows all workspaces with a CTA to create new ones.
 */
internal fun workspaceListPageImpl(
    workspaces: List<Tenant>,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    toastMessage: String? = null,
): HTML.() -> Unit =
    {
        adminShell(
            pageTitle = "Workspaces",
            activeRail = "apps",
            allWorkspaces = allWorkspaces,
            workspaceName = "KotAuth",
            workspaceSlug = null,
            loggedInAs = loggedInAs,
            toastMessage = toastMessage,
        ) {
            div("content-inner content-inner--wide") {
            div("page-header") {
                div("page-header__left") {
                    div("page-header__identity") {
                        h1("page-header__title") { +"Workspaces" }
                        p("page-header__sub") { +"All authorization boundary workspaces" }
                    }
                }
                div("page-header__actions") {
                    a("/admin/workspaces/import", classes = "btn btn--ghost") {
                        +EnglishStrings.IMPORT_LINK_FROM_LIST
                    }
                    primaryLink("/admin/workspaces/new", "Create Workspace")
                }
            }

            if (workspaces.isEmpty()) {
                emptyState(
                    iconName = "admin",
                    title = "No workspaces yet",
                    description = "Create your first workspace to get started.",
                ) {
                    a(
                        href = "/admin/workspaces/new",
                        classes = "empty-state__cta",
                    ) { +"+ Create Workspace" }
                }
            } else {
                div("ov-card") {
                    table("data-table") {
                        thead {
                            tr {
                                th { +EnglishStrings.COL_NAME }
                                th { style = "width:200px;"; +"Slug" }
                                th { style = "width:130px;"; +"Registration" }
                                th { style = "width:70px;" }
                            }
                        }
                        tbody {
                            workspaces.forEach { ws ->
                                tr {
                                    // The row's identity leads and carries the link; the slug is
                                    // the technical value beside it, not the thing you click.
                                    td {
                                        a(
                                            href = "/admin/workspaces/${ws.slug}",
                                            classes = "data-table__name",
                                        ) { +ws.displayName }
                                    }
                                    td { span("data-table__meta") { +ws.slug } }
                                    // Open registration is the default, so only a closed
                                    // workspace is worth a badge.
                                    td {
                                        if (ws.registrationEnabled) {
                                            span("data-table__meta") { +"Open" }
                                        } else {
                                            span("badge badge--warn") { +"Closed" }
                                        }
                                    }
                                    td {
                                        div("data-table__actions") {
                                            a(
                                                href = "/admin/workspaces/${ws.slug}",
                                                classes = "btn btn--ghost btn--sm",
                                            ) {
                                                +EnglishStrings.ACTION_VIEW_DETAIL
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
