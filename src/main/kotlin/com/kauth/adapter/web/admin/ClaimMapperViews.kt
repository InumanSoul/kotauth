package com.kauth.adapter.web.admin

import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantClaimMapper
import kotlinx.html.*

// ─── Claim Mappers — list page ──────────────────────────────────────────────

internal fun claimMappersListPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    mappers: List<TenantClaimMapper>,
    error: String? = null,
    toastMessage: String? = null,
): HTML.() -> Unit =
    {
        val slug = workspace.slug

        adminShell(
            pageTitle = "Claim mappers · ${workspace.displayName}",
            activeRail = "settings",
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            activeAppSection = "claim-mappers",
            toastMessage = toastMessage,
        ) {
            pageBody(PageKind.WIDE) {
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    "Settings" to "/admin/workspaces/$slug/settings",
                    title = "Claim mappers",
                    subtitle =
                        "Control which user attributes appear as claims in access and ID tokens. " +
                            "Changes take effect on the next token issuance.",
                    actions = {
                        primaryLink(
                            "/admin/workspaces/$slug/settings/claim-mappers/new",
                            "Create mapper",
                            "plus",
                        )
                    },
                )

                if (error != null) {
                    errorNotice(error)
                }

                if (mappers.isEmpty()) {
                    div("ov-card") {
                        emptyLine(
                            "No claim mappers yet. Attributes don't appear in tokens until they are mapped to a claim.",
                        )
                    }
                } else {
                    div("ov-card") {
                        h2("ov-card__section-label") { +"Configured mappers" }
                        table("data-table") {
                            thead {
                                tr {
                                    th { +"Attribute key" }
                                    th { +"Claim name" }
                                    th { style = "width:120px;"; +"Access token" }
                                    th { style = "width:120px;"; +"ID token" }
                                    th { style = "width:80px;" }
                                }
                            }
                            tbody {
                                mappers.forEach { mapper ->
                                    tr {
                                        td {
                                            span("data-table__meta") { +mapper.attributeKey }
                                        }
                                        td { +mapper.claimName }
                                        td { includedMark(mapper.includeInAccess) }
                                        td { includedMark(mapper.includeInId) }
                                        td {
                                            div {
                                                postButton(
                                                    action =
                                                        "/admin/workspaces/$slug/settings/claim-mappers/" +
                                                            "${mapper.attributeKey}/delete",
                                                    label = "Delete",
                                                    btnClass = "btn btn--danger-text btn--sm",
                                                    confirmMessage =
                                                        "Delete mapper for '${mapper.attributeKey}'? The " +
                                                            "'${mapper.claimName}' claim will stop appearing in tokens.",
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

// ─── Claim Mappers — create/edit page ───────────────────────────────────────

internal fun claimMapperFormPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    prefill: TenantClaimMapper? = null,
    error: String? = null,
): HTML.() -> Unit =
    {
        val slug = workspace.slug
        val isEdit = prefill != null

        adminShell(
            pageTitle = "${if (isEdit) "Edit mapper" else "Create mapper"} · ${workspace.displayName}",
            activeRail = "settings",
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            activeAppSection = "claim-mappers",
        ) {
            pageBody(PageKind.FORM) {
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    "Settings" to "/admin/workspaces/$slug/settings",
                    "Claim mappers" to "/admin/workspaces/$slug/settings/claim-mappers",
                    title = if (isEdit) "Edit mapper" else "Create mapper",
                    subtitle = "Project a user attribute into JWT claims under a custom name.",
                    sticky = true,
                    actions = {
                        if (isEdit) {
                            saveBarActions("claim-mapper-form", saved = false)
                        } else {
                            button(type = ButtonType.submit, classes = "btn btn--primary") {
                                attributes["form"] = "claim-mapper-form"
                                +"Create mapper"
                            }
                        }
                    },
                )

                if (error != null) {
                    errorNotice(error)
                }

                form(
                    action =
                        if (isEdit) {
                            "/admin/workspaces/$slug/settings/claim-mappers/${prefill.attributeKey}"
                        } else {
                            "/admin/workspaces/$slug/settings/claim-mappers"
                        },
                    method = FormMethod.post,
                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                ) {
                    id = "claim-mapper-form"
                    if (isEdit) attributes["data-dirty-form"] = ""

                    // ── Mapper details ──────────────────────────────────
                    div("ov-card") {
                        h2("ov-card__section-label") { +"Mapper details" }

                        div("edit-row") {
                            label("edit-row__label") {
                                htmlFor = "field-attributeKey"
                                +"Attribute key"
                            }
                            div {
                                input(type = InputType.text, name = "attributeKey") {
                                    this.id = "field-attributeKey"
                                    classes = setOf("edit-row__field")
                                    required = true
                                    maxLength = "64"
                                    placeholder = "department"
                                    value = prefill?.attributeKey ?: ""
                                    if (isEdit) readonly = true
                                }
                                div("edit-row__hint") {
                                    +"Must match exactly the key set on users via the attributes API."
                                }
                            }
                        }

                        div("edit-row") {
                            label("edit-row__label") {
                                htmlFor = "field-claimName"
                                +"Claim name"
                            }
                            div {
                                input(type = InputType.text, name = "claimName") {
                                    this.id = "field-claimName"
                                    classes = setOf("edit-row__field")
                                    required = true
                                    maxLength = "128"
                                    placeholder = "custom:department"
                                    value = prefill?.claimName ?: ""
                                }
                                div("edit-row__hint") {
                                    +"Avoid reserved OIDC names (sub, iss, aud, exp, iat, email, etc.). "
                                    +"Prefix with 'custom:' to prevent collisions."
                                }
                            }
                        }
                    }

                    // ── Token visibility (toggle-row for each) ──────────
                    div("ov-card") {
                        h2("ov-card__section-label") { +"Token visibility" }

                        switchRow(
                            name = "includeInAccess",
                            checked = prefill?.includeInAccess != false,
                            label = "Access token",
                            description = "Include this claim in the short-lived bearer token sent with API requests.",
                        )

                        switchRow(
                            name = "includeInId",
                            checked = prefill?.includeInId == true,
                            label = "ID token",
                            description = "Include this claim in the OIDC id_token consumed by clients to display user info.",
                        )
                    }
                }
            }
        }
    }

/**
 * Whether a mapper writes its claim into a given token.
 *
 * This was two badges per row, one of them green with a status dot. A boolean is not a state,
 * and badging both halves of it made every row loud while saying nothing a mark would not.
 */
private fun TD.includedMark(value: Boolean) {
    if (value) {
        span("included-mark") { inlineSvgIcon("check-circle", "Included") }
    } else {
        span("data-table__meta") {
            attributes["aria-label"] = "Not included"
            +"\u2014"
        }
    }
}
