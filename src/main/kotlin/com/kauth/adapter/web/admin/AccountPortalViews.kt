package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.PortalLayout
import com.kauth.domain.model.Tenant
import kotlinx.html.*

internal const val ACCOUNT_PORTAL_FORM_ID = "account-portal-form"

/**
 * Settings → Account portal. [layout] and [usernameChange] are what the form shows: the stored
 * settings, or what was entered when a save was refused. [portalUrl] is the portal's public address.
 */
internal fun accountPortalPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    portalUrl: String,
    layout: PortalLayout = workspace.portalConfig.layout,
    usernameChange: Boolean = workspace.securityConfig.usernameChangeEnabled,
    error: String? = null,
    saved: Boolean = false,
): HTML.() -> Unit =
    {
        val slug = workspace.slug
        adminShell(
            pageTitle = "${EnglishStrings.ACCOUNT_PORTAL_TITLE} · ${workspace.displayName}",
            activeRail = Rail.SETTINGS,
            activeAppSection = "account-portal",
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            toastMessage = if (saved) EnglishStrings.TOAST_SETTINGS_SAVED else null,
        ) {
            pageBody(PageKind.FORM) {
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    EnglishStrings.ADMIN_RAIL_SETTINGS to "/admin/workspaces/$slug/settings",
                    title = EnglishStrings.ACCOUNT_PORTAL_TITLE,
                    subtitle = EnglishStrings.ACCOUNT_PORTAL_SUBTITLE,
                    sticky = true,
                    actions = { saveBarActions(ACCOUNT_PORTAL_FORM_ID, saved = saved) },
                )
                if (error != null) errorNotice(error)

                form(
                    action = "/admin/workspaces/$slug/settings/account-portal",
                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                    method = FormMethod.post,
                ) {
                    id = ACCOUNT_PORTAL_FORM_ID
                    attributes["data-dirty-form"] = ""

                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.ACCOUNT_PORTAL_LAYOUT_SECTION }
                        p("edit-row__hint") { +EnglishStrings.ACCOUNT_PORTAL_LAYOUT_DESC }
                        div("radio-group") {
                            radioRow(
                                "portalLayout",
                                PortalLayout.SIDEBAR.name,
                                layout == PortalLayout.SIDEBAR,
                                EnglishStrings.ACCOUNT_PORTAL_LAYOUT_SIDEBAR,
                                EnglishStrings.ACCOUNT_PORTAL_LAYOUT_SIDEBAR_DESC,
                            )
                            radioRow(
                                "portalLayout",
                                PortalLayout.CENTERED.name,
                                layout == PortalLayout.CENTERED,
                                EnglishStrings.ACCOUNT_PORTAL_LAYOUT_TABS,
                                EnglishStrings.ACCOUNT_PORTAL_LAYOUT_TABS_DESC,
                            )
                        }
                        p("edit-row__hint") {
                            +EnglishStrings.ACCOUNT_PORTAL_BRANDING_NOTE
                            a(href = "/admin/workspaces/$slug/settings/branding") { +EnglishStrings.ADMIN_NAV_BRANDING }
                            +"."
                        }
                    }

                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.ACCOUNT_PORTAL_SELF_SERVICE_SECTION }
                        p("edit-row__hint") { +EnglishStrings.ACCOUNT_PORTAL_SELF_SERVICE_DESC }
                        switchRow(
                            name = "usernameChangeEnabled",
                            checked = usernameChange,
                            label = EnglishStrings.ADMIN_USERNAME_CHANGE_LABEL,
                            description = EnglishStrings.ADMIN_USERNAME_CHANGE_DESC,
                        )
                    }
                }

                div("ov-card") {
                    h2("ov-card__section-label") { +EnglishStrings.ACCOUNT_PORTAL_ADDRESS_SECTION }
                    div("ov-card__row") {
                        span("ov-card__value") {
                            span("ov-card__value--mono") { +portalUrl }
                            copyBtn(portalUrl)
                        }
                    }
                    div("ov-card__actions") {
                        a(href = portalUrl, classes = "btn btn--ghost btn--sm") {
                            target = "_blank"
                            rel = "noopener"
                            +EnglishStrings.ACCOUNT_PORTAL_OPEN
                        }
                    }
                }
            }
        }
    }
