package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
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
            pageTitle = "${EnglishStrings.ADMIN_NAV_CLAIM_MAPPERS} · ${workspace.displayName}",
            activeRail = Rail.SETTINGS,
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
                    EnglishStrings.ADMIN_RAIL_SETTINGS to "/admin/workspaces/$slug/settings",
                    title = EnglishStrings.ADMIN_NAV_CLAIM_MAPPERS,
                    subtitle = EnglishStrings.CLAIM_MAPPERS_SUBTITLE,
                    actions = {
                        primaryLink(
                            "/admin/workspaces/$slug/settings/claim-mappers/new",
                            EnglishStrings.CLAIM_MAPPERS_CREATE,
                            "plus",
                        )
                    },
                )

                if (error != null) {
                    errorNotice(error)
                }

                if (mappers.isEmpty()) {
                    emptyLine(EnglishStrings.EMPTY_CLAIM_MAPPERS)
                } else {
                    scrollingDataTable {
                        thead {
                            tr {
                                th { +EnglishStrings.CLAIM_MAPPERS_COL_ATTRIBUTE }
                                th { +EnglishStrings.CLAIM_MAPPERS_COL_CLAIM }
                                th(classes = "data-table__col--flag") { +EnglishStrings.CLAIM_MAPPERS_COL_ACCESS }
                                th(classes = "data-table__col--flag") { +EnglishStrings.CLAIM_MAPPERS_COL_ID }
                                th(classes = "data-table__col--actions") {}
                            }
                        }
                        tbody {
                            mappers.forEach { mapper ->
                                tr {
                                    td {
                                        a(
                                            href = "/admin/workspaces/$slug/settings/claim-mappers/" +
                                                "${mapper.attributeKey}/edit",
                                            classes = "data-table__name",
                                        ) { +mapper.attributeKey }
                                    }
                                    td { +mapper.claimName }
                                    td { includedMark(mapper.includeInAccess) }
                                    td { includedMark(mapper.includeInId) }
                                    td("data-table__actions") {
                                        div {
                                            postButton(
                                                action =
                                                    "/admin/workspaces/$slug/settings/claim-mappers/" +
                                                        "${mapper.attributeKey}/delete",
                                                label = EnglishStrings.CLAIM_MAPPERS_DELETE,
                                                btnClass = "btn btn--danger-text btn--sm",
                                                confirmMessage =
                                                    EnglishStrings.CLAIM_MAPPERS_DELETE_CONFIRM
                                                        .replace("{attribute}", mapper.attributeKey)
                                                        .replace("{claim}", mapper.claimName),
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
            pageTitle = "${if (isEdit) EnglishStrings.CLAIM_MAPPERS_EDIT else EnglishStrings.CLAIM_MAPPERS_CREATE} · ${workspace.displayName}",
            activeRail = Rail.SETTINGS,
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
                    EnglishStrings.ADMIN_RAIL_SETTINGS to "/admin/workspaces/$slug/settings",
                    EnglishStrings.ADMIN_NAV_CLAIM_MAPPERS to "/admin/workspaces/$slug/settings/claim-mappers",
                    title = if (isEdit) EnglishStrings.CLAIM_MAPPERS_EDIT else EnglishStrings.CLAIM_MAPPERS_CREATE,
                    subtitle = EnglishStrings.CLAIM_MAPPERS_FORM_SUBTITLE,
                    sticky = true,
                    actions = {
                        if (isEdit) {
                            saveBarActions("claim-mapper-form", saved = false)
                        } else {
                            button(type = ButtonType.submit, classes = "btn btn--primary") {
                                attributes["form"] = "claim-mapper-form"
                                +EnglishStrings.CLAIM_MAPPERS_CREATE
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
                        h2("ov-card__section-label") { +EnglishStrings.CLAIM_MAPPERS_DETAILS_SECTION }

                        div("edit-row") {
                            label("edit-row__label") {
                                htmlFor = "field-attributeKey"
                                +EnglishStrings.CLAIM_MAPPERS_COL_ATTRIBUTE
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
                                    +EnglishStrings.CLAIM_MAPPERS_ATTRIBUTE_HINT
                                }
                            }
                        }

                        div("edit-row") {
                            label("edit-row__label") {
                                htmlFor = "field-claimName"
                                +EnglishStrings.CLAIM_MAPPERS_COL_CLAIM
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
                                    +EnglishStrings.CLAIM_MAPPERS_CLAIM_HINT
                                }
                            }
                        }
                    }

                    // ── Token visibility (toggle-row for each) ──────────
                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.CLAIM_MAPPERS_VISIBILITY_SECTION }

                        switchRow(
                            name = "includeInAccess",
                            checked = prefill?.includeInAccess != false,
                            label = EnglishStrings.CLAIM_MAPPERS_COL_ACCESS,
                            description = EnglishStrings.CLAIM_MAPPERS_ACCESS_DESC,
                        )

                        switchRow(
                            name = "includeInId",
                            checked = prefill?.includeInId == true,
                            label = EnglishStrings.CLAIM_MAPPERS_COL_ID,
                            description = EnglishStrings.CLAIM_MAPPERS_ID_DESC,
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
        span("included-mark") { inlineSvgIcon("check-circle", EnglishStrings.CLAIM_MAPPERS_INCLUDED) }
    } else {
        span("data-table__meta") {
            attributes["aria-label"] = EnglishStrings.CLAIM_MAPPERS_NOT_INCLUDED
            +"\u2014"
        }
    }
}
