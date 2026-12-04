package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.MAX_SESSIONS_PER_APP
import com.kauth.domain.model.Session
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.UserId
import kotlinx.html.*

// Active sessions (workspace-wide).
internal fun activeSessionsPageImpl(
    workspace: Tenant,
    sessions: List<Session>,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    userMap: Map<UserId, String> = emptyMap(),
    clientMap: Map<ApplicationId, String> = emptyMap(),
    savedParam: String? = null,
    totalCount: Int = 0,
    limitValue: String = workspace.maxConcurrentSessions?.toString().orEmpty(),
    limitError: String? = null,
): HTML.() -> Unit =
    {
        adminShell(
            pageTitle = "${EnglishStrings.ADMIN_NAV_SESSIONS} · ${workspace.displayName}",
            activeRail = Rail.AUTHENTICATION,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = workspace.slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            activeAppSection = "sessions",
            loggedInAs = loggedInAs,
            toastMessage = sessionsToast(savedParam),
        ) {
            pageBody(PageKind.WIDE) {
                val sessionSubtitle =
                    if (totalCount > sessions.size) {
                        "Showing the ${sessions.size} most recent of $totalCount active sessions"
                    } else {
                        "$totalCount active session${if (totalCount != 1) "s" else ""} in this workspace"
                    }
                adminPage(
                    "Workspaces" to "/admin",
                    workspace.slug to "/admin/workspaces/${workspace.slug}",
                    EnglishStrings.ADMIN_RAIL_AUTHENTICATION to "/admin/workspaces/${workspace.slug}/authentication/sign-in-methods",
                    // Terse on purpose: the trail reads better than "Active sessions".
                    crumb = EnglishStrings.ADMIN_NAV_SESSIONS,
                    title = EnglishStrings.ADMIN_SESSIONS_TITLE,
                    subtitle = sessionSubtitle,
                    actions = if (sessions.isNotEmpty()) {
                        {
                            postButton(
                                action = "/admin/workspaces/${workspace.slug}/sessions/revoke-all",
                                label = "Revoke all sessions",
                                btnClass = "btn btn--warning",
                                confirmMessage = "Revoke all ${sessions.size} active session${if (sessions.size != 1) "s" else ""}? All users will be signed out immediately.",
                            )
                        }
                    } else {
                        null
                    },
                )

                if (limitError != null) errorNotice(limitError)
                sessionLimitCard(workspace.slug, limitValue, saved = savedParam == "true")

                if (sessions.isEmpty()) {
                    emptyLine(EnglishStrings.EMPTY_WORKSPACE_SESSIONS)
                } else {
                    scrollingDataTable {
                        thead {
                            tr {
                                th { +"Session ID" }
                                th { +"User" }
                                th { +"Client" }
                                th { +"IP address" }
                                th { +EnglishStrings.COL_CREATED }
                                th { +EnglishStrings.COL_EXPIRES }
                                th { +"" }
                            }
                        }
                        tbody {
                            sessions.forEach { s ->
                                tr {
                                    td { span("data-table__meta") { +"#${s.id?.value}" } }
                                    td {
                                        val uid = s.userId
                                        if (uid != null) {
                                            val name = userMap[uid] ?: uid.value.toString()
                                            a(href = "/admin/workspaces/${workspace.slug}/users/${uid.value}") { +name }
                                        } else {
                                            +"M2M"
                                        }
                                    }
                                    td {
                                        val cid = s.clientId
                                        if (cid != null) {
                                            +(clientMap[cid] ?: cid.value.toString())
                                        } else {
                                            +"—"
                                        }
                                    }
                                    td { span("data-table__email") { +(s.ipAddress ?: "—") } }
                                    td { timestamp(s.createdAt) }
                                    td { timestamp(s.expiresAt) }
                                    td {
                                        val userName = s.userId?.let { userMap[it] } ?: "this user"
                                        div {
                                            postButton(
                                                action = "/admin/workspaces/${workspace.slug}/sessions/${s.id?.value}/revoke",
                                                label = "Revoke",
                                                btnClass = "btn btn--danger-text btn--sm",
                                                confirmMessage = "Revoke session for $userName?",
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                p("edit-row__hint") {
                    +EnglishStrings.SESSIONS_TOKENS_NOTE
                    a(href = "/admin/workspaces/${workspace.slug}/settings") { +EnglishStrings.ADMIN_NAV_GENERAL }
                    +"."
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

/** The per-application session limit: its own small form above the list, saved from its card. */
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

// Audit log.
internal fun auditLogPageImpl(
    workspace: Tenant,
    events: List<AuditEvent>,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    page: Int = 1,
    totalPages: Int = 1,
    eventTypeFilter: String? = null,
    userMap: Map<UserId, String> = emptyMap(),
    clientMap: Map<ApplicationId, String> = emptyMap(),
    clientLinks: Map<ApplicationId, ClientDisplayInfo> = emptyMap(),
): HTML.() -> Unit =
    {
        adminShell(
            pageTitle = "Audit log · ${workspace.displayName}",
            activeRail = Rail.LOGS,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = workspace.slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
        ) {
            pageBody(PageKind.WIDE) {
                adminPage(
                    "Workspaces" to "/admin",
                    workspace.slug to "/admin/workspaces/${workspace.slug}",
                    "Logs" to "/admin/workspaces/${workspace.slug}/logs",
                    title = "Audit log",
                    subtitle = "Security-relevant events for the ${workspace.displayName} workspace.",
                )

                div {
                    id = "audit-content"

                    // Filter bar — inside the htmx swap target so the Clear button
                    // appears/disappears correctly when filtering via htmx.
                    form(
                        action = "/admin/workspaces/${workspace.slug}/logs",
                        method = FormMethod.get,
                        classes = "filter-bar filter-bar--row",
                    ) {
                        attributes["hx-get"] = "/admin/workspaces/${workspace.slug}/logs"
                        attributes["hx-target"] = "#audit-content"
                        attributes["hx-select"] = "#audit-content"
                        attributes["hx-push-url"] = "true"
                        attributes["hx-indicator"] = ".htmx-loader"
                        select("filter-bar__select") {
                            name = "event"
                            attributes["aria-label"] = EnglishStrings.ADMIN_AUDIT_EVENT_FILTER_LABEL
                            attributes["hx-get"] = "/admin/workspaces/${workspace.slug}/logs"
                            attributes["hx-target"] = "#audit-content"
                            attributes["hx-select"] = "#audit-content"
                            attributes["hx-push-url"] = "true"
                            attributes["hx-indicator"] = ".htmx-loader"
                            attributes["hx-trigger"] = "change"
                            option {
                                value = ""
                                selected = (eventTypeFilter == null)
                                +"All events"
                            }
                            // Order matters — each event lands in the first group it
                            // matches. "Impersonation" must precede "Admin actions" and
                            // "Email OTP" must precede "Email & password".
                            val groups = linkedMapOf(
                                "Login & registration" to listOf("LOGIN_", "REGISTER_", "ACCOUNT_"),
                                "Tokens & authorization" to listOf("TOKEN_", "AUTHORIZATION_CODE_"),
                                "Sessions" to listOf("SESSION_"),
                                "Impersonation" to listOf("ADMIN_IMPERSONATION_"),
                                "Admin actions" to listOf("ADMIN_"),
                                "Email OTP" to listOf("EMAIL_OTP_"),
                                "Email & password" to listOf("EMAIL_", "PASSWORD_"),
                                "User self-service" to listOf("USER_"),
                                "MFA" to listOf("MFA_"),
                            )
                            val assignedTypes = mutableSetOf<AuditEventType>()
                            groups.forEach { (groupLabel, prefixes) ->
                                val types = AuditEventType.entries.filter { t ->
                                    t !in assignedTypes && prefixes.any { t.name.startsWith(it) }
                                }
                                assignedTypes.addAll(types)
                                if (types.isNotEmpty()) {
                                    optGroup(groupLabel) {
                                        types.forEach { type ->
                                            option {
                                                value = type.name
                                                selected = (type.name == eventTypeFilter)
                                                +type.name.lowercase().replace('_', ' ')
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        button(type = ButtonType.submit, classes = "btn btn--ghost") { +"Filter" }
                        if (eventTypeFilter != null) {
                            a(
                                "/admin/workspaces/${workspace.slug}/logs",
                                classes = "btn btn--ghost",
                            ) {
                                +"Clear"
                            }
                        }
                    }

                        // Data table
                        if (events.isEmpty()) {
                            if (eventTypeFilter != null) {
                                emptyLine(EnglishStrings.EMPTY_AUDIT_FILTERED)
                            } else {
                                emptyLine(EnglishStrings.EMPTY_AUDIT)
                            }
                        } else {
                            scrollingDataTable {
                                thead {
                                    tr {
                                        th { +"Time" }
                                        th { +EnglishStrings.COL_EVENT }
                                        th { +"User" }
                                        th { +"Client" }
                                        th { +"IP" }
                                    }
                                }
                                tbody {
                                    events.forEach { e ->
                                        tr {
                                            td { timestamp(e.createdAt) }
                                            td {
                                                span("badge ${e.eventType.badgeModifier()}") {
                                                    +e.eventType.name.lowercase().replace('_', ' ')
                                                }
                                            }
                                            td {
                                                val uid = e.userId
                                                if (uid != null) {
                                                    val name = userMap[uid] ?: uid.value.toString()
                                                    a(href = "/admin/workspaces/${workspace.slug}/users/${uid.value}") { +name }
                                                } else {
                                                    +"—"
                                                }
                                            }
                                            td {
                                                val cid = e.clientId
                                                if (cid != null) {
                                                    val info = clientLinks[cid]
                                                    if (info != null) {
                                                        a(href = "/admin/workspaces/${workspace.slug}/applications/${info.clientId}") {
                                                            +info.name
                                                        }
                                                    } else {
                                                        +(clientMap[cid] ?: cid.value.toString())
                                                    }
                                                } else {
                                                    +"—"
                                                }
                                            }
                                            td {
                                                span("data-table__email") { +(e.ipAddress ?: "—") }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Pagination
                        paginationControls(
                            currentPage = page,
                            totalPages = totalPages,
                            baseUrl = "/admin/workspaces/${workspace.slug}/logs" +
                                if (eventTypeFilter != null) "?event=$eventTypeFilter&" else "?",
                            htmxTarget = "#audit-content",
                        )
                    }
                }
            }
        }

private fun AuditEventType.badgeModifier(): String =
    when (this) {
        AuditEventType.LOGIN_SUCCESS,
        AuditEventType.REGISTER_SUCCESS,
        AuditEventType.TOKEN_ISSUED,
        AuditEventType.TOKEN_REFRESHED,
        AuditEventType.AUTHORIZATION_CODE_ISSUED,
        AuditEventType.AUTHORIZATION_CODE_USED,
        AuditEventType.CONSENT_GRANTED,
        AuditEventType.SESSION_CREATED,
        AuditEventType.EMAIL_VERIFIED,
        AuditEventType.PASSWORD_RESET_COMPLETED,
        AuditEventType.USER_PROFILE_UPDATED,
        AuditEventType.USER_USERNAME_CHANGED,
        AuditEventType.USER_PASSWORD_CHANGED,
        AuditEventType.MFA_ENROLLMENT_VERIFIED,
        AuditEventType.MFA_CHALLENGE_SUCCESS,
        AuditEventType.ADMIN_USER_ENABLED,
        AuditEventType.ADMIN_CLIENT_ENABLED,
        AuditEventType.ADMIN_API_ENABLED,
        AuditEventType.ADMIN_USER_PASSWORD_RESET,
        AuditEventType.ACCOUNT_UNLOCKED,
        AuditEventType.EMAIL_OTP_VERIFIED,
        AuditEventType.JIT_USER_PROVISIONED,
        AuditEventType.MAGIC_LINK_CONSUMED,
        AuditEventType.USER_INVITE_ACCEPTED,
        AuditEventType.PASSKEY_ENROLLED,
        AuditEventType.PASSKEY_AUTH_SUCCESS,
        -> "badge--active"

        AuditEventType.LOGIN_FAILED,
        AuditEventType.REGISTER_FAILED,
        AuditEventType.MFA_CHALLENGE_FAILED,
        AuditEventType.ACCOUNT_LOCKED,
        AuditEventType.ADMIN_USER_DISABLED,
        AuditEventType.ADMIN_CLIENT_DISABLED,
        AuditEventType.ADMIN_API_DISABLED,
        AuditEventType.USER_ACCOUNT_DISABLED_SELF,
        AuditEventType.EMAIL_OTP_REJECTED,
        AuditEventType.EMAIL_OTP_LOCKOUT,
        AuditEventType.SOCIAL_LOGIN_FAILED,
        AuditEventType.LOGIN_REJECTED_POLICY,
        AuditEventType.MFA_TOTP_LOCKOUT,
        AuditEventType.PASSKEY_AUTH_FAILED,
        AuditEventType.PASSKEY_REPLAY_REJECTED,
        -> "badge--danger"

        AuditEventType.LOGIN_RATE_LIMITED,
        AuditEventType.AUTHORIZATION_CODE_EXPIRED,
        AuditEventType.TOKEN_REVOKED,
        AuditEventType.SESSION_REVOKED,
        AuditEventType.ADMIN_SESSION_REVOKED,
        AuditEventType.ADMIN_SESSIONS_REVOKED_ALL,
        AuditEventType.USER_SESSION_REVOKED_SELF,
        AuditEventType.MFA_DISABLED,
        AuditEventType.MFA_RECOVERY_CODE_USED,
        AuditEventType.ADMIN_CLIENT_SECRET_REGENERATED,
        AuditEventType.PASSKEY_REVOKED,
        AuditEventType.PASSKEY_ADMIN_REVOKED,
        AuditEventType.PASSKEY_ADMIN_RESET_ALL,
        AuditEventType.IDENTITY_UNLINKED,
        AuditEventType.ADMIN_IDENTITY_UNLINKED,
        AuditEventType.MFA_ADMIN_RESET,
        AuditEventType.ADMIN_FORCED_PASSWORD_CHANGE,
        AuditEventType.ADMIN_IMPERSONATION_STARTED,
        AuditEventType.ADMIN_KEY_RETIRED,
        AuditEventType.CONSENT_DENIED,
        AuditEventType.CONSENT_REVOKED,
        AuditEventType.ADMIN_CONSENT_REVOKED,
        AuditEventType.ADMIN_TENANT_DELETED,
        -> "badge--warn"

        AuditEventType.EMAIL_VERIFICATION_SENT,
        AuditEventType.PASSWORD_RESET_REQUESTED,
        AuditEventType.MFA_ENROLLMENT_STARTED,
        AuditEventType.TOKEN_INTROSPECTED,
        AuditEventType.ADMIN_SMTP_TEST,
        AuditEventType.ADMIN_SMTP_UPDATED,
        AuditEventType.ADMIN_BOT_CHECK_UPDATED,
        AuditEventType.MAGIC_LINK_REQUESTED,
        AuditEventType.EMAIL_OTP_SENT,
        AuditEventType.USER_INVITE_SENT,
        -> "badge--info"

        AuditEventType.ADMIN_TENANT_CREATED,
        AuditEventType.ADMIN_TENANT_UPDATED,
        AuditEventType.ADMIN_CLIENT_CREATED,
        AuditEventType.ADMIN_CLIENT_UPDATED,
        AuditEventType.ADMIN_CLIENT_DELETED,
        AuditEventType.ADMIN_CLIENT_APIS_UPDATED,
        AuditEventType.ADMIN_API_CREATED,
        AuditEventType.ADMIN_API_UPDATED,
        AuditEventType.ADMIN_API_DELETED,
        AuditEventType.ADMIN_USER_CREATED,
        AuditEventType.ADMIN_USER_UPDATED,
        AuditEventType.ADMIN_ROLE_CREATED,
        AuditEventType.ADMIN_ROLE_UPDATED,
        AuditEventType.ADMIN_ROLE_DELETED,
        AuditEventType.ADMIN_ROLE_ASSIGNED,
        AuditEventType.ADMIN_ROLE_UNASSIGNED,
        AuditEventType.ADMIN_GROUP_CREATED,
        AuditEventType.ADMIN_GROUP_UPDATED,
        AuditEventType.ADMIN_GROUP_DELETED,
        AuditEventType.ADMIN_GROUP_ROLE_ASSIGNED,
        AuditEventType.ADMIN_GROUP_ROLE_UNASSIGNED,
        AuditEventType.ADMIN_GROUP_MEMBER_ADDED,
        AuditEventType.ADMIN_GROUP_MEMBER_REMOVED,
        AuditEventType.ADMIN_KEY_ROTATED,
        AuditEventType.ADMIN_TENANT_EXPORTED,
        AuditEventType.ADMIN_TENANT_IMPORTED,
        AuditEventType.ADMIN_SECURITY_CONFIG_UPDATED,
        AuditEventType.ADMIN_IMPERSONATION_ENDED,
        AuditEventType.BRANDING_IMAGE_UPLOADED,
        AuditEventType.BRANDING_IMAGE_REMOVED,
        -> "badge--inactive"
    }
