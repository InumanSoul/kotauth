package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.PortalLayout
import com.kauth.domain.model.Tenant
import com.kauth.domain.service.UsernameChangeService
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
                        h2("ov-card__section-label") {
                            id = "portal-layout-heading"
                            +EnglishStrings.ACCOUNT_PORTAL_LAYOUT_SECTION
                        }
                        p("ov-card__intro") { +EnglishStrings.ACCOUNT_PORTAL_LAYOUT_DESC }
                        div("layout-choice-group") {
                            attributes["role"] = "radiogroup"
                            attributes["aria-labelledby"] = "portal-layout-heading"
                            layoutChoice(
                                "portalLayout",
                                PortalLayout.SIDEBAR.name,
                                layout == PortalLayout.SIDEBAR,
                                EnglishStrings.ACCOUNT_PORTAL_LAYOUT_SIDEBAR,
                                EnglishStrings.ACCOUNT_PORTAL_LAYOUT_SIDEBAR_DESC,
                                SIDEBAR_SKETCH,
                            )
                            layoutChoice(
                                "portalLayout",
                                PortalLayout.CENTERED.name,
                                layout == PortalLayout.CENTERED,
                                EnglishStrings.ACCOUNT_PORTAL_LAYOUT_TABS,
                                EnglishStrings.ACCOUNT_PORTAL_LAYOUT_TABS_DESC,
                                TABS_SKETCH,
                            )
                        }
                        p("ov-card__footer") {
                            +EnglishStrings.ACCOUNT_PORTAL_BRANDING_NOTE
                            a(href = "/admin/workspaces/$slug/settings/branding") { +EnglishStrings.ADMIN_NAV_BRANDING }
                            +"."
                        }
                    }

                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.ACCOUNT_PORTAL_SELF_SERVICE_SECTION }
                        p("ov-card__intro") { +EnglishStrings.ACCOUNT_PORTAL_SELF_SERVICE_DESC }
                        switchRow(
                            name = "usernameChangeEnabled",
                            checked = usernameChange,
                            label = EnglishStrings.ADMIN_USERNAME_CHANGE_LABEL,
                            description =
                                EnglishStrings.ADMIN_USERNAME_CHANGE_DESC
                                    .replace("{days}", UsernameChangeService.COOLDOWN.toDays().toString()),
                        )
                    }
                }

                div("ov-card") {
                    h2("ov-card__section-label") { +EnglishStrings.ACCOUNT_PORTAL_ADDRESS_SECTION }
                    div("ov-card__row") {
                        span("ov-card__value") {
                            span("ov-card__value--mono") { +portalUrl }
                        }
                    }
                    div("ov-card__actions") {
                        button(classes = "btn btn--ghost btn--sm") {
                            type = ButtonType.button
                            attributes["data-copy"] = portalUrl
                            attributes["data-copied-label"] = EnglishStrings.ACCOUNT_PORTAL_COPIED
                            +EnglishStrings.ACCOUNT_PORTAL_COPY
                        }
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

private const val SKETCH_OPEN =
    """<svg viewBox="0 0 160 100" role="img" aria-hidden="true" focusable="false" fill="none" """ +
        """stroke="currentColor" stroke-width="1.5"><rect x="1" y="1" width="158" height="98" rx="3"/>"""

private const val SIDEBAR_SKETCH =
    SKETCH_OPEN +
        """<path d="M40 1v98"/><rect x="8" y="12" width="24" height="5" opacity=".5"/>""" +
        """<rect x="8" y="24" width="24" height="5" opacity=".5"/><rect x="8" y="36" width="24" height="5" opacity=".5"/>""" +
        """<rect x="52" y="12" width="96" height="10" opacity=".5"/><rect x="52" y="32" width="96" height="56" opacity=".3"/></svg>"""

private const val TABS_SKETCH =
    SKETCH_OPEN +
        """<path d="M1 20h158"/><rect x="40" y="8" width="20" height="5" opacity=".5"/>""" +
        """<rect x="70" y="8" width="20" height="5" opacity=".5"/><rect x="100" y="8" width="20" height="5" opacity=".5"/>""" +
        """<rect x="30" y="30" width="100" height="58" opacity=".3"/></svg>"""
