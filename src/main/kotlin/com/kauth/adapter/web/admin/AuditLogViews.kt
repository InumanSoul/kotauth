package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.UserAgentSummary
import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.domain.model.AuditCategory
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.AuditOutcome
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.outcome
import com.kauth.domain.port.AuditLogEntry
import kotlinx.html.*
import java.net.URLEncoder
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Events per page on the Logs page. */
internal const val LOGS_PAGE_SIZE = 50

/** Logs counts at most this many events; past it, it says so and pages no further. */
internal const val LOGS_COUNT_CAP = 10_000

/** The time window of the Logs page. Every search is bounded by one, so none scans the whole log. */
enum class LogsRange(
    val param: String,
    val label: String,
    val window: Duration,
) {
    HOUR("1h", EnglishStrings.LOGS_RANGE_1H, Duration.ofHours(1)),
    DAY("24h", EnglishStrings.LOGS_RANGE_24H, Duration.ofHours(24)),
    WEEK("7d", EnglishStrings.LOGS_RANGE_7D, Duration.ofDays(7)),
    MONTH("30d", EnglishStrings.LOGS_RANGE_30D, Duration.ofDays(30)),
    ;

    companion object {
        val DEFAULT = DAY

        fun fromParam(param: String?): LogsRange = entries.firstOrNull { it.param == param } ?: DEFAULT
    }
}

/** The category tabs of the Logs page, sent as `c=`. */
enum class LogsTab(
    val param: String,
    val category: AuditCategory?,
    val label: String,
) {
    ALL("", null, EnglishStrings.LOGS_TAB_ALL),
    SIGN_INS("signins", AuditCategory.SIGN_INS, EnglishStrings.LOGS_TAB_SIGN_INS),
    TOKENS("tokens", AuditCategory.TOKENS, EnglishStrings.LOGS_TAB_TOKENS),
    ADMIN("admin", AuditCategory.ADMIN, EnglishStrings.LOGS_TAB_ADMIN),
    FAILURES("failures", AuditCategory.FAILURES, EnglishStrings.LOGS_TAB_FAILURES),
    ;

    companion object {
        fun fromParam(param: String?): LogsTab = entries.firstOrNull { it.param == param } ?: ALL
    }
}

/** What the Logs page shows: one page of grouped events for a tab, a search and a range. */
data class LogsPage(
    val workspace: Tenant,
    val groups: List<AuditLogGroup>,
    val tab: LogsTab,
    val query: String?,
    val range: LogsRange,
    val page: Int,
    val totalPages: Int,
    /** More events match than Logs counts; the pages stop at [LOGS_COUNT_CAP]. */
    val capped: Boolean,
) {
    val base: String get() = "/admin/workspaces/${workspace.slug}/logs"

    /** `c`, `q` and `range` as they differ from the defaults, so a link carries only what was chosen. */
    fun params(tab: LogsTab = this.tab): List<String> =
        listOfNotNull(
            tab.param.takeIf { it.isNotEmpty() }?.let { "c=$it" },
            query?.let { "q=${URLEncoder.encode(it, "UTF-8")}" },
            range.param.takeIf { range != LogsRange.DEFAULT }?.let { "range=$it" },
        )

    fun href(tab: LogsTab = this.tab): String = params(tab).let { if (it.isEmpty()) base else "$base?${it.joinToString("&")}" }

    val pagingBase: String get() = params().let { if (it.isEmpty()) "$base?" else "$base?${it.joinToString("&")}&" }
}

// Audit log.
internal fun auditLogPageImpl(
    page: LogsPage,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
): HTML.() -> Unit =
    {
        val workspace = page.workspace
        adminShell(
            pageTitle = "${EnglishStrings.LOGS_TITLE} · ${workspace.displayName}",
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
                    crumb = EnglishStrings.ADMIN_RAIL_LOGS,
                    title = EnglishStrings.LOGS_TITLE,
                )
                logsToolbar(page)
                div {
                    id = LOGS_CONTENT_ID
                    if (page.groups.isEmpty()) {
                        val clear: (P.() -> Unit)? =
                            if (page.params().isEmpty()) {
                                null
                            } else {
                                { a(page.base, classes = "empty-line__action") { +EnglishStrings.LOGS_CLEAR_FILTERS } }
                            }
                        emptyLine(EnglishStrings.LOGS_EMPTY, clear)
                    } else {
                        logsTable(page)
                        div("list-footer") {
                            span {
                                +EnglishStrings.LOGS_FOOTER
                                    .replace("{rows}", page.groups.size.toString())
                                    .replace("{events}", page.groups.sumOf { it.size }.toString())
                            }
                            if (page.capped) {
                                span {
                                    +EnglishStrings.LOGS_TOTAL_CAPPED.replace("{cap}", "%,d".format(Locale.ROOT, LOGS_COUNT_CAP))
                                }
                            }
                        }
                    }
                    paginationControls(
                        currentPage = page.page,
                        totalPages = page.totalPages,
                        baseUrl = page.pagingBase,
                        htmxTarget = "#$LOGS_CONTENT_ID",
                    )
                }
            }
        }
    }

private const val LOGS_CONTENT_ID = "audit-content"
private const val LOGS_TABS_ID = "logs-category-filter"

// Typing in the search or picking a range swaps the table and the tab links, which carry the search.
private fun Tag.swapLogs(
    base: String,
    trigger: String,
) {
    attributes["hx-get"] = base
    attributes["hx-include"] = "closest form"
    attributes["hx-target"] = "#$LOGS_CONTENT_ID"
    attributes["hx-trigger"] = trigger
    attributes["hx-replace-url"] = "true"
    attributes["hx-select"] = "#$LOGS_CONTENT_ID"
    attributes["hx-select-oob"] = "#$LOGS_TABS_ID"
    attributes["hx-indicator"] = ".htmx-loader"
}

private fun DIV.logsToolbar(page: LogsPage) {
    div("list-toolbar") {
        form(action = page.base, method = FormMethod.get, classes = "list-toolbar__search logs-filter") {
            page.tab.param.takeIf { it.isNotEmpty() }?.let { tab ->
                input(type = InputType.hidden, name = "c") { value = tab }
            }
            div("filter-bar logs-filter__search") {
                inlineSvgIcon("search", "search", cssClass = "filter-bar__icon")
                input(type = InputType.search, name = "q", classes = "filter-bar__input") {
                    placeholder = EnglishStrings.LOGS_SEARCH_PLACEHOLDER
                    attributes["aria-label"] = EnglishStrings.LOGS_SEARCH_LABEL
                    value = page.query.orEmpty()
                    swapLogs(page.base, "input changed delay:300ms, search")
                }
                span("htmx-loader") { +"Loading…" }
            }
            select("filter-bar__select logs-filter__range") {
                name = "range"
                attributes["aria-label"] = EnglishStrings.LOGS_RANGE_LABEL
                swapLogs(page.base, "change")
                LogsRange.entries.forEach { range ->
                    option {
                        value = range.param
                        selected = range == page.range
                        +range.label
                    }
                }
            }
        }
        nav("segmented") {
            id = LOGS_TABS_ID
            attributes["aria-label"] = EnglishStrings.LOGS_TABS_LABEL
            LogsTab.entries.forEach { tab ->
                a(page.href(tab), classes = "segmented__item") {
                    if (tab == page.tab) attributes["aria-current"] = "true"
                    +tab.label
                }
            }
        }
    }
}

private fun DIV.logsTable(page: LogsPage) {
    val slug = page.workspace.slug
    scrollingDataTable {
        thead {
            tr {
                th { +EnglishStrings.LOGS_COL_TIME }
                th { +EnglishStrings.COL_EVENT }
                th { +EnglishStrings.LOGS_COL_USER }
                th { +EnglishStrings.LOGS_COL_APPLICATION }
                th { +EnglishStrings.LOGS_COL_IP }
            }
        }
        tbody {
            page.groups.forEach { group ->
                val entry = group.first
                val event = entry.event
                tr {
                    td { span("data-table__meta") { timestamp(event.createdAt) } }
                    td { logsEvent(group) }
                    td {
                        val username = entry.username
                        val uid = event.userId
                        if (username != null && uid != null) {
                            a(href = "/admin/workspaces/$slug/users/${uid.value}") { +username }
                        } else {
                            +"—"
                        }
                    }
                    td {
                        val name = entry.applicationName
                        val clientId = entry.applicationClientId
                        if (name != null && clientId != null) {
                            a(href = "/admin/workspaces/$slug/applications/$clientId") { +name }
                        } else {
                            +"—"
                        }
                    }
                    td { span("data-table__email") { +(event.ipAddress ?: "—") } }
                }
            }
        }
    }
}

// A disclosure, so a row opens without JS. A group opens to the time span of its events as well.
private fun TD.logsEvent(group: AuditLogGroup) {
    val event = group.first.event
    details("log-event") {
        summary("log-event__summary") {
            span("badge ${event.eventType.badgeModifier()}") { +event.eventType.label() }
            if (group.size > 1) {
                span("badge badge--muted") { +EnglishStrings.LOGS_COUNT_BADGE.replace("{n}", group.size.toString()) }
            }
        }
        dl("log-event__detail") {
            logsRow(EnglishStrings.LOGS_DETAIL_CODE) { span("data-table__email") { +event.eventType.name } }
            if (event.eventType != AuditEventType.UNKNOWN) {
                logsRow(EnglishStrings.LOGS_DETAIL_OUTCOME) { +event.eventType.outcome.label() }
            }
            logsRow(EnglishStrings.LOGS_DETAIL_TIME) { exactTime(event.createdAt) }
            if (group.size > 1) {
                logsRow(EnglishStrings.LOGS_DETAIL_SPAN) {
                    exactTime(group.last.event.createdAt)
                    +" – "
                    exactTime(event.createdAt)
                }
            }
            logsRow(EnglishStrings.LOGS_DETAIL_BROWSER) { +UserAgentSummary.of(event.userAgent) }
            event.shownDetails().forEach { (key, value) -> logsRow(key) { +value } }
        }
    }
}

private fun DL.logsRow(
    label: String,
    value: DD.() -> Unit,
) {
    dt { +label }
    dd { value() }
}

// The chain columns are not details, but should one ever be written into them, it is not shown.
private val CHAIN_FIELDS = setOf("prevhash", "rowhash", "chainkeyid")

private fun AuditEvent.shownDetails(): List<Pair<String, String>> =
    details
        .filterKeys { key -> key.replace("_", "").replace("-", "").lowercase() !in CHAIN_FIELDS }
        .map { (key, value) -> key.replace('_', ' ').replaceFirstChar { it.uppercaseChar() } to value }

private val EXACT_FMT = DateTimeFormatter.ofPattern("MMM d, yyyy HH:mm:ss", java.util.Locale.ENGLISH).withZone(ZoneOffset.UTC)

/** The second-precise time with its UTC offset: UTC without JS, the viewer's zone once local-time.js runs. */
private fun FlowOrPhrasingContent.exactTime(instant: Instant) {
    val iso = DateTimeFormatter.ISO_INSTANT.format(instant.truncatedTo(java.time.temporal.ChronoUnit.SECONDS))
    time("data-table__email") {
        attributes["datetime"] = iso
        attributes["data-local-time"] = "exact"
        +"${EXACT_FMT.format(instant)} UTC+00:00"
    }
}

internal fun AuditEventType.label(): String =
    when (this) {
        AuditEventType.SESSION_CREATED -> EnglishStrings.LOGS_EVENT_SESSION_CREATED
        AuditEventType.LOGIN_SUCCESS -> EnglishStrings.LOGS_EVENT_LOGIN_SUCCESS
        AuditEventType.UNKNOWN -> EnglishStrings.LOGS_EVENT_UNKNOWN
        else -> name.lowercase().replace('_', ' ')
    }

private fun AuditOutcome.label(): String =
    when (this) {
        AuditOutcome.SUCCEEDED -> EnglishStrings.LOGS_OUTCOME_SUCCEEDED
        AuditOutcome.FAILED -> EnglishStrings.LOGS_OUTCOME_FAILED
        AuditOutcome.SENT -> EnglishStrings.LOGS_OUTCOME_SENT
        AuditOutcome.BLOCKED -> EnglishStrings.LOGS_OUTCOME_BLOCKED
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
        AuditEventType.ADMIN_WEBHOOK_ENABLED,
        AuditEventType.ADMIN_API_ENABLED,
        AuditEventType.ADMIN_API_KEY_CREATED,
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
        AuditEventType.ADMIN_WEBHOOK_DISABLED,
        AuditEventType.ADMIN_API_DISABLED,
        AuditEventType.ADMIN_API_KEY_REVOKED,
        AuditEventType.ADMIN_API_KEY_DELETED,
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
        AuditEventType.MFA_RECOVERY_CODES_REGENERATED,
        AuditEventType.ADMIN_CLIENT_SECRET_REGENERATED,
        AuditEventType.ADMIN_WEBHOOK_SECRET_REGENERATED,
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
        AuditEventType.ADMIN_WEBHOOK_TEST_SENT,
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
        AuditEventType.ADMIN_API_KEY_UPDATED,
        AuditEventType.ADMIN_WEBHOOK_CREATED,
        AuditEventType.ADMIN_WEBHOOK_UPDATED,
        AuditEventType.ADMIN_WEBHOOK_DELETED,
        AuditEventType.ADMIN_WEBHOOK_DELIVERY_RETRIED,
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
        AuditEventType.UNKNOWN,
        -> "badge--inactive"
    }
