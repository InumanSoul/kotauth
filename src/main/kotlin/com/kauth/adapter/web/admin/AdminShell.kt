package com.kauth.adapter.web.admin

import com.kauth.adapter.web.AppInfo
import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.JsIntegrity
import com.kauth.adapter.web.UpdateBannerConfig
import com.kauth.adapter.web.demoBanner
import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.adapter.web.updateChip
import com.kauth.domain.model.TenantTheme
import kotlinx.html.*

/**
 * Admin console shell layout.
 *
 * Contains the full page wrapper: `<head>`, top bar, icon rail,
 * context sidebar, and main content area. Extracted from AdminView
 * to keep the shell concerns isolated from page-specific rendering.
 *
 * All functions are internal to the admin package — page view files
 * call [adminShell] to wrap their content.
 *
 * Contains adminHead, adminShell, railItem, ctxLink, and context panel renderers.
 */

internal fun HEAD.adminHead(
    pageTitle: String,
    theme: TenantTheme = TenantTheme.DEFAULT,
) {
    title { +"KotAuth · $pageTitle" }
    meta(charset = "UTF-8")
    meta(name = "viewport", content = "width=device-width, initial-scale=1.0")
    link(rel = "icon", type = "image/x-icon", href = "/static/favicon/favicon.ico")
    link(rel = "icon", type = "image/png", href = "/static/favicon/favicon-32x32.png") {
        attributes["sizes"] = "32x32"
    }
    link(rel = "icon", type = "image/png", href = "/static/favicon/favicon-16x16.png") {
        attributes["sizes"] = "16x16"
    }
    style { unsafe { +theme.toCssVars() } }
    link(rel = "stylesheet", href = "/static/kotauth-admin.css?v=${AppInfo.assetVersion}")
    script(src = "/static/js/kotauth-admin.min.js?v=${AppInfo.assetVersion}") {
        attributes["defer"] = "true"
        JsIntegrity.admin?.let { attributes["integrity"] = it }
        attributes["crossorigin"] = "anonymous"
    }
    style {
        unsafe {
            +(
                "@import url('https://fonts.googleapis.com/css2?" +
                    "family=IBM+Plex+Sans:ital,wght@0,100..700;" +
                    "&family=Inconsolata:wght@400;500;700&display=swap');"
            )
        }
    }
}

// ─── Rail ───────────────────────────────────────────────────────────────────

/**
 * The console's top-level sections, in rail order. Overview and Logs are single pages, so they have no sidebar.
 * [railLabel] is the narrow rail's text; [label] heads the sidebar and breadcrumbs.
 */
internal enum class Rail(
    val label: String,
    val iconName: String,
    private val path: String,
    val hasSidebar: Boolean,
    val railLabel: String = label,
) {
    OVERVIEW(EnglishStrings.ADMIN_RAIL_OVERVIEW, iconName = "rail-overview", path = "", hasSidebar = false),
    APPS(EnglishStrings.ADMIN_RAIL_APPS, iconName = "rail-apps", path = "/applications", hasSidebar = true),
    DIRECTORY(EnglishStrings.ADMIN_RAIL_DIRECTORY, iconName = "rail-directory", path = "/users", hasSidebar = true),
    AUTHENTICATION(
        EnglishStrings.ADMIN_RAIL_AUTHENTICATION,
        iconName = "rail-authentication",
        path = "/authentication/sign-in-methods",
        hasSidebar = true,
        railLabel = EnglishStrings.ADMIN_RAIL_AUTHENTICATION_SHORT,
    ),
    LOGS(EnglishStrings.ADMIN_RAIL_LOGS, iconName = "rail-logs", path = "/logs", hasSidebar = false),
    SETTINGS(EnglishStrings.ADMIN_RAIL_SETTINGS, iconName = "rail-settings", path = "/settings", hasSidebar = true),
    ;

    /** Null when no workspace is selected; Overview then leads to the workspace list. */
    fun href(workspaceSlug: String?): String? =
        when {
            workspaceSlug != null -> "/admin/workspaces/$workspaceSlug$path"
            this == OVERVIEW -> "/admin"
            else -> null
        }
}

// ─── Shell ──────────────────────────────────────────────────────────────────

/**
 * Full admin shell wrapper: `<head>`, topbar, rail, the active section's sidebar, and the main area.
 *
 * @param activeRail       The highlighted rail section; it also picks the sidebar.
 * @param workspaceSlug    Current workspace slug; null = no workspace selected (no sidebar).
 * @param activeAppSection The highlighted sidebar item's key.
 */
internal fun HTML.adminShell(
    pageTitle: String,
    activeRail: Rail,
    loggedInAs: String,
    appInfo: AppInfo = AdminView.shellAppInfo,
    allWorkspaces: List<WorkspaceStub> = emptyList(),
    workspaceName: String = "KotAuth",
    workspaceSlug: String? = null,
    workspaceLogoUrl: String? = null,
    activeAppSection: String = "",
    toastMessage: String? = null,
    content: DIV.() -> Unit,
) {
    head { adminHead(pageTitle) }
    body {
        attributes["hx-indicator"] = "#global-loader"
        if (toastMessage != null) {
            attributes["data-toast-msg"] = toastMessage
        }
        div("htmx-progress htmx-indicator") { id = "global-loader" }
        div {
            id = "toast-region"
            attributes["role"] = "status"
            attributes["aria-live"] = "polite"
            attributes["aria-atomic"] = "true"
        }

        demoBanner()
        div("shell") {
            shellTopbar(allWorkspaces, workspaceName, workspaceSlug, workspaceLogoUrl, loggedInAs)
            div("shell-body") {
                shellRail(activeRail, workspaceSlug, appInfo)
                if (workspaceSlug != null && activeRail.hasSidebar) {
                    div("sidebar") { renderSidebar(activeRail, workspaceSlug, activeAppSection) }
                }
                div("main") {
                    div("content-outer") {
                        content()
                    }
                }
            }
            confirmDialog()
        }
    }
}

private fun DIV.shellTopbar(
    allWorkspaces: List<WorkspaceStub>,
    workspaceName: String,
    workspaceSlug: String?,
    workspaceLogoUrl: String?,
    loggedInAs: String,
) {
    div("shell-topbar") {
        workspaceSwitcher(allWorkspaces, workspaceName, workspaceSlug, workspaceLogoUrl)
        topbarSearch(workspaceSlug)
        div("topbar-right") {
            updateChip()
            div("topbar-avatar") {
                attributes["title"] = "Signed in as $loggedInAs"
                +(loggedInAs.firstOrNull()?.uppercaseChar()?.toString() ?: "A")
            }
            form(
                action = "/admin/logout",
                method = FormMethod.post,
                classes = "logout-form",
            ) {
                button(
                    type = ButtonType.submit,
                    classes = "btn-logout",
                ) {
                    attributes["title"] = "Sign out"
                    inlineSvgIcon("logout", "Sign out")
                }
            }
        }
    }
}

private fun DIV.workspaceSwitcher(
    allWorkspaces: List<WorkspaceStub>,
    workspaceName: String,
    workspaceSlug: String?,
    workspaceLogoUrl: String?,
) {
    details("ws-dropdown") {
        summary("ws-switcher") {
            workspaceAvatar(workspaceName, workspaceLogoUrl, "ws-avatar-wrap ws-avatar-wrap--sm")
            div("ws-meta") {
                span("ws-name") { +workspaceName }
                span("ws-label") { +"workspace" }
            }
            span("ws-chevron-icon") {}
        }
        div("ws-dropdown-menu") {
            if (allWorkspaces.isEmpty()) {
                span("ws-dropdown-empty") { +"No workspaces yet" }
            } else {
                allWorkspaces.forEach { ws ->
                    val isActive = ws.slug == workspaceSlug
                    a(
                        href = "/admin/workspaces/${ws.slug}",
                        classes = "ws-dropdown-item${if (isActive) " active" else ""}",
                    ) {
                        workspaceAvatar(ws.name, ws.logoUrl, "ws-avatar-wrap ws-avatar-wrap--sm")
                        span("ws-dropdown-item-name") { +ws.name }
                        if (isActive) span("ws-dropdown-item-check") { +"✓" }
                    }
                }
            }
            div("ws-dropdown-divider") {}
            a(
                href = "/admin/workspaces/new",
                classes = "ws-dropdown-item ws-dropdown-action",
            ) { +"Create workspace" }
            a(
                href = "/admin/workspaces",
                classes = "ws-dropdown-item ws-dropdown-action",
            ) { +"Manage workspaces" }
        }
    }
}

private fun DIV.topbarSearch(workspaceSlug: String?) {
    div("topbar-search-wrap") {
        if (workspaceSlug != null) {
            form(
                action = "/admin/workspaces/$workspaceSlug/users",
                method = FormMethod.get,
                classes = "topbar-search-form",
            ) {
                input(type = InputType.search, name = "q", classes = "topbar-search") {
                    placeholder = EnglishStrings.ADMIN_TOPBAR_SEARCH_PLACEHOLDER
                    attributes["aria-label"] = EnglishStrings.ADMIN_TOPBAR_SEARCH_LABEL
                    attributes["autocomplete"] = "off"
                }
            }
        } else {
            input(type = InputType.search, classes = "topbar-search") {
                placeholder = EnglishStrings.ADMIN_TOPBAR_SEARCH_PLACEHOLDER
                disabled = true
                attributes["title"] = "Select a workspace first"
            }
        }
    }
}

private fun DIV.shellRail(
    activeRail: Rail,
    workspaceSlug: String?,
    appInfo: AppInfo,
) {
    div("rail") {
        Rail.entries.forEach { railItem(it, it.href(workspaceSlug), active = it == activeRail) }
        div("rail__spacer") {}
        a("/admin", classes = "rail__brand") {
            img(src = "/static/brand/kotauth-negative-icon.svg", alt = "kotauth Brand") {}
            val versionClass =
                if (UpdateBannerConfig.isUpdateAvailable()) {
                    "rail__version rail__version--outdated"
                } else {
                    "rail__version"
                }
            p(classes = versionClass) { +"v${appInfo.version}" }
        }
    }
}

private fun DIV.railItem(
    rail: Rail,
    href: String?,
    active: Boolean,
) {
    if (href != null) {
        a(href, classes = "rail__item${if (active) " rail__item--active" else ""}") {
            attributes["title"] = rail.railLabel
            inlineSvgIcon(rail.iconName, rail.railLabel)
            span("rail__label") { +rail.railLabel }
        }
    } else {
        span("rail__item rail__item--ghost") {
            attributes["title"] = rail.railLabel + EnglishStrings.ADMIN_RAIL_NO_WORKSPACE_SUFFIX
            inlineSvgIcon(rail.iconName, rail.railLabel)
            span("rail__label") { +rail.railLabel }
        }
    }
}

// Shared confirmation dialog — replaces browser confirm()
private fun DIV.confirmDialog() {
    dialog("confirm-dialog") {
        id = "confirm-dialog"
        div("confirm-dialog__card") {
            div("confirm-dialog__body") {
                p("confirm-dialog__title") {
                    id = "confirm-dialog-title"
                    +"Confirm"
                }
                p("confirm-dialog__message") {
                    id = "confirm-dialog-message"
                }
            }
            div("confirm-dialog__actions") {
                button(classes = "btn btn--ghost") {
                    id = "confirm-dialog-cancel"
                    +"Cancel"
                }
                button(classes = "btn btn--danger") {
                    id = "confirm-dialog-ok"
                    +"Confirm"
                }
            }
        }
    }
}

// ─── Workspace Avatar ───────────────────────────────────────────────────────

internal fun FlowContent.workspaceAvatar(
    name: String,
    logoUrl: String?,
    cssClass: String = "ws-avatar",
) {
    if (!logoUrl.isNullOrBlank()) {
        img(src = logoUrl, alt = name, classes = "$cssClass ${cssClass.split(" ").first()}__img") {}
    } else {
        div(cssClass) {
            +(name.firstOrNull()?.uppercaseChar()?.toString() ?: "W")
        }
    }
}

// ─── Sidebar ────────────────────────────────────────────────────────────────

private fun DIV.renderSidebar(
    rail: Rail,
    workspaceSlug: String,
    activeItem: String,
) {
    span("sidebar__heading") { +rail.label }
    val base = "/admin/workspaces/$workspaceSlug"
    when (rail) {
        Rail.APPS -> renderAppsItems(base, activeItem)
        Rail.DIRECTORY -> renderDirectoryItems(base, activeItem)
        Rail.AUTHENTICATION -> renderAuthenticationItems(base, activeItem)
        Rail.SETTINGS -> renderSettingsItems(base, activeItem)
        Rail.OVERVIEW, Rail.LOGS -> Unit
    }
}

private fun DIV.ctxLink(
    href: String,
    key: String,
    activeKey: String,
    label: String,
) {
    a(href, classes = "sidebar__item${if (key == activeKey) " sidebar__item--active" else ""}") {
        span { +label }
        if (key == activeKey) unsavedDot()
    }
}

// The current page's item carries it hidden; dirty-form.js shows it while any tracked form has edits.
private fun A.unsavedDot() {
    span("sidebar__dot sidebar__dot--unsaved") {
        role = "img"
        hidden = true
        attributes["aria-label"] = EnglishStrings.SAVE_BAR_UNSAVED_DOT
        attributes["data-unsaved-dot"] = ""
    }
}

private fun DIV.renderAppsItems(
    base: String,
    active: String,
) {
    ctxLink("$base/applications", "applications", active, EnglishStrings.ADMIN_NAV_APPLICATIONS)
    ctxLink("$base/apis", "apis", active, EnglishStrings.API_NAV_LABEL)
}

private fun DIV.renderDirectoryItems(
    base: String,
    active: String,
) {
    ctxLink("$base/users", "users", active, EnglishStrings.ADMIN_NAV_USERS)
    ctxLink("$base/groups", "groups", active, EnglishStrings.ADMIN_NAV_GROUPS)
    ctxLink("$base/roles", "roles", active, EnglishStrings.ADMIN_NAV_ROLES)
    div("sidebar__divider") {}
    ctxLink("$base/provisioning", "provisioning", active, EnglishStrings.SCIM_NAV_LABEL)
}

private fun DIV.renderAuthenticationItems(
    base: String,
    active: String,
) {
    val auth = "$base/authentication"
    ctxLink("$auth/sign-in-methods", "sign-in-methods", active, EnglishStrings.ADMIN_NAV_SIGN_IN_METHODS)
    ctxLink("$auth/sign-up", "sign-up", active, EnglishStrings.ADMIN_NAV_SIGN_UP)
    ctxLink("$auth/passwords", "passwords", active, EnglishStrings.ADMIN_NAV_PASSWORDS)
    ctxLink("$auth/mfa", "mfa", active, EnglishStrings.ADMIN_NAV_MFA)
    div("sidebar__divider") {}
    ctxLink("$base/sessions", "sessions", active, EnglishStrings.ADMIN_NAV_SESSIONS)
}

private fun DIV.renderSettingsItems(
    base: String,
    active: String,
) {
    val settings = "$base/settings"
    ctxLink(settings, "general", active, EnglishStrings.ADMIN_NAV_GENERAL)
    ctxLink("$settings/branding", "branding", active, EnglishStrings.ADMIN_NAV_BRANDING)
    ctxLink("$settings/account-portal", "account-portal", active, EnglishStrings.ADMIN_NAV_ACCOUNT_PORTAL)
    ctxLink("$settings/email", "email", active, EnglishStrings.ADMIN_NAV_EMAIL)
    div("sidebar__divider") {}
    ctxLink("$settings/signing-keys", "signing-keys", active, EnglishStrings.ADMIN_NAV_SIGNING_KEYS)
    ctxLink("$settings/api-keys", "api-keys", active, EnglishStrings.ADMIN_NAV_API_KEYS)
    ctxLink("$settings/webhooks", "webhooks", active, EnglishStrings.ADMIN_NAV_WEBHOOKS)
    ctxLink("$settings/claim-mappers", "claim-mappers", active, EnglishStrings.ADMIN_NAV_CLAIM_MAPPERS)
    div("sidebar__divider") {}
    ctxLink("$settings/backup", "backup", active, EnglishStrings.BACKUP_NAV_LABEL)
}
