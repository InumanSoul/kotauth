package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantKey
import kotlinx.html.*

internal fun keyManagementPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    keys: List<TenantKey>,
    error: String? = null,
    toastMessage: String? = null,
): HTML.() -> Unit =
    {
        val slug = workspace.slug

        adminShell(
            pageTitle = "${EnglishStrings.ADMIN_NAV_SIGNING_KEYS} · ${workspace.displayName}",
            activeRail = Rail.SETTINGS,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            activeAppSection = "signing-keys",
            loggedInAs = loggedInAs,
            toastMessage = toastMessage,
        ) {
            pageBody(PageKind.WIDE) {
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    EnglishStrings.ADMIN_RAIL_SETTINGS to "/admin/workspaces/$slug/settings",
                    title = EnglishStrings.ADMIN_NAV_SIGNING_KEYS,
                    subtitle = EnglishStrings.SIGNING_KEYS_SUBTITLE,
                    actions = {
                        postButton(
                            action = "/admin/workspaces/$slug/settings/signing-keys/rotate",
                            label = EnglishStrings.SIGNING_KEYS_ROTATE,
                            btnClass = "btn btn--primary",
                            confirmMessage = EnglishStrings.SIGNING_KEYS_ROTATE_CONFIRM,
                        )
                    },
                )

                if (error != null) {
                    errorNotice(error)
                }

                if (keys.isEmpty()) {
                    emptyLine(EnglishStrings.EMPTY_SIGNING_KEYS)
                } else {
                    scrollingDataTable {
                        thead {
                            tr {
                                th { +EnglishStrings.SIGNING_KEYS_COL_KEY_ID }
                                th { +EnglishStrings.COL_CREATED }
                                th(classes = "data-table__col--status") { +EnglishStrings.COL_STATUS }
                                th(classes = "data-table__col--actions") {}
                            }
                        }
                        tbody {
                            keys.forEach { key ->
                                tr {
                                    td { span("data-table__meta") { +key.keyId } }
                                    td { timestampOr(key.createdAt, "\u2014") }
                                    td {
                                        if (key.active) {
                                            span("badge badge--active") {
                                                span("badge__dot") {}
                                                +EnglishStrings.SIGNING_KEYS_ACTIVE
                                            }
                                        } else if (key.enabled) {
                                            span("badge badge--warn") {
                                                span("badge__dot") {}
                                                +EnglishStrings.SIGNING_KEYS_VERIFICATION_ONLY
                                            }
                                        } else {
                                            span("data-table__meta") { +EnglishStrings.SIGNING_KEYS_RETIRED }
                                        }
                                    }
                                    td("data-table__actions") {
                                        if (!key.active && key.enabled) {
                                            div {
                                                postButton(
                                                    action =
                                                        "/admin/workspaces/$slug/settings/signing-keys/" +
                                                            "${key.keyId}/retire",
                                                    label = EnglishStrings.SIGNING_KEYS_RETIRE,
                                                    btnClass = "btn btn--danger-text btn--sm",
                                                    confirmMessage = EnglishStrings.SIGNING_KEYS_RETIRE_CONFIRM,
                                                )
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
