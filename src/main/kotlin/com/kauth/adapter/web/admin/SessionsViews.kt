package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.domain.model.ActiveSessionRow
import com.kauth.domain.model.MAX_SESSIONS_PER_APP
import com.kauth.domain.model.Tenant
import kotlinx.html.*
import java.net.URLEncoder

/** Rows per page on the Sessions page. */
internal const val SESSIONS_PAGE_SIZE = 50

/** What the Sessions page shows: one page of the active sessions that match [query]. */
data class SessionsPage(
    val workspace: Tenant,
    val rows: List<ActiveSessionRow>,
    val query: String?,
    /** Every active session in the workspace: what "Revoke all" revokes, whatever the filter. */
    val totalActive: Int,
    /** How many "Revoke all" revokes: [totalActive] less the admin's own console session when it is here. */
    val revokeAllCount: Int = totalActive,
    val page: Int = 1,
    val totalPages: Int = 1,
    val savedParam: String? = null,
    val limitValue: String = workspace.maxConcurrentSessions?.toString().orEmpty(),
    val limitError: String? = null,
) {
    val base: String get() = "/admin/workspaces/${workspace.slug}/sessions"
}

// Active sessions (workspace-wide).
internal fun activeSessionsPageImpl(
    page: SessionsPage,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
): HTML.() -> Unit =
    {
        val workspace = page.workspace
        adminShell(
            pageTitle = "${EnglishStrings.ADMIN_NAV_SESSIONS} · ${workspace.displayName}",
            activeRail = Rail.AUTHENTICATION,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = workspace.slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            activeAppSection = "sessions",
            loggedInAs = loggedInAs,
            toastMessage = sessionsToast(page.savedParam),
        ) {
            pageBody(PageKind.WIDE) {
                adminPage(
                    "Workspaces" to "/admin",
                    workspace.slug to "/admin/workspaces/${workspace.slug}",
                    EnglishStrings.ADMIN_RAIL_AUTHENTICATION to "/admin/workspaces/${workspace.slug}/authentication/sign-in-methods",
                    // Terse on purpose: the trail reads better than "Active sessions".
                    crumb = EnglishStrings.ADMIN_NAV_SESSIONS,
                    title = EnglishStrings.ADMIN_SESSIONS_TITLE,
                    titleSuffix = { span("page-header__count") { +page.totalActive.toString() } },
                )
                if (page.revokeAllCount > 0) revokeAllBar(page)
                if (page.totalActive > 0) sessionsFilter(page)
                div {
                    id = "session-list-content"
                    when {
                        page.rows.isNotEmpty() -> sessionsTable(page)
                        page.query != null && page.totalActive > 0 -> emptyLine(EnglishStrings.EMPTY_SESSIONS_NO_MATCH)
                        else -> emptyLine(EnglishStrings.EMPTY_WORKSPACE_SESSIONS)
                    }
                    paginationControls(
                        currentPage = page.page,
                        totalPages = page.totalPages,
                        baseUrl = page.query?.let { "${page.base}?q=${URLEncoder.encode(it, "UTF-8")}&" } ?: "${page.base}?",
                        htmxTarget = "#session-list-content",
                    )
                }
                p("edit-row__hint") {
                    +EnglishStrings.SESSIONS_TOKENS_NOTE
                    a(href = "/admin/workspaces/${workspace.slug}/settings") { +EnglishStrings.ADMIN_NAV_GENERAL }
                    +"."
                }
                if (page.limitError != null) errorNotice(page.limitError)
                sessionLimitCard(workspace.slug, page.limitValue, saved = page.savedParam == "true")
            }
        }
    }

// A disclosure, so the confirmation works without JS. Its summary sits in the page header (CSS).
private fun DIV.revokeAllBar(page: SessionsPage) {
    details("confirm-bar") {
        summary("confirm-bar__toggle btn btn--danger") { +EnglishStrings.SESSIONS_REVOKE_ALL }
        div("confirm-bar__panel") {
            attributes["role"] = "group"
            attributes["aria-label"] = EnglishStrings.SESSIONS_REVOKE_ALL_SUBMIT
            p("confirm-bar__message") {
                +if (page.revokeAllCount == 1) {
                    EnglishStrings.SESSIONS_REVOKE_ALL_CONFIRM_ONE
                } else {
                    EnglishStrings.SESSIONS_REVOKE_ALL_CONFIRM.replace("{count}", page.revokeAllCount.toString())
                }
            }
            form(action = "${page.base}/revoke-all", method = FormMethod.post, classes = "confirm-bar__actions") {
                a(page.base, classes = "btn btn--ghost btn--sm") { +EnglishStrings.FORM_CANCEL }
                button(type = ButtonType.submit, classes = "btn btn--danger btn--sm") {
                    +EnglishStrings.SESSIONS_REVOKE_ALL_SUBMIT
                }
            }
        }
    }
}

private fun DIV.sessionsFilter(page: SessionsPage) {
    div("list-toolbar") {
        form(action = page.base, method = FormMethod.get, classes = "list-toolbar__search") {
            div("filter-bar") {
                inlineSvgIcon("search", "search", cssClass = "filter-bar__icon")
                input(type = InputType.search, name = "q", classes = "filter-bar__input") {
                    placeholder = EnglishStrings.SESSIONS_FILTER_PLACEHOLDER
                    attributes["aria-label"] = EnglishStrings.SESSIONS_FILTER_LABEL
                    value = page.query.orEmpty()
                    attributes["hx-get"] = page.base
                    attributes["hx-include"] = "closest form"
                    attributes["hx-target"] = "#session-list-content"
                    attributes["hx-trigger"] = "input changed delay:300ms, search"
                    attributes["hx-replace-url"] = "true"
                    attributes["hx-select"] = "#session-list-content"
                    attributes["hx-indicator"] = ".htmx-loader"
                }
                span("htmx-loader") { +"Loading…" }
            }
        }
    }
}

private fun DIV.sessionsTable(page: SessionsPage) {
    val slug = page.workspace.slug
    scrollingDataTable {
        thead {
            tr {
                th { +EnglishStrings.SESSIONS_COL_USER }
                th { +EnglishStrings.USER_SESSIONS_COL_APPLICATION }
                th { +EnglishStrings.USER_SESSIONS_COL_IP }
                th { +EnglishStrings.USER_SESSIONS_COL_STARTED }
                th { +EnglishStrings.COL_EXPIRES }
                th { +"" }
            }
        }
        tbody {
            page.rows.forEach { row ->
                val s = row.session
                tr {
                    td {
                        val uid = s.userId
                        if (uid != null) {
                            a(href = "/admin/workspaces/$slug/users/${uid.value}", classes = "data-table__name") {
                                +(row.username ?: uid.value.toString())
                            }
                            row.email?.let { span("data-table__meta data-table__sub") { +it } }
                        } else {
                            span("td-muted") { +EnglishStrings.SESSIONS_MACHINE }
                        }
                    }
                    td { +(row.applicationName ?: "—") }
                    td { span("data-table__email") { +(s.ipAddress ?: "—") } }
                    td { span("data-table__meta") { timestamp(s.createdAt) } }
                    td { span("data-table__meta") { timestamp(s.expiresAt) } }
                    td {
                        div {
                            postButton(
                                action = "${page.base}/${s.id?.value}/revoke",
                                label = EnglishStrings.USER_SESSION_REVOKE,
                                btnClass = "btn btn--danger-text btn--sm",
                                confirmMessage =
                                    row.username?.let { EnglishStrings.SESSIONS_REVOKE_CONFIRM.replace("{user}", it) }
                                        ?: EnglishStrings.USER_SESSION_REVOKE_CONFIRM,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun sessionsToast(savedParam: String?): String? =
    when (savedParam) {
        "revoked" -> EnglishStrings.TOAST_SESSION_REVOKED
        "revoked_all" -> EnglishStrings.TOAST_WORKSPACE_SESSIONS_REVOKED
        "true" -> EnglishStrings.TOAST_SETTINGS_SAVED
        else -> null
    }

internal const val SESSION_LIMIT_FORM_ID = "session-limit-form"

/** The per-application session limit: its own small form below the list, saved from its card. */
private fun FlowContent.sessionLimitCard(
    slug: String,
    value: String,
    saved: Boolean,
) {
    div("ov-card") {
        id = "session-limit"
        h2("ov-card__section-label") { +EnglishStrings.SESSION_LIMIT_SECTION }
        form(
            action = "/admin/workspaces/$slug/sessions/limit",
            encType = FormEncType.applicationXWwwFormUrlEncoded,
            method = FormMethod.post,
        ) {
            id = SESSION_LIMIT_FORM_ID
            attributes["data-dirty-form"] = ""
            div("edit-row") {
                label("edit-row__label") {
                    htmlFor = "field-maxConcurrentSessions"
                    +EnglishStrings.ADMIN_SECURITY_SESSIONS_PER_APP_LABEL
                }
                div {
                    input(type = InputType.number, name = "maxConcurrentSessions") {
                        id = "field-maxConcurrentSessions"
                        classes = setOf("edit-row__field", "edit-row__field--mono")
                        attributes["min"] = MAX_SESSIONS_PER_APP.first.toString()
                        attributes["max"] = MAX_SESSIONS_PER_APP.last.toString()
                        attributes["aria-describedby"] = "field-maxConcurrentSessions-hint"
                        placeholder = EnglishStrings.ADMIN_SECURITY_SESSIONS_NO_LIMIT
                        this.value = value
                    }
                    div("edit-row__hint") {
                        id = "field-maxConcurrentSessions-hint"
                        +EnglishStrings.ADMIN_SECURITY_SESSIONS_PER_APP_HINT
                    }
                }
            }
            div("ov-card__actions") {
                saveBarActions(SESSION_LIMIT_FORM_ID, saved = saved, saveLabel = EnglishStrings.SESSION_LIMIT_SAVE)
            }
        }
    }
}
