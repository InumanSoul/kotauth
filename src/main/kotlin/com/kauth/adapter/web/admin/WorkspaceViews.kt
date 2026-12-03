package com.kauth.adapter.web.admin

import com.kauth.adapter.web.AppInfo
import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.JsIntegrity
import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.domain.model.Application
import com.kauth.domain.model.EMAIL_OTP_LOCKOUT_THRESHOLD
import com.kauth.domain.model.IdentityProvider
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.SignInFlow
import com.kauth.domain.model.LoginLayout
import com.kauth.domain.model.MAGIC_LINK_TTL_MINUTES
import com.kauth.domain.model.NameFormat
import com.kauth.domain.model.PASSWORD_MIN_LENGTH_RANGE
import com.kauth.domain.model.MAX_SESSIONS_PER_APP
import com.kauth.domain.model.PortalLayout
import com.kauth.domain.model.Tenant
import kotlinx.html.*

/**
 * Workspace-related admin views.
 *
 * Contains the workspace overview/detail page (new design) and all
 * workspace settings pages (migrated as-is from AdminView).
 *
 * Workspace Detail (new design) — shows insight bar, notice banner, and applications table.
 *
 * This replaces the old workspaceDetailPage() with the new design from
 * kotauth-workspace-overview.html.
 */
internal fun workspaceDetailPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    apps: List<Application> = emptyList(),
    loggedInAs: String,
    identityProviders: List<IdentityProvider> = emptyList(),
    toastMessage: String? = null,
): HTML.() -> Unit =
    {
        val appPairs = apps.map { it.clientId to it.name }
        adminShell(
            pageTitle = workspace.displayName,
            toastMessage = toastMessage,
            activeRail = "apps",
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = workspace.slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            apps = appPairs,
            loggedInAs = loggedInAs,
        ) {
            div("content-inner") {
            breadcrumb(
                "Workspaces" to "/admin",
                workspace.slug to null,
            )

            // ── Page header with workspace avatar ────────────────────
            div("page-header") {
                div("page-header__left") {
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
                    div("page-header__identity") {
                        h1("page-header__title") { +workspace.displayName }
                        div("page-header__meta") {
                            span("page-header__slug") {
                                +workspace.slug
                            }
                        }
                    }
                }
                div("page-header__actions") {
                    ghostLinkExternal("/t/${workspace.slug}/authorize", "Open Login")
                    ghostLinkExternal("/t/${workspace.slug}/account/login", "Open Portal")
                    primaryLink(
                        "/admin/workspaces/${workspace.slug}/applications/new",
                        "Create Application",
                        "plus",
                    )
                }
            }

            // ── Notice banner (conditional: SMTP not configured) ─────
            if (!workspace.isSmtpReady) {
                notice(
                    title = "SMTP not configured",
                    description = "Email delivery is disabled. " +
                        "Users cannot receive verification or password reset emails.",
                    linkHref = "/admin/workspaces/${workspace.slug}/settings/smtp",
                    linkText = "Configure SMTP",
                )
            }

            // ── Insight bar ──────────────────────────────────────────
            div("insight-bar") {
                // Registration
                a(
                    href = "/admin/workspaces/${workspace.slug}/settings/security",
                    classes = "insight-item",
                ) {
                    span("insight-item__label") { +"Registration" }
                    if (workspace.registrationEnabled) {
                        span("insight-item__value insight-item__value--ok") { +"Open" }
                    } else {
                        span("insight-item__value insight-item__value--warn") { +"Closed" }
                    }
                    span("insight-item__hint") {
                        +"Email verification ${if (workspace.emailVerificationRequired) "on" else "off"}"
                    }
                    span("insight-item__arrow") {
                        +"Security policy"
                        inlineSvgIcon("arrow-small", "arrow")
                    }
                }

                // Token TTL
                a(
                    href = "/admin/workspaces/${workspace.slug}/settings/security",
                    classes = "insight-item",
                ) {
                    span("insight-item__label") { +"Token TTL" }
                    span("insight-item__value insight-item__value--mono") {
                        +formatTtl(workspace.tokenExpirySeconds)
                        +" / "
                        +formatTtl(workspace.refreshTokenExpirySeconds)
                    }
                    span("insight-item__hint") { +"Access · Refresh" }
                    span("insight-item__arrow") {
                        +"Security policy"
                        inlineSvgIcon("arrow-small", "arrow")
                    }
                }

                // Identity Providers
                a(
                    href = "/admin/workspaces/${workspace.slug}/settings/identity-providers",
                    classes = "insight-item",
                ) {
                    span("insight-item__label") { +"Identity Providers" }
                    val enabledProviders = identityProviders.filter { it.enabled }
                    when {
                        identityProviders.isEmpty() -> {
                            span("insight-item__value insight-item__value--muted") { +"None" }
                            span("insight-item__hint") { +"Password auth only" }
                        }
                        enabledProviders.isEmpty() -> {
                            span("insight-item__value insight-item__value--warn") {
                                +"${identityProviders.size} configured"
                            }
                            span("insight-item__hint") { +"None enabled \u2014 password auth only" }
                        }
                        else -> {
                            span("insight-item__value insight-item__value--ok") {
                                +"${enabledProviders.size} enabled"
                            }
                            span("insight-item__hint") {
                                +enabledProviders.joinToString(" \u00b7 ") { provider ->
                                    provider.displayName?.takeIf { it.isNotBlank() } ?: provider.provider.value
                                }
                            }
                        }
                    }
                    span("insight-item__arrow") {
                        +"Add provider"
                        inlineSvgIcon("arrow-small", "arrow")
                    }
                }

                // API Keys
                a(
                    href = "/admin/workspaces/${workspace.slug}/settings/api-keys",
                    classes = "insight-item",
                ) {
                    span("insight-item__label") { +"API Keys" }
                    span("insight-item__value") { +"—" }
                    span("insight-item__hint") { +"Keys issued · 0 webhooks" }
                    span("insight-item__arrow") {
                        +"Manage"
                        inlineSvgIcon("arrow-small", "arrow")
                    }
                }
            }

            // ── Applications ────────────────────────────────────────
            div("ov-card") {
                h2("ov-card__section-label") { +"Applications" }

                if (apps.isEmpty()) {
                    emptyState(
                        iconName = "redirect",
                        title = "No applications yet",
                        description = "Register your first OAuth2 / OIDC client to get started.",
                    ) {
                        a(
                            href = "/admin/workspaces/${workspace.slug}/applications/new",
                            classes = "empty-state__cta",
                        ) { +"+ Create Application" }
                    }
                } else {
                    table("data-table") {
                        thead {
                            tr {
                                th { +EnglishStrings.COL_NAME }
                                th {
                                    style = "width:210px;"
                                    +"Client ID"
                                }
                                th {
                                    style = "width:110px;"
                                    +"Type"
                                }
                                th {
                                    style = "width:110px;"
                                    +"Status"
                                }
                                th { style = "width:70px;" }
                            }
                        }
                        tbody {
                            apps.forEach { app ->
                                tr {
                                    // The application's name is its identity here and carries the
                                    // link; the client_id is the technical value beside it.
                                    td {
                                        a(
                                            href =
                                                "/admin/workspaces/${workspace.slug}/applications/${app.clientId}",
                                            classes = "data-table__name",
                                        ) { +app.name }
                                    }
                                    td { span("data-table__meta") { +app.clientId } }
                                    td { accessTypeLabel(app.accessType) }
                                    td { applicationStatus(app.enabled) }
                                    td {
                                        div("data-table__actions") {
                                            a(
                                                href =
                                                    "/admin/workspaces/${workspace.slug}" +
                                                        "/applications/${app.clientId}",
                                                classes = "btn btn--ghost btn--sm",
                                            ) {
                                                +EnglishStrings.ACTION_VIEW_DETAIL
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
    }

/**
 * TTL Formatting
 */
private fun formatTtl(seconds: Long): String =
    when {
        seconds >= 86400 && seconds % 86400 == 0L -> "${seconds / 86400}d"
        seconds >= 3600 && seconds % 3600 == 0L -> "${seconds / 3600}h"
        seconds >= 60 && seconds % 60 == 0L -> "${seconds / 60}m"
        else -> "${seconds}s"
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
            pageTitle = "Create Workspace",
            activeRail = "apps",
            allWorkspaces = allWorkspaces,
            workspaceName = "KotAuth",
            workspaceSlug = null,
            loggedInAs = loggedInAs,
        ) {
            div("content-inner content-inner--wide") {
            breadcrumb(
                "Workspaces" to "/admin",
                "Create Workspace" to null,
            )

            // ── Page header with external submit ───────────────────
            div("page-header") {
                div("page-header__left") {
                    div("page-header__identity") {
                        h1("page-header__title") { +"Create Workspace" }
                        p("page-header__sub") {
                            +"A workspace is an isolated authorization boundary."
                        }
                    }
                }
                div("page-header__actions") {
                    a("/admin", classes = "btn btn--ghost") { +"Cancel" }
                    button(type = ButtonType.submit, classes = "btn btn--primary") {
                        attributes["form"] = "create-workspace-form"
                        +"Create Workspace"
                    }
                }
            }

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
                            +"Display Name"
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
                h2("ov-card__section-label") { +"Registration Policy" }
                label("check-row") {
                    input(type = InputType.checkBox, name = "registrationEnabled") {
                        attributes["form"] = "create-workspace-form"
                        if (prefill.registrationEnabled) checked = true
                        attributes["value"] = "true"
                    }
                    div("check-row__body") {
                        span("check-row__label") { +"Allow public registration" }
                        span("check-row__desc") {
                            +"Anyone can create an account via the hosted login page."
                        }
                    }
                }
                label("check-row") {
                    input(type = InputType.checkBox, name = "emailVerificationRequired") {
                        attributes["form"] = "create-workspace-form"
                        if (prefill.emailVerificationRequired) checked = true
                        attributes["value"] = "true"
                    }
                    div("check-row__body") {
                        span("check-row__label") { +"Require email verification" }
                        span("check-row__desc") {
                            +"Users must confirm their email address before they can sign in."
                        }
                    }
                }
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
    error: String? = null,
    saved: Boolean = false,
): HTML.() -> Unit =
    {
        val slug = workspace.slug
        adminShell(
            pageTitle = "General Settings · ${workspace.displayName}",
            activeRail = "settings",
            activeAppSection = "general",
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            toastMessage = if (saved) EnglishStrings.TOAST_SETTINGS_SAVED else null,
        ) {
            div("content-inner") {
            breadcrumb(
                "Workspaces" to "/admin",
                slug to "/admin/workspaces/$slug",
                "Settings" to "/admin/workspaces/$slug/settings",
                "General" to null,
            )

            div("page-header") {
                div("page-header__left") {
                    div("page-header__identity") {
                        h1("page-header__title") { +"General Settings" }
                        p("page-header__sub") {
                            +"Configure identity, token lifetimes and registration policy for ${workspace.displayName}."
                        }
                    }
                }
                div("page-header__actions") {
                    button(type = ButtonType.submit) {
                        classes = setOf("btn", "btn--primary")
                        attributes["form"] = "general-form"
                        +"Save Changes"
                    }
                }
            }
            if (error != null) {
                errorNotice(error)
            }

            form(
                action = "/admin/workspaces/$slug/settings",
                encType = FormEncType.applicationXWwwFormUrlEncoded,
                method = FormMethod.post,
            ) {
                id = "general-form"

                // ── Identity ───────────────────────────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +"Identity" }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-displayName"
                            +"Display Name"
                        }
                        input(type = InputType.text, name = "displayName") {
                            this.id = "field-displayName"
                            classes = setOf("edit-row__field")
                            required = true
                            value = workspace.displayName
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
                                placeholder = "https://auth.example.com"
                                value = workspace.publicBaseUrl ?: ""
                            }
                            div("edit-row__hint") { +EnglishStrings.WORKSPACE_PUBLIC_DOMAIN_HINT }
                        }
                    }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-issuerUrl"
                            +"Issuer URL"
                        }
                        div {
                            input(type = InputType.url, name = "issuerUrl") {
                                this.id = "field-issuerUrl"
                                classes = setOf("edit-row__field")
                                placeholder = "https://auth.example.com"
                                value = workspace.issuerUrl ?: ""
                            }
                            div("edit-row__hint") {
                                +"The "
                                code { +"iss" }
                                +" claim in tokens. Defaults to "
                                code { +"/t/$slug" }
                                +" if blank."
                            }
                        }
                    }
                }

                // ── Token Lifetimes ────────────────────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +"Token Lifetimes" }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-tokenExpirySeconds"
                            +"Access Token TTL"
                        }
                        div {
                            input(type = InputType.number, name = "tokenExpirySeconds") {
                                this.id = "field-tokenExpirySeconds"
                                classes = setOf("edit-row__field", "edit-row__field--mono")
                                required = true
                                attributes["min"] = "60"
                                value = workspace.tokenExpirySeconds.toString()
                            }
                            div("edit-row__hint") { +"Seconds. Minimum 60. Typical: 3600 (1h)." }
                        }
                    }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-refreshTokenExpirySeconds"
                            +"Refresh Token TTL"
                        }
                        div {
                            input(type = InputType.number, name = "refreshTokenExpirySeconds") {
                                this.id = "field-refreshTokenExpirySeconds"
                                classes = setOf("edit-row__field", "edit-row__field--mono")
                                required = true
                                attributes["min"] = "60"
                                value = workspace.refreshTokenExpirySeconds.toString()
                            }
                            div("edit-row__hint") { +"Seconds. Must be ≥ access token TTL. Typical: 86400 (24h)." }
                        }
                    }
                }

                // ── Registration Policy ────────────────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +"Registration Policy" }
                    label("check-row") {
                        input(type = InputType.checkBox, name = "registrationEnabled") {
                            attributes["value"] = "true"
                            if (workspace.registrationEnabled) checked = true
                        }
                        span("check-row__label") { +"Allow public registration" }
                    }
                    label("check-row") {
                        input(type = InputType.checkBox, name = "emailVerificationRequired") {
                            attributes["value"] = "true"
                            if (workspace.emailVerificationRequired) checked = true
                        }
                        span("check-row__label") { +"Require email verification" }
                    }
                }

                // ── Name Fields ──────────────────────────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +EnglishStrings.ADMIN_NAME_FORMAT_SECTION }
                    div("radio-group") {
                        radioRow(
                            "nameFormat",
                            NameFormat.FULL_NAME.name,
                            workspace.nameFormat == NameFormat.FULL_NAME,
                            EnglishStrings.ADMIN_NAME_FORMAT_FULL_LABEL,
                            EnglishStrings.ADMIN_NAME_FORMAT_FULL_DESC,
                        )
                        radioRow(
                            "nameFormat",
                            NameFormat.GIVEN_FAMILY.name,
                            workspace.nameFormat == NameFormat.GIVEN_FAMILY,
                            EnglishStrings.ADMIN_NAME_FORMAT_GIVEN_FAMILY_LABEL,
                            EnglishStrings.ADMIN_NAME_FORMAT_GIVEN_FAMILY_DESC,
                        )
                    }
                }

                // ── Portal Layout ────────────────────────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +"Self-Service Portal" }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-portalLayout"
                            +"Layout"
                        }
                        div {
                            select {
                                this.id = "field-portalLayout"
                                name = "portalLayout"
                                classes = setOf("edit-row__field")
                                for (layout in PortalLayout.entries) {
                                    option {
                                        value = layout.name
                                        if (workspace.portalConfig.layout == layout) selected = true
                                        +when (layout) {
                                            PortalLayout.SIDEBAR -> "Sidebar"
                                            PortalLayout.CENTERED -> "Centered Tabs"
                                        }
                                    }
                                }
                            }
                            div("edit-row__hint") {
                                +"Controls the navigation style of the user self-service portal."
                            }
                        }
                    }
                }
            }

            // Its own form, so a blank secret field means "keep", not "clear".
            botCheckCard(workspace)

            // ── Danger zone (outside the settings form: forms can't nest) ──
            if (!workspace.isMaster) {
                div("ov-card") {
                    h2("ov-card__section-label ov-card__section-label--danger") {
                        +EnglishStrings.DANGER_ZONE_HEADING
                    }
                    div("danger-zone") {
                        dangerZoneCard(
                            title = EnglishStrings.WORKSPACE_DELETE_TITLE,
                            description = EnglishStrings.WORKSPACE_DELETE_DESC,
                        ) {
                            form(
                                action = "/admin/workspaces/$slug/settings/delete",
                                encType = FormEncType.applicationXWwwFormUrlEncoded,
                                method = FormMethod.post,
                                classes = "danger-zone__confirm",
                            ) {
                                id = "workspace-delete-form"
                                input(type = InputType.text, name = "confirmSlug") {
                                    this.id = "field-deleteConfirmSlug"
                                    classes = setOf("edit-row__field", "edit-row__field--mono")
                                    attributes["aria-label"] = EnglishStrings.WORKSPACE_DELETE_CONFIRM_LABEL
                                    attributes["pattern"] = escapeForHtmlPattern(slug)
                                    attributes["required"] = "required"
                                    attributes["autocomplete"] = "off"
                                    attributes["data-confirm-slug"] = slug
                                    attributes["data-confirm-target"] = "#workspace-delete-button"
                                    placeholder = slug
                                }
                                button(type = ButtonType.submit, classes = "btn btn--danger btn--sm") {
                                    this.id = "workspace-delete-button"
                                    +EnglishStrings.WORKSPACE_DELETE_BUTTON
                                }
                            }
                        }
                    }
                }
            }
                    }
}
    }

// Security policy page.
internal fun securityPolicyPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    error: String? = null,
    savedParam: String? = null,
): HTML.() -> Unit =
    {
        val slug = workspace.slug

        adminShell(
            pageTitle = "Security Policy · ${workspace.displayName}",
            activeRail = "security",
            activeAppSection = "security",
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            toastMessage = if (savedParam == "true") EnglishStrings.TOAST_SECURITY_POLICY_SAVED else null,
        ) {
            div("content-inner") {
            breadcrumb(
                "Workspaces" to "/admin",
                slug to "/admin/workspaces/$slug",
                "Security" to "/admin/workspaces/$slug/settings/security",
                "Security Policy" to null,
            )

            div("page-header") {
                div("page-header__left") {
                    div("page-header__identity") {
                        h1("page-header__title") { +"Security Policy" }
                        p("page-header__sub") {
                            +"Configure password rules and MFA requirements for ${workspace.displayName}."
                        }
                    }
                }
                div("page-header__actions") {
                    button(type = ButtonType.submit) {
                        classes = setOf("btn", "btn--primary")
                        attributes["form"] = "security-form"
                        +"Save Changes"
                    }
                }
            }
            if (error != null) {
                errorNotice(error)
            }

            // ── Form (wraps both cards) ──────────────────────────────
            form(
                action = "/admin/workspaces/$slug/settings/security",
                encType = FormEncType.applicationXWwwFormUrlEncoded,
                method = FormMethod.post,
            ) {
                id = "security-form"

                // ── Password Policy (numeric limits) ─────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +EnglishStrings.ADMIN_SECURITY_PASSWORD_POLICY_SECTION }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-passwordPolicyMinLength"
                            +"Minimum Length"
                        }
                        div {
                            input(type = InputType.number, name = "passwordPolicyMinLength") {
                                this.id = "field-passwordPolicyMinLength"
                                classes = setOf("edit-row__field", "edit-row__field--mono")
                                required = true
                                // A minimum stored below the floor before it existed still submits unchanged.
                                attributes["min"] =
                                    minOf(
                                        PASSWORD_MIN_LENGTH_RANGE.first,
                                        workspace.securityConfig.passwordMinLength,
                                    ).toString()
                                attributes["max"] = PASSWORD_MIN_LENGTH_RANGE.last.toString()
                                value = workspace.passwordPolicyMinLength.toString()
                            }
                            div("edit-row__hint") { +"Between 4 and 128 characters." }
                        }
                    }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-passwordPolicyHistoryCount"
                            +"Password History"
                        }
                        div {
                            input(type = InputType.number, name = "passwordPolicyHistoryCount") {
                                this.id = "field-passwordPolicyHistoryCount"
                                classes = setOf("edit-row__field", "edit-row__field--mono")
                                attributes["min"] = "0"
                                attributes["max"] = "24"
                                value = workspace.passwordPolicyHistoryCount.toString()
                            }
                            div("edit-row__hint") { +"Previous passwords to remember. 0 = disabled, max 24." }
                        }
                    }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-passwordPolicyMaxAgeDays"
                            +"Password Expiry"
                        }
                        div {
                            input(type = InputType.number, name = "passwordPolicyMaxAgeDays") {
                                this.id = "field-passwordPolicyMaxAgeDays"
                                classes = setOf("edit-row__field", "edit-row__field--mono")
                                attributes["min"] = "0"
                                attributes["max"] = "365"
                                value = workspace.passwordPolicyMaxAgeDays.toString()
                            }
                            div("edit-row__hint") { +"Days before forced change. 0 = never expires." }
                        }
                    }
                }

                // ── Password requirements (character-class checkboxes) ──
                div("ov-card") {
                    div("ov-card__section-label") {
                        h2("ov-card__heading") { +EnglishStrings.ADMIN_SECURITY_PASSWORD_REQUIREMENTS_SECTION }
                    }
                    label("check-row") {
                        input(type = InputType.checkBox, name = "passwordPolicyRequireSpecial") {
                            attributes["value"] = "true"
                            if (workspace.passwordPolicyRequireSpecial) checked = true
                        }
                        span("check-row__label") { +"Require special character" }
                        span("check-row__hint") { +"!@#\$%…" }
                    }
                    label("check-row") {
                        input(type = InputType.checkBox, name = "passwordPolicyRequireUppercase") {
                            attributes["value"] = "true"
                            if (workspace.passwordPolicyRequireUppercase) checked = true
                        }
                        span("check-row__label") { +"Require uppercase letter" }
                    }
                    label("check-row") {
                        input(type = InputType.checkBox, name = "passwordPolicyRequireNumber") {
                            attributes["value"] = "true"
                            if (workspace.passwordPolicyRequireNumber) checked = true
                        }
                        span("check-row__label") { +"Require at least one number" }
                    }
                    label("check-row") {
                        input(type = InputType.checkBox, name = "passwordPolicyBlacklistEnabled") {
                            attributes["value"] = "true"
                            if (workspace.passwordPolicyBlacklistEnabled) checked = true
                        }
                        span("check-row__label") { +"Block common / breached passwords" }
                    }
                }

                // ── Multi-Factor Authentication ──────────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +"Multi-Factor Authentication" }
                    div("radio-group") {
                        label("radio-row") {
                            input(type = InputType.radio, name = "mfaPolicy") {
                                value = "optional"
                                if (workspace.mfaPolicy == "optional") checked = true
                            }
                            div("radio-row__body") {
                                span("radio-row__label") { +"Optional" }
                                span("radio-row__desc") {
                                    +"Users may enroll in TOTP-based MFA but are not required to."
                                }
                            }
                        }
                        label("radio-row") {
                            input(type = InputType.radio, name = "mfaPolicy") {
                                value = "required"
                                if (workspace.mfaPolicy == "required") checked = true
                            }
                            div("radio-row__body") {
                                span("radio-row__label") { +"Required" }
                                span("radio-row__desc") {
                                    +EnglishStrings.ADMIN_SECURITY_MFA_REQUIRED_DESC
                                }
                            }
                        }
                        label("radio-row") {
                            input(type = InputType.radio, name = "mfaPolicy") {
                                value = "required_admins"
                                if (workspace.mfaPolicy == "required_admins") checked = true
                            }
                            div("radio-row__body") {
                                span("radio-row__label") { +"Required for admins only" }
                                span("radio-row__desc") {
                                    +EnglishStrings.ADMIN_SECURITY_MFA_REQUIRED_ADMINS_DESC
                                }
                            }
                        }
                    }
                }

                // ── Sign-In Identifier ───────────────────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +EnglishStrings.ADMIN_SIGNIN_IDENTIFIER_SECTION }
                    div("radio-group") {
                        loginIdentifierRow(
                            workspace.securityConfig.loginIdentifierMode,
                            LoginIdentifierMode.USERNAME,
                            EnglishStrings.ADMIN_SIGNIN_IDENTIFIER_USERNAME_LABEL,
                            EnglishStrings.ADMIN_SIGNIN_IDENTIFIER_USERNAME_DESC,
                        )
                        loginIdentifierRow(
                            workspace.securityConfig.loginIdentifierMode,
                            LoginIdentifierMode.EMAIL,
                            EnglishStrings.ADMIN_SIGNIN_IDENTIFIER_EMAIL_LABEL,
                            EnglishStrings.ADMIN_SIGNIN_IDENTIFIER_EMAIL_DESC,
                        )
                        loginIdentifierRow(
                            workspace.securityConfig.loginIdentifierMode,
                            LoginIdentifierMode.EITHER,
                            EnglishStrings.ADMIN_SIGNIN_IDENTIFIER_EITHER_LABEL,
                            EnglishStrings.ADMIN_SIGNIN_IDENTIFIER_EITHER_DESC,
                        )
                    }
                    label("check-row") {
                        input(type = InputType.checkBox, name = "usernameChangeEnabled") {
                            attributes["value"] = "true"
                            if (workspace.securityConfig.usernameChangeEnabled) checked = true
                        }
                        div("check-row__body") {
                            span("check-row__label") { +EnglishStrings.ADMIN_USERNAME_CHANGE_LABEL }
                            span("check-row__desc") { +EnglishStrings.ADMIN_USERNAME_CHANGE_DESC }
                        }
                    }
                }

                // ── Sign-In Flow ─────────────────────────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +EnglishStrings.ADMIN_SIGN_IN_FLOW_SECTION }
                    div("radio-group") {
                        signInFlowRow(
                            workspace.securityConfig.signInFlow,
                            SignInFlow.SINGLE_PAGE,
                            EnglishStrings.ADMIN_SIGN_IN_FLOW_SINGLE_PAGE_LABEL,
                            EnglishStrings.ADMIN_SIGN_IN_FLOW_SINGLE_PAGE_DESC,
                        )
                        signInFlowRow(
                            workspace.securityConfig.signInFlow,
                            SignInFlow.IDENTIFIER_FIRST,
                            EnglishStrings.ADMIN_IDENTIFIER_FIRST_LABEL,
                            EnglishStrings.ADMIN_IDENTIFIER_FIRST_DESC,
                        )
                    }
                }

                // ── Account Lockout ──────────────────────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +"Account Lockout" }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-lockoutMaxAttempts"
                            +"Max failed attempts"
                        }
                        div {
                            input(type = InputType.number, name = "lockoutMaxAttempts") {
                                this.id = "field-lockoutMaxAttempts"
                                classes = setOf("edit-row__field", "edit-row__field--mono")
                                attributes["min"] = "0"
                                attributes["max"] = "100"
                                value = workspace.securityConfig.lockoutMaxAttempts.toString()
                            }
                            div("edit-row__hint") {
                                +"Set to 0 to disable lockout. Maximum 100."
                            }
                        }
                    }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-lockoutDurationMinutes"
                            +"Lockout duration"
                        }
                        div {
                            input(type = InputType.number, name = "lockoutDurationMinutes") {
                                this.id = "field-lockoutDurationMinutes"
                                classes = setOf("edit-row__field", "edit-row__field--mono")
                                attributes["min"] = "1"
                                attributes["max"] = "1440"
                                value = workspace.securityConfig.lockoutDurationMinutes.toString()
                            }
                            div("edit-row__hint") {
                                +"Minutes before the account automatically unlocks. "
                                +"Only applies when Max failed attempts is greater than 0."
                            }
                        }
                    }
                }

                // ── Sessions ─────────────────────────────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +EnglishStrings.ADMIN_SECURITY_SESSIONS_SECTION }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-maxConcurrentSessions"
                            +EnglishStrings.ADMIN_SECURITY_SESSIONS_PER_APP_LABEL
                        }
                        div {
                            input(type = InputType.number, name = "maxConcurrentSessions") {
                                this.id = "field-maxConcurrentSessions"
                                classes = setOf("edit-row__field", "edit-row__field--mono")
                                attributes["min"] = MAX_SESSIONS_PER_APP.first.toString()
                                attributes["max"] = MAX_SESSIONS_PER_APP.last.toString()
                                placeholder = EnglishStrings.ADMIN_SECURITY_SESSIONS_NO_LIMIT
                                value = workspace.maxConcurrentSessions?.toString().orEmpty()
                            }
                            div("edit-row__hint") { +EnglishStrings.ADMIN_SECURITY_SESSIONS_PER_APP_HINT }
                        }
                    }
                }

                // ── Magic Links ──────────────────────────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +EnglishStrings.ADMIN_SECURITY_MAGIC_LINK_SECTION }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-magicLinkTokenTtlMinutes"
                            +EnglishStrings.ADMIN_SECURITY_MAGIC_LINK_TTL_LABEL
                        }
                        div {
                            input(type = InputType.number, name = "magicLinkTokenTtlMinutes") {
                                this.id = "field-magicLinkTokenTtlMinutes"
                                classes = setOf("edit-row__field", "edit-row__field--mono")
                                attributes["min"] = MAGIC_LINK_TTL_MINUTES.first.toString()
                                attributes["max"] = MAGIC_LINK_TTL_MINUTES.last.toString()
                                value = workspace.securityConfig.magicLinkTtlMinutes.toString()
                            }
                            div("edit-row__hint") { +EnglishStrings.ADMIN_SECURITY_MAGIC_LINK_TTL_HINT }
                        }
                    }
                }

                // ── Email Codes ──────────────────────────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +EnglishStrings.ADMIN_SECURITY_EMAIL_OTP_SECTION }
                    label("check-row") {
                        input(type = InputType.checkBox, name = "emailOtpSignupEnabled") {
                            attributes["value"] = "true"
                            if (workspace.securityConfig.emailOtpSignupEnabled) checked = true
                        }
                        div("check-row__body") {
                            span("check-row__label") { +EnglishStrings.ADMIN_SECURITY_EMAIL_OTP_SIGNUP_LABEL }
                            span("check-row__desc") { +EnglishStrings.ADMIN_SECURITY_EMAIL_OTP_SIGNUP_DESC }
                        }
                    }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-emailOtpLockoutThreshold"
                            +EnglishStrings.ADMIN_SECURITY_EMAIL_OTP_LOCKOUT_LABEL
                        }
                        div {
                            input(type = InputType.number, name = "emailOtpLockoutThreshold") {
                                this.id = "field-emailOtpLockoutThreshold"
                                classes = setOf("edit-row__field", "edit-row__field--mono")
                                attributes["min"] = EMAIL_OTP_LOCKOUT_THRESHOLD.first.toString()
                                attributes["max"] = EMAIL_OTP_LOCKOUT_THRESHOLD.last.toString()
                                value = workspace.securityConfig.emailOtpLockoutThreshold.toString()
                            }
                            div("edit-row__hint") { +EnglishStrings.ADMIN_SECURITY_EMAIL_OTP_LOCKOUT_HINT }
                        }
                    }
                }

                // ── Cross-Origin (CORS) ──────────────────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +"Cross-Origin (CORS)" }
                    label("check-row") {
                        input(type = InputType.checkBox, name = "corsAllowCredentials") {
                            attributes["value"] = "true"
                            if (workspace.securityConfig.corsAllowCredentials) checked = true
                        }
                        div("check-row__body") {
                            span("check-row__label") { +"Send credentials cross-origin" }
                            span("check-row__desc") {
                                +"Off by default. Enable only if your SPA sends cookies cross-origin "
                                +"to Kotauth (BFF pattern). PKCE public clients using Bearer tokens "
                                +"do not need this."
                            }
                        }
                    }
                }

                // ── Breach Detection (HIBP) ──────────────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +"Breach Detection" }
                    label("check-row") {
                        input(type = InputType.checkBox, name = "hibpCheckEnabled") {
                            attributes["value"] = "true"
                            if (workspace.securityConfig.hibpCheckEnabled) checked = true
                        }
                        div("check-row__body") {
                            span("check-row__label") { +"Block passwords found in data breaches" }
                            span("check-row__desc") {
                                +"Checks new passwords against the Have I Been Pwned breach corpus "
                                +"using k-Anonymity (only the first 5 chars of the SHA-1 hash leave "
                                +"the server). Fails open if HIBP is unreachable, so registrations "
                                +"will not be blocked by outages."
                            }
                        }
                    }
                }

            }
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
            activeRail = "settings",
            activeAppSection = "branding",
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = workspace.slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            toastMessage = if (saved) EnglishStrings.TOAST_BRANDING_SAVED else null,
        ) {
            div("content-inner content-inner--wide") {
            val t = workspace.theme
            val slug = workspace.slug

            breadcrumb(
                "Workspaces" to "/admin",
                slug to "/admin/workspaces/$slug",
                "Settings" to "/admin/workspaces/$slug/settings",
                "Branding" to null,
            )

            div("page-header") {
                div("page-header__left") {
                    div("page-header__identity") {
                        h1("page-header__title") { +"Branding" }
                        p("page-header__sub") {
                            +"Customize the appearance of ${workspace.displayName}'s auth pages and email identity."
                        }
                    }
                }
                div("page-header__actions") {
                    button(type = ButtonType.submit) {
                        classes = setOf("btn", "btn--primary")
                        attributes["form"] = "branding-form"
                        +"Save Changes"
                    }
                }
            }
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

                div("branding-layout") {

                    // ══════════════════════════════════════════════
                    //  LEFT COLUMN — form sections
                    // ══════════════════════════════════════════════
                    div("branding-form") {

                        details("ov-card ov-card--collapsible") {
                            attributes["open"] = ""
                            summary("ov-card__section-label") { +EnglishStrings.BRAND_IDENTITY_HEADING }
                            div("edit-col") {
                                label("edit-row__label") {
                                    htmlFor = "field-logo"
                                    +"Logo URL"
                                }
                                div {
                                    input(type = InputType.url, name = "themeLogoUrl") {
                                        classes = setOf("edit-row__field")
                                        id = "field-logo"
                                        placeholder = "https://cdn.example.com/logo.png"
                                        value = t.logoUrl ?: ""
                                        attributes["data-logo-preview"] = ""
                                    }
                                    div("edit-row__hint") {
                                        +"Shown above the login card. Recommended max 180×48px."
                                    }
                                }
                            }
                            div("edit-col") {
                                label("edit-row__label") {
                                    htmlFor = "field-favicon"
                                    +"Favicon URL"
                                }
                                div {
                                    input(type = InputType.url, name = "themeFaviconUrl") {
                                        classes = setOf("edit-row__field")
                                        id = "field-favicon"
                                        placeholder = "https://cdn.example.com/favicon.ico"
                                        value = t.faviconUrl ?: ""
                                    }
                                    div("edit-row__hint") {
                                        +"Browser tab icon. Recommended 32×32px .ico or .png."
                                    }
                                }
                            }
                            div("edit-col") {
                                span("edit-row__label") { +"Accent Color" }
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
                                span("edit-row__label") { +"Theme Preset" }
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
                                    colorField("Accent Hover", "accent-hover", "themeAccentHover", t.accentHoverColor)
                                    colorField("Accent Text", "accent-fg", "themeAccentForeground", t.accentForeground)
                                    colorField("Page Background", "page-bg", "themeBgDeep", t.bgDeep)
                                    colorField("Surface", "surface", "themeSurface", t.surface)
                                    colorField("Input Background", "input-bg", "themeBgInput", t.bgInput)
                                    colorField("Border", "border", "themeBorderColor", t.borderColor)
                                    colorField("Text Primary", "text", "themeTextPrimary", t.textPrimary)
                                    colorField("Text Muted", "muted", "themeTextMuted", t.textMuted)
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
                                    +"Font Family"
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
                                    +"Border Radius"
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
                            label("check-row") {
                                input(type = InputType.checkBox, name = "themeShowSignInApp") {
                                    attributes["value"] = "true"
                                    if (t.showSignInApp) checked = true
                                }
                                span("check-row__label") { +EnglishStrings.BRANDING_SHOW_SIGN_IN_APP }
                                span("check-row__hint") { +EnglishStrings.BRANDING_SHOW_SIGN_IN_APP_HINT }
                            }
                            div("edit-col") {
                                label("edit-row__label") {
                                    htmlFor = "field-login-tagline"
                                    +EnglishStrings.BRANDING_LOGIN_TAGLINE_FIELD
                                }
                                div {
                                    input(type = InputType.text, name = "themeLoginTagline") {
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
                                label("edit-row__label") {
                                    htmlFor = "field-login-bg"
                                    +EnglishStrings.BRANDING_LOGIN_BG_FIELD
                                }
                                div {
                                    input(type = InputType.url, name = "themeLoginBackgroundUrl") {
                                        classes = setOf("edit-row__field")
                                        id = "field-login-bg"
                                        value = t.loginBackgroundUrl ?: ""
                                        placeholder = "https://cdn.example.com/hero.jpg"
                                    }
                                    div("edit-row__hint") { +EnglishStrings.BRANDING_LOGIN_BG_HINT }
                                }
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

private fun FlowContent.radioRow(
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

// ── Sign-in identifier row helper ────────────────────────────────────────
// One radio row in the Sign-In Identifier ov-card, mirroring the MFA policy radio group.
private fun FlowContent.signInFlowRow(
    current: SignInFlow,
    flow: SignInFlow,
    label: String,
    description: String,
) {
    label("radio-row") {
        input(type = InputType.radio, name = "signInFlow") {
            value = flow.name
            if (current == flow) checked = true
        }
        div("radio-row__body") {
            span("radio-row__label") { +label }
            span("radio-row__desc") { +description }
        }
    }
}

private fun FlowContent.loginIdentifierRow(
    current: LoginIdentifierMode,
    mode: LoginIdentifierMode,
    label: String,
    description: String,
) {
    label("radio-row") {
        input(type = InputType.radio, name = "loginIdentifierMode") {
            value = mode.name
            if (current == mode) checked = true
        }
        div("radio-row__body") {
            span("radio-row__label") { +label }
            span("radio-row__desc") { +description }
        }
    }
}

