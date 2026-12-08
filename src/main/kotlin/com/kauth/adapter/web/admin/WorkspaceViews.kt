package com.kauth.adapter.web.admin

import com.kauth.adapter.web.AppInfo
import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.JsIntegrity
import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.domain.model.Application
import com.kauth.domain.model.IdentityProvider
import com.kauth.domain.model.LoginLayout
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.WorkspaceSettingsUpdate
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
                    ghostLinkExternal("/t/${workspace.slug}/authorize", "Open login")
                    ghostLinkExternal("/t/${workspace.slug}/account/login", "Open portal")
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
        span("attention-item__mark attention-item__mark--$severity") { attributes["aria-hidden"] = "true" }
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
                .replace("{url}", item.url)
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
            val line =
                EnglishStrings.OVERVIEW_FAILED_BURST_WHY
                    .replace("{count}", item.burst.count.toString())
                    .replace("{who}", item.burst.who)
            +line.substringBefore("{time}")
            clockTime(item.burst.endedAt)
            +line.substringAfter("{time}")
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
            "$base/logs",
            EnglishStrings.OVERVIEW_SIGN_INS,
            overview.signIns.completed,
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
    section("ov-card overview__main") {
        div("ov-card__section-label") {
            h2("ov-card__title") { +EnglishStrings.OVERVIEW_RECENT }
            a(href = "$base/logs", classes = "ov-card__link") { +EnglishStrings.OVERVIEW_RECENT_ALL }
        }
        if (recent.isEmpty()) {
            emptyLine(EnglishStrings.OVERVIEW_RECENT_NONE)
        } else {
            recent.forEach { entry ->
                val event = entry.event
                a(href = "$base/logs", classes = "activity-row") {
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

/**
 * Holds create-workspace form values for prefill after a failed submission.
 */
data class WorkspacePrefill(
    val slug: String = "",
    val displayName: String = "",
    val issuerUrl: String = "",
    val registrationEnabled: Boolean = true,
    val emailVerificationRequired: Boolean = false,
)

// Create workspace form.
internal fun createWorkspacePageImpl(
    loggedInAs: String,
    allWorkspaces: List<WorkspaceStub> = emptyList(),
    error: String? = null,
    prefill: WorkspacePrefill = WorkspacePrefill(),
): HTML.() -> Unit =
    {
        adminShell(
            pageTitle = "Create workspace",
            activeRail = Rail.OVERVIEW,
            allWorkspaces = allWorkspaces,
            workspaceName = "KotAuth",
            workspaceSlug = null,
            loggedInAs = loggedInAs,
        ) {
            pageBody(PageKind.FORM) {
            adminPage(
                "Workspaces" to "/admin",
                title = "Create workspace",
                subtitle = "A workspace is an isolated authorization boundary.",
                sticky = true,
                actions = {
                    a("/admin", classes = "btn btn--ghost") { +"Cancel" }
                    button(type = ButtonType.submit, classes = "btn btn--primary") {
                        attributes["form"] = "create-workspace-form"
                        +"Create workspace"
                    }
                },
            )

            if (error != null) {
                errorNotice(error)
            }

            // ── Identity card ──────────────────────────────────────
            div("ov-card") {
                h2("ov-card__section-label") { +"Identity" }
                form(
                    action = "/admin/workspaces",
                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                    method = FormMethod.post,
                ) {
                    id = "create-workspace-form"

                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "slug"
                            +"Slug"
                        }
                        div {
                            input(type = InputType.text, name = "slug") {
                                classes = setOf("edit-row__field", "edit-row__field--mono")
                                this.id = "slug"
                                placeholder = "my-company"
                                value = prefill.slug
                                required = true
                                attributes["pattern"] = "[a-z0-9-]+"
                            }
                            div("edit-row__hint") {
                                +"Lowercase letters, numbers, hyphens. Used in token URLs: /t/my-company/…"
                            }
                        }
                    }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "displayName"
                            +"Display name"
                        }
                        input(type = InputType.text, name = "displayName") {
                            classes = setOf("edit-row__field")
                            this.id = "displayName"
                            placeholder = "Acme Inc"
                            value = prefill.displayName
                            required = true
                        }
                    }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "issuerUrl"
                            +"Issuer URL (optional)"
                        }
                        div {
                            input(type = InputType.url, name = "issuerUrl") {
                                classes = setOf("edit-row__field")
                                this.id = "issuerUrl"
                                placeholder = "https://auth.acme.com"
                                value = prefill.issuerUrl
                            }
                            div("edit-row__hint") {
                                +"The 'iss' claim in tokens. Defaults to /t/{slug} if blank."
                            }
                        }
                    }
                }
            }

            // ── Registration Policy card ───────────────────────────
            div("ov-card") {
                h2("ov-card__section-label") { +"Registration policy" }
                switchRow(
                    name = "registrationEnabled",
                    checked = prefill.registrationEnabled,
                    label = "Allow public registration",
                    description = "Anyone can create an account via the hosted login page.",
                    form = "create-workspace-form",
                )
                switchRow(
                    name = "emailVerificationRequired",
                    checked = prefill.emailVerificationRequired,
                    label = "Require email verification",
                    description = "Users must confirm their email address before they can sign in.",
                    form = "create-workspace-form",
                )
            }

            div("page-footer-link") {
                a(href = "/admin/workspaces/import") { +EnglishStrings.IMPORT_LINK_FROM_CREATE }
            }
                    }
}
    }

// Workspace settings form.
internal fun workspaceSettingsPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    values: WorkspaceSettingsUpdate = WorkspaceSettingsUpdate.from(workspace),
    error: String? = null,
    saved: Boolean = false,
    typedLifetimes: Pair<String, String>? = null,
    deleteTyped: String? = null,
    lifetimeError: Pair<String, String>? = null,
): HTML.() -> Unit =
    {
        val slug = workspace.slug
        adminShell(
            pageTitle = "${EnglishStrings.GENERAL_TITLE} · ${workspace.displayName}",
            activeRail = Rail.SETTINGS,
            activeAppSection = "general",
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
                    "Settings" to "/admin/workspaces/$slug/settings",
                    title = EnglishStrings.GENERAL_TITLE,
                    subtitle = EnglishStrings.GENERAL_SUBTITLE,
                    sticky = true,
                    actions = { saveBarActions(GENERAL_FORM_ID, saved = saved) },
                )
                if (error != null) errorNotice(error)

                form(
                    action = "/admin/workspaces/$slug/settings",
                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                    method = FormMethod.post,
                ) {
                    id = GENERAL_FORM_ID
                    attributes["data-dirty-form"] = ""
                    workspaceCard(slug, values)
                    tokenLifetimesCard(values, typedLifetimes, lifetimeError)
                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.GENERAL_ADVANCED_SECTION }
                        switchRow(
                            name = "corsAllowCredentials",
                            checked = values.corsAllowCredentials,
                            label = EnglishStrings.GENERAL_CORS_CREDENTIALS_LABEL,
                            description = EnglishStrings.GENERAL_CORS_CREDENTIALS_DESC,
                        )
                    }
                }

                // Outside the settings form: forms can't nest, and a delete must never ride along with a save.
                if (!workspace.isMaster) workspaceDeleteZone(slug, deleteTyped)
            }
        }
    }

internal const val GENERAL_FORM_ID = "general-form"

private fun FlowContent.workspaceCard(
    slug: String,
    values: WorkspaceSettingsUpdate,
) {
    div("ov-card") {
        h2("ov-card__section-label") { +EnglishStrings.GENERAL_WORKSPACE_SECTION }
        p("edit-row__hint") { +EnglishStrings.GENERAL_WORKSPACE_DESC }
        div("edit-row") {
            label("edit-row__label") {
                htmlFor = "field-displayName"
                +EnglishStrings.GENERAL_NAME_LABEL
            }
            input(type = InputType.text, name = "displayName") {
                this.id = "field-displayName"
                classes = setOf("edit-row__field")
                required = true
                value = values.displayName
            }
        }
        div("edit-row") {
            span("edit-row__label") { +EnglishStrings.GENERAL_SLUG_LABEL }
            div {
                code("edit-row__static") { +slug }
                div("edit-row__hint") { +EnglishStrings.GENERAL_SLUG_FIXED }
            }
        }
        div("edit-row") {
            label("edit-row__label") {
                htmlFor = "field-publicBaseUrl"
                +EnglishStrings.WORKSPACE_PUBLIC_DOMAIN_LABEL
            }
            div {
                input(type = InputType.url, name = "publicBaseUrl") {
                    this.id = "field-publicBaseUrl"
                    classes = setOf("edit-row__field")
                    placeholder = EnglishStrings.GENERAL_PUBLIC_DOMAIN_PLACEHOLDER
                    value = values.publicBaseUrl.orEmpty()
                }
                div("edit-row__hint") { +EnglishStrings.WORKSPACE_PUBLIC_DOMAIN_HINT }
            }
        }
        div("edit-row") {
            label("edit-row__label") {
                htmlFor = "field-issuerUrl"
                +EnglishStrings.GENERAL_ISSUER_LABEL
            }
            div {
                input(type = InputType.url, name = "issuerUrl") {
                    this.id = "field-issuerUrl"
                    classes = setOf("edit-row__field")
                    placeholder = EnglishStrings.GENERAL_PUBLIC_DOMAIN_PLACEHOLDER + "/t/$slug"
                    value = values.issuerUrl.orEmpty()
                }
                div("edit-row__hint") { +EnglishStrings.GENERAL_ISSUER_HINT }
            }
        }
    }
}

private fun FlowContent.tokenLifetimesCard(
    values: WorkspaceSettingsUpdate,
    typed: Pair<String, String>?,
    error: Pair<String, String>?,
) {
    div("ov-card") {
        h2("ov-card__section-label") { +EnglishStrings.GENERAL_TOKENS_SECTION }
        p("edit-row__hint") { +EnglishStrings.GENERAL_TOKENS_INTRO }
        lifetimeRow(
            name = "tokenExpirySeconds",
            label = EnglishStrings.GENERAL_ACCESS_LABEL,
            hint = EnglishStrings.GENERAL_ACCESS_HINT,
            seconds = values.tokenExpirySeconds,
            typed = typed?.first,
            error = error?.takeIf { it.first == "tokenExpirySeconds" }?.second,
            messages = mapOf("data-min-message" to EnglishStrings.GENERAL_LIFETIME_MIN),
        )
        lifetimeRow(
            name = "refreshTokenExpirySeconds",
            label = EnglishStrings.GENERAL_REFRESH_LABEL,
            hint = EnglishStrings.GENERAL_REFRESH_HINT,
            seconds = values.refreshTokenExpirySeconds,
            typed = typed?.second,
            error = error?.takeIf { it.first == "refreshTokenExpirySeconds" }?.second,
            messages =
                mapOf(
                    "data-min-message" to EnglishStrings.GENERAL_LIFETIME_MIN,
                    "data-gt-field" to "tokenExpirySeconds",
                    "data-gt-message" to EnglishStrings.GENERAL_LIFETIME_ORDER,
                ),
        )
    }
}

/** A lifetime in seconds with its readable duration and inline error; live-text.js keeps both current. */
private fun FlowContent.lifetimeRow(
    name: String,
    label: String,
    hint: String,
    seconds: Long,
    typed: String?,
    error: String?,
    messages: Map<String, String>,
) {
    numberRowText(
        name = name,
        label = label,
        text = typed ?: seconds.toString(),
        min = 60,
        max = null,
        hint = hint,
        required = true,
        inputAttributes = messages,
        after = {
            span("edit-row__note") {
                attributes["data-duration-for"] = name
                attributes["data-note"] = EnglishStrings.DURATION_NOTE
                attributes["data-units"] = DURATION_UNIT_FORMS
                +(if (typed == null) durationNote(seconds) else "")
            }
            p("edit-row__error") {
                attributes["data-error-for"] = name
                attributes["role"] = "alert"
                if (error == null) hidden = true else +error
            }
        },
    )
}

/** "Delete workspace…" reveals the shared typed confirmation; a disclosure, so it works without JS. */
private fun FlowContent.workspaceDeleteZone(
    slug: String,
    typed: String?,
) {
    div("ov-card danger-zone") {
        h2("ov-card__section-label") { +EnglishStrings.DANGER_ZONE_HEADING }
        details("workspace-delete") {
            if (typed != null) open = true
            summary("danger-zone__card") {
                div("danger-zone__body") {
                    p("danger-zone__title") { +EnglishStrings.WORKSPACE_DELETE_TITLE }
                    p("danger-zone__desc") { +EnglishStrings.WORKSPACE_DELETE_DESC }
                }
                span("btn btn--danger btn--sm") { +EnglishStrings.WORKSPACE_DELETE_REVEAL }
            }
            typedDeleteCard(
                effects =
                    listOf(
                        EnglishStrings.WORKSPACE_DELETE_EFFECT_STOPS,
                        EnglishStrings.WORKSPACE_DELETE_EFFECT_SESSIONS,
                        EnglishStrings.WORKSPACE_DELETE_EFFECT_KEPT,
                    ),
                action = "/admin/workspaces/$slug/settings/delete",
                cancelHref = "/admin/workspaces/$slug/settings",
                deleteLabel = EnglishStrings.WORKSPACE_DELETE_BUTTON,
                field =
                    TypedDeleteField(
                        name = "confirmSlug",
                        confirmValue = slug,
                        label = EnglishStrings.WORKSPACE_DELETE_CONFIRM_LABEL,
                        buttonId = "workspace-delete-button",
                        typed = typed.orEmpty(),
                        invalid = typed != null,
                    ),
            )
        }
    }
}

// Branding page.
internal fun brandingPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    availableLocales: Set<String> = setOf("en"),
    error: String? = null,
    saved: Boolean = false,
): HTML.() -> Unit =
    {
        adminShell(
            pageTitle = "Branding · ${workspace.displayName}",
            activeRail = Rail.SETTINGS,
            activeAppSection = "branding",
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = workspace.slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            toastMessage = if (saved) EnglishStrings.TOAST_BRANDING_SAVED else null,
        ) {
            // Wide despite being a settings form: the live preview sits beside the fields.
            pageBody(PageKind.WIDE) {
            val t = workspace.theme
            val slug = workspace.slug

            adminPage(
                "Workspaces" to "/admin",
                slug to "/admin/workspaces/$slug",
                "Settings" to "/admin/workspaces/$slug/settings",
                title = "Branding",
                subtitle = "Customize the appearance of ${workspace.displayName}'s auth pages and email identity.",
                sticky = true,
                actions = {
                    saveBarActions("branding-form", saved = saved)
                },
            )
            if (error != null) {
                errorNotice(error)
            }

            // ── Two-column layout ──────────────────────────────────
            form(
                action = "/admin/workspaces/$slug/settings/branding",
                encType = FormEncType.applicationXWwwFormUrlEncoded,
                method = FormMethod.post,
            ) {
                id = "branding-form"
                attributes["data-dirty-form"] = ""
            }

            div("branding-layout") {

                // ══════════════════════════════════════════════
                //  LEFT COLUMN — form sections
                // ══════════════════════════════════════════════
                div("branding-form") {

                    details("ov-card ov-card--collapsible") {
                        attributes["open"] = ""
                        summary("ov-card__section-label") { +EnglishStrings.BRAND_IDENTITY_HEADING }
                        val imageBase = "/admin/workspaces/$slug/settings/branding/image"
                        div("edit-col") {
                            imageSlot(
                                label = EnglishStrings.IMAGE_LOGO_FIELD,
                                currentUrl = t.logoUrl,
                                uploadAction = "$imageBase/logo",
                                removeAction = "$imageBase/logo/remove",
                                urlFieldName = "themeLogoUrl",
                                urlFormId = "branding-form",
                                hint = EnglishStrings.IMAGE_LOGO_HINT,
                            )
                        }
                        div("edit-col") {
                            imageSlot(
                                label = EnglishStrings.IMAGE_FAVICON_FIELD,
                                currentUrl = t.faviconUrl,
                                uploadAction = "$imageBase/favicon",
                                removeAction = "$imageBase/favicon/remove",
                                urlFieldName = "themeFaviconUrl",
                                urlFormId = "branding-form",
                                hint = EnglishStrings.IMAGE_FAVICON_HINT,
                            )
                        }
                        div("edit-col") {
                            span("edit-row__label") { +"Accent color" }
                            div {
                                colorField("Accent", "accent", "themeAccentColor", t.accentColor)
                            }
                        }
                        val eb = workspace.emailBranding
                        div("edit-col") {
                            label("edit-row__label") {
                                htmlFor = "field-emailSupportEmail"
                                +"Support email"
                            }
                            div {
                                input(type = InputType.email, name = "emailSupportEmail") {
                                    attributes["form"] = "branding-form"
                                    this.id = "field-emailSupportEmail"
                                    classes = setOf("edit-row__field")
                                    value = eb?.supportEmail ?: ""
                                    attributes["placeholder"] = "support@example.com"
                                }
                                div("edit-row__hint") {
                                    +"Shown in transactional email footers. Optional."
                                }
                            }
                        }
                    }

                    details("ov-card ov-card--collapsible") {
                        attributes["open"] = ""
                        summary("ov-card__section-label") { +EnglishStrings.VISUAL_THEME_HEADING }
                        div("edit-col") {
                            span("edit-row__label") { +"Theme preset" }
                            div("preset-group") {
                                button(type = ButtonType.button) {
                                    classes = setOf("preset-btn")
                                    attributes["data-preset"] = "dark"
                                    +"Dark"
                                }
                                button(type = ButtonType.button) {
                                    classes = setOf("preset-btn")
                                    attributes["data-preset"] = "light"
                                    +"Light"
                                }
                                button(type = ButtonType.button) {
                                    classes = setOf("preset-btn")
                                    attributes["data-preset"] = "simple"
                                    +"Simple"
                                }
                            }
                        }
                        div("edit-col") {
                            span("edit-row__label") { +"Colors" }
                            div("color-grid") {
                                colorField("Accent hover", "accent-hover", "themeAccentHover", t.accentHoverColor)
                                colorField("Accent text", "accent-fg", "themeAccentForeground", t.accentForeground)
                                colorField("Page background", "page-bg", "themeBgDeep", t.bgDeep)
                                colorField("Surface", "surface", "themeSurface", t.surface)
                                colorField("Input background", "input-bg", "themeBgInput", t.bgInput)
                                colorField("Border", "border", "themeBorderColor", t.borderColor)
                                colorField("Text primary", "text", "themeTextPrimary", t.textPrimary)
                                colorField("Text muted", "muted", "themeTextMuted", t.textMuted)
                                colorField(
                                    EnglishStrings.BRANDING_COLOR_ERROR,
                                    "error",
                                    "themeErrorColor",
                                    t.resolvedErrorColor,
                                )
                                colorField(
                                    EnglishStrings.BRANDING_COLOR_SUCCESS,
                                    "success",
                                    "themeSuccessColor",
                                    t.resolvedSuccessColor,
                                )
                            }
                            p("edit-row__hint") { +EnglishStrings.BRANDING_FEEDBACK_COLORS_HINT }
                        }
                        div("edit-col") {
                            label("edit-row__label") {
                                htmlFor = "field-themeFontFamily"
                                +"Font family"
                            }
                            val fontOptions = listOf(
                                "Inter",
                                "Montserrat",
                                "IBM Plex Sans",
                                "DM Sans",
                                "Source Sans 3",
                            )
                            select {
                                this.id = "field-themeFontFamily"
                                name = "themeFontFamily"
                                attributes["form"] = "branding-form"
                                classes = setOf("edit-row__field")
                                for (f in fontOptions) {
                                    option {
                                        value = f
                                        if (t.fontFamily == f) selected = true
                                        +f
                                    }
                                }
                            }
                        }
                        div("edit-col") {
                            label("edit-row__label") {
                                htmlFor = "field-radius"
                                +"Border radius"
                            }
                            div {
                                div("preset-group") {
                                    val radiusPresets = listOf("0px" to "Sharp", "8px" to "Rounded", "40px" to "Pill")
                                    for ((rv, label) in radiusPresets) {
                                        button(type = ButtonType.button) {
                                            classes = if (t.borderRadius == rv) {
                                                setOf("preset-btn", "preset-btn--active")
                                            } else {
                                                setOf("preset-btn")
                                            }
                                            attributes["data-radius"] = rv
                                            +label
                                        }
                                    }
                                }
                                input(type = InputType.text, name = "themeBorderRadius") {
                                    attributes["form"] = "branding-form"
                                    classes = setOf("edit-row__field")
                                    id = "field-radius"
                                    value = t.borderRadius
                                    placeholder = "e.g. 0px, 6px, 12px"
                                    attributes["data-radius-input"] = ""
                                }
                            }
                        }
                        div("edit-col") {
                            label("edit-row__label") {
                                htmlFor = "field-themeDefaultLocale"
                                +"Language"
                            }
                            div {
                                select {
                                    this.id = "field-themeDefaultLocale"
                                    name = "themeDefaultLocale"
                                    attributes["form"] = "branding-form"
                                    classes = setOf("edit-row__field")
                                    option {
                                        value = ""
                                        if (t.defaultLocale.isNullOrBlank()) selected = true
                                        +"Auto-detect (browser Accept-Language)"
                                    }
                                    for (loc in availableLocales.sorted()) {
                                        option {
                                            value = loc
                                            if (t.defaultLocale == loc) selected = true
                                            +loc
                                        }
                                    }
                                }
                                div("edit-row__hint") {
                                    +"Fallback language for auth pages when the browser does not"
                                    +" request a loaded locale. Add bundles via KAUTH_I18N_BUNDLE_DIR"
                                    +" to expand this list."
                                }
                            }
                        }
                    }

                    details("ov-card ov-card--collapsible") {
                        attributes["open"] = ""
                        summary("ov-card__section-label") { +EnglishStrings.BRANDING_LOGIN_LAYOUT_TITLE }
                        div("edit-col") {
                            label("edit-row__label") {
                                htmlFor = "themeLoginLayout"
                                +EnglishStrings.BRANDING_LOGIN_LAYOUT_FIELD
                            }
                            div {
                                select {
                                    id = "themeLoginLayout"
                                    name = "themeLoginLayout"
                                    attributes["form"] = "branding-form"
                                    classes = setOf("edit-row__field")
                                    LoginLayout.entries.forEach { layout ->
                                        option {
                                            value = layout.name
                                            if (layout == t.loginLayout) selected = true
                                            +layout.name.lowercase().replaceFirstChar { it.uppercase() }
                                        }
                                    }
                                }
                                div("edit-row__hint") { +EnglishStrings.BRANDING_LOGIN_LAYOUT_DESC }
                            }
                        }
                        switchRow(
                            name = "themeShowSignInApp",
                            checked = t.showSignInApp,
                            label = EnglishStrings.BRANDING_SHOW_SIGN_IN_APP,
                            description = EnglishStrings.BRANDING_SHOW_SIGN_IN_APP_HINT,
                            form = "branding-form",
                        )
                        div("edit-col") {
                            label("edit-row__label") {
                                htmlFor = "field-login-tagline"
                                +EnglishStrings.BRANDING_LOGIN_TAGLINE_FIELD
                            }
                            div {
                                input(type = InputType.text, name = "themeLoginTagline") {
                                    attributes["form"] = "branding-form"
                                    classes = setOf("edit-row__field")
                                    id = "field-login-tagline"
                                    value = t.loginTagline ?: ""
                                    placeholder = workspace.displayName
                                    attributes["maxlength"] = "200"
                                }
                                div("edit-row__hint") { +EnglishStrings.BRANDING_LOGIN_TAGLINE_HINT }
                            }
                        }
                        div("edit-col") {
                            imageSlot(
                                label = EnglishStrings.BRANDING_LOGIN_BG_FIELD,
                                currentUrl = t.loginBackgroundUrl,
                                uploadAction = "/admin/workspaces/$slug/settings/branding/image/background",
                                removeAction = "/admin/workspaces/$slug/settings/branding/image/background/remove",
                                urlFieldName = "themeLoginBackgroundUrl",
                                urlFormId = "branding-form",
                                hint = "${EnglishStrings.BRANDING_LOGIN_BG_HINT} ${EnglishStrings.IMAGE_BACKGROUND_HINT}",
                            )
                        }
                    }
                }

                // ══════════════════════════════════════════════
                //  RIGHT COLUMN — sticky live preview
                // ══════════════════════════════════════════════
                div("branding-preview") {
                    div("preview-panel") {
                        div("preview-panel__header") { +"Preview" }
                        div("preview-panel__body") {
                            id = "preview-body"
                            style = "background:${t.bgDeep};"

                            div {
                                val mockClasses =
                                    if (t.loginLayout == LoginLayout.SPLIT) {
                                        "auth-mock auth-mock--split"
                                    } else {
                                        "auth-mock"
                                    }
                                classes = setOf(*mockClasses.split(" ").toTypedArray())
                                id = "preview-mock"

                                aside("auth-mock__panel") {
                                    id = "preview-panel-split"
                                    val bg = t.loginBackgroundUrl
                                    if (!bg.isNullOrBlank()) {
                                        style = "background-image:url('${bg.replace("'", "%27")}');"
                                    }
                                    p("auth-mock__panel-tagline") {
                                        id = "preview-panel-tagline"
                                        +(t.loginTagline ?: workspace.displayName)
                                    }
                                }

                                div("auth-mock__card") {
                                    id = "preview-card"
                                    style = "--pm-accent:${t.accentColor};--pm-accent-fg:${t.accentForeground};--pm-card:${t.surface};--pm-input:${t.bgInput};--pm-border:${t.borderColor};--pm-text:${t.textPrimary};--pm-muted:${t.textMuted};--pm-radius:${t.borderRadius};--pm-error:${t.resolvedErrorColor};--pm-success:${t.resolvedSuccessColor};"

                                    div("auth-mock__logo-area") {
                                        div("auth-mock__logo-placeholder") {
                                            id = "preview-logo-placeholder"
                                            +"LOGO"
                                        }
                                        div("auth-mock__title") { +"Sign in" }
                                        div("auth-mock__subtitle") {
                                            +"to continue to ${workspace.displayName}"
                                        }
                                    }
                                    div("auth-mock__alert auth-mock__alert--error") {
                                        +EnglishStrings.BRANDING_PREVIEW_ERROR
                                    }
                                    div("auth-mock__field") {
                                        style = "border-radius:${t.borderRadius};"
                                        +"Email or username"
                                    }
                                    div("auth-mock__field") {
                                        style = "border-radius:${t.borderRadius};"
                                        +"Password"
                                    }
                                    div("auth-mock__btn") {
                                        id = "preview-btn"
                                        style = "background:${t.accentColor};color:${t.accentForeground};border-radius:${t.borderRadius};"
                                        +"Sign in"
                                    }
                                    div("auth-mock__alert auth-mock__alert--success") {
                                        +EnglishStrings.BRANDING_PREVIEW_SUCCESS
                                    }
                                    div("auth-mock__footer") {
                                        +"No account? "
                                        a("#") { +"Register" }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // ── Script: live preview + presets (external) ──────────
            script(src = "/static/js/branding.min.js?v=${AppInfo.assetVersion}") {
                attributes["defer"] = "true"
                JsIntegrity.branding?.let { attributes["integrity"] = it }
                attributes["crossorigin"] = "anonymous"
            }
                    }
}
    }

// ── Color field helper ─────────────────────────────────────────────────
// Renders one cell in the .color-grid: label + swatch/native picker + hex input.
// `key` is the short preview key (e.g. "accent"), `formName` is the form field name.
private fun DIV.colorField(label: String, key: String, formName: String, currentValue: String) {
    div("color-field") {
        div("color-field__label") { +label }
        div("color-field__picker") {
            div("color-field__swatch-wrap") {
                div("color-field__swatch") {
                    id = "swatch-$key"
                    style = "background:$currentValue;"
                }
                input(type = InputType.color) {
                    classes = setOf("color-field__native")
                    id = "native-$key"
                    attributes["aria-label"] = "$label ${EnglishStrings.BRANDING_COLOR_PICKER_SUFFIX}"
                    name = formName
                    attributes["form"] = "branding-form"
                    value = currentValue
                    attributes["data-color-key"] = key
                }
            }
            input(type = InputType.text) {
                classes = setOf("color-field__hex")
                id = "hex-$key"
                attributes["aria-label"] = "$label ${EnglishStrings.BRANDING_COLOR_HEX_SUFFIX}"
                value = currentValue.uppercase()
                maxLength = "7"
                attributes["data-hex-key"] = key
            }
        }
    }
}

internal fun FlowContent.radioRow(
    name: String,
    value: String,
    checked: Boolean,
    label: String,
    description: String,
) {
    label("radio-row") {
        input(type = InputType.radio, name = name) {
            this.value = value
            this.checked = checked
        }
        div("radio-row__body") {
            span("radio-row__label") { +label }
            span("radio-row__desc") { +description }
        }
    }
}
