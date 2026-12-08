package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.domain.model.Application
import com.kauth.domain.model.IdentityProvider
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.outcome
import com.kauth.domain.port.AuditLogEntry
import com.kauth.domain.service.AttentionItem
import com.kauth.domain.service.AttentionSeverity
import com.kauth.domain.service.WorkspaceOverview
import kotlinx.html.*
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * The workspace Overview: what needs attention, four tiles, recent activity, the applications and how the
 * workspace is set up. Every figure comes from [overview], gathered once per request.
 */
internal fun workspaceDetailPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    overview: WorkspaceOverview,
    loggedInAs: String,
    identityProviders: List<IdentityProvider> = emptyList(),
    toastMessage: String? = null,
): HTML.() -> Unit =
    {
        adminShell(
            pageTitle = workspace.displayName,
            toastMessage = toastMessage,
            activeRail = Rail.OVERVIEW,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = workspace.slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
        ) {
            pageBody(PageKind.WIDE) {
                adminPage(
                    "Workspaces" to "/admin",
                    title = workspace.displayName,
                    crumb = workspace.slug,
                    left = {
                        // Square workspace avatar with edit overlay
                        div("ws-avatar-wrap") {
                            workspaceAvatar(workspace.displayName, workspace.theme.logoUrl, "ws-avatar-wrap")
                            a(
                                href = "/admin/workspaces/${workspace.slug}/settings/branding",
                                classes = "ws-avatar__edit",
                            ) {
                                attributes["title"] = "Edit branding"
                                inlineSvgIcon("edit", "edit")
                            }
                        }
                    },
                    meta = {
                        span("page-header__slug") {
                            +workspace.slug
                        }
                    },
                    actions = {
                        ghostLinkExternal("/t/${workspace.slug}/authorize", EnglishStrings.OVERVIEW_OPEN_SIGN_IN_PAGE)
                        ghostLinkExternal("/t/${workspace.slug}/account/login", EnglishStrings.OVERVIEW_OPEN_ACCOUNT_PORTAL)
                    },
                )

                val base = "/admin/workspaces/${workspace.slug}"
                div("overview") {
                    attentionCard(base, overview.attention)
                    overviewTiles(base, overview)
                    div("overview__columns") {
                        recentActivityCard(base, overview.recent)
                        div("overview__aside") {
                            applicationsCard(base, overview.applications)
                            setupCard(base, workspace, identityProviders)
                        }
                    }
                }
            }
        }
    }

private fun DIV.attentionCard(
    base: String,
    items: List<AttentionItem>,
) {
    section("ov-card") {
        div("ov-card__section-label") {
            h2("ov-card__title") {
                +EnglishStrings.OVERVIEW_ATTENTION
                if (items.isNotEmpty()) span("ov-card__count") { +" ${items.size}" }
            }
        }
        if (items.isEmpty()) {
            emptyLine(EnglishStrings.OVERVIEW_ATTENTION_NONE)
        } else {
            items.forEach { attentionItem(base, it) }
        }
    }
}

private fun SECTION.attentionItem(
    base: String,
    item: AttentionItem,
) {
    val (title, href, action) =
        when (item) {
            is AttentionItem.WebhookFailing -> Triple(
                EnglishStrings.OVERVIEW_WEBHOOK_FAILING,
                "$base/settings/webhooks",
                EnglishStrings.OVERVIEW_WEBHOOK_FAILING_ACTION,
            )
            AttentionItem.EmailUnverified -> Triple(
                EnglishStrings.OVERVIEW_EMAIL_UNVERIFIED,
                "$base/authentication/sign-up",
                EnglishStrings.OVERVIEW_EMAIL_UNVERIFIED_ACTION,
            )
            is AttentionItem.AdminsWithoutSecondFactor -> Triple(
                EnglishStrings.OVERVIEW_ADMINS_NO_FACTOR,
                "$base/authentication/mfa",
                EnglishStrings.OVERVIEW_FACTOR_ACTION,
            )
            is AttentionItem.UsersNeedSecondFactor -> Triple(
                EnglishStrings.OVERVIEW_USERS_NEED_FACTOR,
                "$base/authentication/mfa",
                EnglishStrings.OVERVIEW_FACTOR_ACTION,
            )
            is AttentionItem.FailedSignInBurst -> Triple(
                EnglishStrings.OVERVIEW_FAILED_BURST,
                "$base/logs?c=failures&range=24h&q=${URLEncoder.encode(item.burst.who, "UTF-8")}",
                EnglishStrings.OVERVIEW_FAILED_BURST_ACTION,
            )
        }
    a(href = href, classes = "attention-item") {
        val severity = if (item.severity == AttentionSeverity.RED) "red" else "amber"
        span("attention-item__mark attention-item__mark--$severity") {
            span("sr-only") {
                +if (item.severity == AttentionSeverity.RED) {
                    EnglishStrings.OVERVIEW_SEVERITY_RED
                } else {
                    EnglishStrings.OVERVIEW_SEVERITY_AMBER
                }
            }
        }
        span("attention-item__body") {
            span("attention-item__title") { +title }
            span("attention-item__why") { attentionWhy(item) }
        }
        span("attention-item__action") { +action }
    }
}

private fun SPAN.attentionWhy(item: AttentionItem) {
    when (item) {
        is AttentionItem.WebhookFailing ->
            +EnglishStrings.OVERVIEW_WEBHOOK_FAILING_WHY
                .replace("{bad}", item.bad.toString())
                .replace("{n}", item.total.toString())
                .replace("{url}", item.description.ifBlank { endpointOrigin(item.url) })
        AttentionItem.EmailUnverified -> +EnglishStrings.OVERVIEW_EMAIL_UNVERIFIED_WHY
        is AttentionItem.AdminsWithoutSecondFactor ->
            +countText(
                item.count,
                EnglishStrings.OVERVIEW_ADMINS_NO_FACTOR_WHY_ONE,
                EnglishStrings.OVERVIEW_ADMINS_NO_FACTOR_WHY,
            )
        is AttentionItem.UsersNeedSecondFactor ->
            +countText(
                item.count,
                EnglishStrings.OVERVIEW_USERS_NEED_FACTOR_WHY_ONE,
                EnglishStrings.OVERVIEW_USERS_NEED_FACTOR_WHY,
            )
        is AttentionItem.FailedSignInBurst -> {
            // Split before filling in, so a {time} inside a username stays text.
            val (before, after) = EnglishStrings.OVERVIEW_FAILED_BURST_WHY.split("{time}", limit = 2)
            val fill = { part: String ->
                part.replace("{count}", item.burst.count.toString()).replace("{who}", item.burst.who)
            }
            +fill(before)
            clockTime(item.burst.endedAt)
            +fill(after)
        }
    }
}

/** [one] at a count of 1, otherwise [many] with [placeholder] filled in. */
private fun countText(
    n: Number,
    one: String,
    many: String,
    placeholder: String = "{n}",
): String = if (n.toLong() == 1L) one else many.replace(placeholder, n.toString())

/** scheme://host[:port], with no userinfo, path or query; "this endpoint" when there is no host to show. */
private fun endpointOrigin(raw: String): String =
    runCatching { java.net.URI(raw) }
        .getOrNull()
        ?.takeIf { it.scheme != null && it.host != null }
        ?.let { uri -> "${uri.scheme}://${uri.host}${if (uri.port == -1) "" else ":${uri.port}"}" }
        ?: EnglishStrings.OVERVIEW_WEBHOOK_THIS_ENDPOINT

private val CLOCK_FMT = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH).withZone(ZoneOffset.UTC)

/** HH:mm: UTC without JS, the viewer's zone once local-time.js runs. */
private fun FlowOrPhrasingContent.clockTime(instant: Instant) {
    time {
        attributes["datetime"] = DateTimeFormatter.ISO_INSTANT.format(instant.truncatedTo(ChronoUnit.SECONDS))
        attributes["data-local-time"] = "time"
        +"${CLOCK_FMT.format(instant)} UTC"
    }
}

private fun DIV.overviewTiles(
    base: String,
    overview: WorkspaceOverview,
) {
    val users = overview.users
    val apps = overview.applications
    val activeApps = apps.count { it.enabled }
    div("insight-bar") {
        overviewTile(
            "$base/users",
            EnglishStrings.OVERVIEW_USERS,
            users.total,
            EnglishStrings.OVERVIEW_USERS_NOTE
                .replace("{active}", users.active.toString())
                .replace("{disabled}", users.disabled.toString()),
        )
        overviewTile(
            "$base/applications",
            EnglishStrings.OVERVIEW_APPLICATIONS,
            apps.size.toLong(),
            if (apps.isNotEmpty() && activeApps == apps.size) {
                EnglishStrings.OVERVIEW_APPLICATIONS_ALL_ACTIVE
            } else {
                EnglishStrings.OVERVIEW_APPLICATIONS_NOTE.replace("{active}", activeApps.toString())
            },
        )
        overviewTile(
            "$base/sessions",
            EnglishStrings.OVERVIEW_SESSIONS,
            overview.activeSessions,
            countText(
                overview.signedInUsers,
                EnglishStrings.OVERVIEW_SESSIONS_NOTE_ONE,
                EnglishStrings.OVERVIEW_SESSIONS_NOTE,
                "{users}",
            ),
        )
        overviewTile(
            "$base/logs?c=signins&range=24h",
            EnglishStrings.OVERVIEW_SIGN_INS,
            overview.signIns.completed,
            EnglishStrings.OVERVIEW_SIGN_INS_HINT + " · " +
                countText(
                    overview.signIns.failed,
                    EnglishStrings.OVERVIEW_SIGN_INS_NOTE_ONE,
                    EnglishStrings.OVERVIEW_SIGN_INS_NOTE,
                    "{failed}",
                ),
        )
    }
}

private fun DIV.overviewTile(
    href: String,
    label: String,
    value: Long,
    note: String,
) {
    a(href = href, classes = "insight-item") {
        span("insight-item__label") { +label }
        span("insight-item__value") { +value.toString() }
        span("insight-item__hint") { +note }
    }
}

private fun DIV.recentActivityCard(
    base: String,
    recent: List<AuditLogEntry>,
) {
    // The window recent activity is drawn from, so every row it shows is on the page it links to.
    val logs = "$base/logs?range=${LogsRange.MONTH.param}"
    section("ov-card overview__main") {
        div("ov-card__section-label") {
            h2("ov-card__title") { +EnglishStrings.OVERVIEW_RECENT }
            a(href = logs, classes = "ov-card__link") { +EnglishStrings.OVERVIEW_RECENT_ALL }
        }
        if (recent.isEmpty()) {
            emptyLine(EnglishStrings.OVERVIEW_RECENT_NONE)
        } else {
            recent.forEach { entry ->
                val event = entry.event
                a(href = logs, classes = "activity-row") {
                    span("activity-row__time") { timestamp(event.createdAt) }
                    span("activity-row__event") {
                        val outcome = event.eventType.outcome.name.lowercase()
                        span("activity-row__dot activity-row__dot--$outcome") { attributes["aria-hidden"] = "true" }
                        +event.eventType.label()
                    }
                    span("activity-row__who") { +entry.who() }
                }
            }
        }
    }
}

/** The user and the application, or the IP address when no user is known. */
private fun AuditLogEntry.who(): String {
    val subject = username ?: event.ipAddress ?: "—"
    return applicationName?.let { "$subject · $it" } ?: subject
}

private fun DIV.applicationsCard(
    base: String,
    apps: List<Application>,
) {
    section("ov-card") {
        div("ov-card__section-label") {
            h2("ov-card__title") { +EnglishStrings.OVERVIEW_APPLICATIONS }
            a(href = "$base/applications/new", classes = "ov-card__link") { +EnglishStrings.APPLICATIONS_CREATE }
        }
        if (apps.isEmpty()) {
            emptyLine(EnglishStrings.EMPTY_APPLICATIONS)
        } else {
            apps.forEach { app ->
                a(href = "$base/applications/${app.clientId}", classes = "overview-app") {
                    span("overview-app__text") {
                        span("overview-app__name") { +app.name }
                        span("overview-app__meta") {
                            +EnglishStrings.OVERVIEW_APPLICATION_META
                                .replace("{clientId}", app.clientId)
                                .replace("{type}", app.accessType.label.lowercase())
                        }
                    }
                    inlineSvgIcon("chevron-right", "", decorative = true)
                }
            }
        }
    }
}

private fun DIV.setupCard(
    base: String,
    workspace: Tenant,
    identityProviders: List<IdentityProvider>,
) {
    section("ov-card") {
        div("ov-card__section-label") { h2("ov-card__title") { +EnglishStrings.OVERVIEW_SETUP } }
        setupRow(EnglishStrings.OVERVIEW_SETUP_SIGN_UP, "$base/authentication/sign-up") {
            if (workspace.registrationEnabled) {
                EnglishStrings.OVERVIEW_SETUP_SIGN_UP_OPEN
            } else {
                EnglishStrings.OVERVIEW_SETUP_SIGN_UP_INVITE
            }
        }
        setupRow(EnglishStrings.OVERVIEW_SETUP_SIGN_IN, "$base/authentication/sign-in-methods") {
            signInMethods(workspace, identityProviders)
        }
        setupRow(EnglishStrings.OVERVIEW_SETUP_SECOND_FACTOR, "$base/authentication/mfa") {
            mfaPolicyLabel(workspace.mfaPolicy)
        }
        setupRow(EnglishStrings.OVERVIEW_SETUP_LIFETIMES, "$base/settings") {
            EnglishStrings.OVERVIEW_SETUP_LIFETIMES_VALUE
                .replace("{access}", readableDuration(workspace.tokenExpirySeconds))
                .replace("{refresh}", readableDuration(workspace.refreshTokenExpirySeconds))
        }
        div("ov-card__row") {
            span("ov-card__label") { +EnglishStrings.OVERVIEW_SETUP_EMAIL }
            span("ov-card__value") {
                +if (workspace.isSmtpReady) {
                    EnglishStrings.OVERVIEW_SETUP_EMAIL_ON
                        .replace("{host}", workspace.smtpHost.orEmpty())
                        .replace("{port}", workspace.smtpPort.toString())
                } else {
                    EnglishStrings.OVERVIEW_SETUP_EMAIL_OFF
                }
            }
        }
    }
}

private fun SECTION.setupRow(
    label: String,
    href: String,
    value: () -> String,
) {
    div("ov-card__row") {
        span("ov-card__label") { +label }
        span("ov-card__value") { a(href = href) { +value() } }
    }
}

/** The enabled sign-in methods as one sentence: built-in methods first, then the identity providers by name. */
private fun signInMethods(
    workspace: Tenant,
    identityProviders: List<IdentityProvider>,
): String {
    val security = workspace.securityConfig
    val builtIn =
        listOfNotNull(
            EnglishStrings.AUTH_METHOD_PASSWORD_LABEL.takeIf { security.passwordLoginEnabled },
            EnglishStrings.AUTH_METHOD_PASSKEY_LABEL.takeIf { workspace.passkeysEnabled },
            EnglishStrings.AUTH_METHOD_EMAIL_OTP_LABEL.takeIf { security.emailOtpLoginEnabled },
            EnglishStrings.AUTH_METHOD_MAGIC_LINK_LABEL.takeIf { security.magicLinkEnabled },
        ).map { it.lowercase() }
    val providers =
        identityProviders
            .filter { it.enabled }
            .map { provider -> provider.displayName?.takeIf { it.isNotBlank() } ?: provider.provider.value }
    val methods = builtIn + providers
    if (methods.isEmpty()) return EnglishStrings.OVERVIEW_SETUP_SIGN_IN_NONE
    return methods.joinToString(", ").replaceFirstChar { it.uppercaseChar() }
}

private fun mfaPolicyLabel(policy: String): String =
    when (policy) {
        "required" -> EnglishStrings.MFA_POLICY_EVERYONE_LABEL
        "required_admins" -> EnglishStrings.MFA_POLICY_ADMINS_LABEL
        else -> EnglishStrings.MFA_POLICY_OPTIONAL_LABEL
    }
