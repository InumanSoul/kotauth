package com.kauth.adapter.web.admin

import com.kauth.domain.util.SecureTokens
import com.kauth.adapter.web.generatePkceVerifier
import com.kauth.adapter.web.generatePkceChallenge
import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.ResourceServer
import com.kauth.domain.model.Role
import com.kauth.domain.model.Tenant
import com.kauth.domain.service.ConsentService
import kotlinx.html.*

/**
 * Holds create-application form values for prefill after a failed submission.
 */
data class ApplicationPrefill(
    val clientId: String = "",
    val name: String = "",
    val description: String = "",
    val accessType: String = "public",
    val redirectUris: String = "", // newline-separated URIs
    val grantTypes: Set<GrantType> = setOf(GrantType.AUTHORIZATION_CODE, GrantType.REFRESH_TOKEN),
    val audience: String = "",
    val consentRequired: Boolean = true,
)

private fun DIV.consentCheckRow(
    formId: String,
    checked: Boolean,
) {
    label("check-row") {
        input(type = InputType.checkBox, name = "consentRequired") {
            attributes["form"] = formId
            attributes["value"] = "true"
            if (checked) this.checked = true
        }
        div("check-row__body") {
            span("check-row__label") { +EnglishStrings.APPLICATION_CONSENT_LABEL }
            span("check-row__desc") { +EnglishStrings.APPLICATION_CONSENT_DESC }
        }
    }
}

private fun grantTypeHint(grant: GrantType): String =
    when (grant) {
        GrantType.AUTHORIZATION_CODE -> EnglishStrings.GRANT_AUTHORIZATION_CODE_HINT
        GrantType.CLIENT_CREDENTIALS -> EnglishStrings.GRANT_CLIENT_CREDENTIALS_HINT
        GrantType.REFRESH_TOKEN -> EnglishStrings.GRANT_REFRESH_TOKEN_HINT
    }

// Grant-type checkbox group shared by the create and edit forms. All grants are selectable
// regardless of access type — the client_credentials + confidential constraint is stated in
// its hint and enforced server-side, since disabling the checkbox would block picking
// "Confidential" and "client_credentials" together in a single submit.
private fun DIV.grantTypeCheckboxes(
    formId: String,
    selected: Set<GrantType>,
) {
    div("edit-row") {
        span("edit-row__label") { +EnglishStrings.GRANT_TYPES_LABEL }
        div {
            GrantType.entries.forEach { grant ->
                label("check-row") {
                    input(type = InputType.checkBox, name = "grantTypes") {
                        attributes["form"] = formId
                        attributes["value"] = grant.value
                        if (grant in selected) checked = true
                    }
                    div("check-row__body") {
                        span("check-row__label") { +grant.label }
                        span("check-row__desc") { +grantTypeHint(grant) }
                    }
                }
            }
            div("edit-row__hint") { +EnglishStrings.GRANT_TYPES_HINT }
        }
    }
}

internal fun applicationDetailPageImpl(
    workspace: Tenant,
    application: Application,
    allWorkspaces: List<WorkspaceStub>,
    allApps: List<Application>,
    loggedInAs: String,
    newSecret: String? = null,
    defaultRoles: List<Role> = emptyList(),
    // Tenant-scoped + this app's client-scoped roles, minus those already set.
    availableDefaultRoles: List<Role> = emptyList(),
    // Null when the resource-server feature is disabled — the card is omitted rather than
    // linking to a route that doesn't exist.
    authorizedApis: List<ResourceServer>? = null,
): HTML.() -> Unit =
    {
        val appPairs = allApps.map { it.clientId to it.name }
        val interactive = GrantType.AUTHORIZATION_CODE in application.grantTypes
        adminShell(
            pageTitle = "${application.name} · ${workspace.displayName}",
            activeRail = "apps",
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = workspace.slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            apps = appPairs,
            activeAppSlug = application.clientId,
            activeAppSection = "overview",
            loggedInAs = loggedInAs,
        ) {
            div("content-inner") {
            breadcrumb(
                "Workspaces" to "/admin",
                workspace.slug to "/admin/workspaces/${workspace.slug}",
                application.clientId to null,
            )

            // ── Page header ──────────────────────────────────────────
            div("page-header") {
                div("page-header__left") {
                    div("page-header__identity") {
                        div("page-header__title-row") {
                            h1("page-header__title") { +application.name }
                            if (application.enabled) {
                                span("badge badge--active") {
                                    span("badge__dot") {}
                                    +"Active"
                                }
                            } else {
                                span("badge badge--inactive") {
                                    span("badge__dot") {}
                                    +"Disabled"
                                }
                            }
                        }
                        div("page-header__meta") {
                            span("badge badge--id") { +application.clientId }
                            accessTypeLabel(application.accessType)
                        }
                    }
                }
                div("page-header__actions") {
                    loginPreviewUrl(workspace.slug, application)?.let { ghostLinkExternal(it, "Open Login") }
                    primaryLink(
                        "/admin/workspaces/${workspace.slug}/applications/${application.clientId}/edit",
                        "Edit Application",
                    )
                }
            }

            // ── New secret banner (shown once after regeneration) ────
            if (newSecret != null) {
                notice(modifier = "notice--success", iconName = "check-circle") {
                    p {
                        +"New client secret. "
                        +EnglishStrings.SECRET_SHOWN_ONCE
                    }
                    div("copy-field") {
                        span("copy-field__value") { +newSecret }
                        button(type = ButtonType.button) {
                            classes = setOf("copy-field__btn")
                            attributes["data-copy"] = newSecret
                            title = "Copy"
                            inlineSvgIcon("copy", "Copy")
                        }
                    }
                }
            }

            // ── Overview ────────────────────────────────────────────
            div("ov-card") {
                h2("ov-card__section-label") { +"Overview" }
                ovRowMono("Client ID", application.clientId, copyable = true)
                ovRowText("Name", application.name)
                if (application.description.isNullOrBlank()) {
                    ovRowMuted("Description", "No description")
                } else {
                    ovRowMuted("Description", application.description)
                }
                ovRow("Access Type") {
                    accessTypeLabel(application.accessType)
                }
                ovRow(EnglishStrings.GRANT_TYPES_LABEL) {
                    if (application.grantTypes.isEmpty()) {
                        span("ov-card__value--muted") { +"None" }
                    } else {
                        div("badge-row") {
                            application.grantTypes.forEach { grant ->
                                span("badge badge--muted") { +grant.label }
                            }
                        }
                    }
                }
                if (!interactive) {
                    ovRowMuted(EnglishStrings.APP_SIGN_IN_LABEL, EnglishStrings.APP_NO_INTERACTIVE_SIGN_IN)
                }
                if (GrantType.AUTHORIZATION_CODE in application.grantTypes &&
                    !ConsentService.isBuiltIn(application.clientId)
                ) {
                    ovRowText(
                        EnglishStrings.APPLICATION_CONSENT_ROW,
                        if (application.consentRequired) {
                            EnglishStrings.APPLICATION_CONSENT_ON
                        } else {
                            EnglishStrings.APPLICATION_CONSENT_OFF
                        },
                    )
                }
                ovRow("Workspace") {
                    a(
                        href = "/admin/workspaces/${workspace.slug}",
                        classes = "badge badge--id",
                    ) { +workspace.slug }
                }
                val lifetime = application.tokenExpiryOverride
                if (lifetime != null) {
                    ovRowText(
                        EnglishStrings.APP_TOKEN_LIFETIME_LABEL,
                        "$lifetime ${EnglishStrings.APP_TOKEN_LIFETIME_OVERRIDE_SUFFIX}",
                    )
                }
                ovRowInherited(
                    if (lifetime != null) EnglishStrings.APP_INHERITED_WITHOUT_TTL else EnglishStrings.APP_INHERITED_ALL,
                    "/admin/workspaces/${workspace.slug}/settings",
                )
            }

            if (interactive) {
                // ── Redirect URIs ──────────────────────────────────────
                div("ov-card") {
                    div("ov-card__section-label") {
                        h2("ov-card__heading") { +"Redirect URIs" }
                        a(
                            href = "/admin/workspaces/${workspace.slug}/applications/${application.clientId}/edit",
                            classes = "btn btn--ghost btn--sm",
                        ) { +"+ Add Redirect URI" }
                    }
                    if (application.redirectUris.isEmpty()) {
                        emptyState(
                            iconName = "redirect",
                            title = "No redirect URIs configured",
                            description = "Login callbacks will be blocked until at least one allowed URI is registered.",
                        ) {
                            a(
                                href = "/admin/workspaces/${workspace.slug}/applications/${application.clientId}/edit",
                                classes = "empty-state__cta",
                            ) { +"+ Add Redirect URI" }
                        }
                    } else {
                        application.redirectUris.forEach { uri ->
                            div("ov-card__row") {
                                span("ov-card__value ov-card__value--mono") { +uri }
                            }
                        }
                    }
                }
            }

            // ── Authorized APIs ──────────────────────────────────────
            if (authorizedApis != null) {
                val authorizedApisHref =
                    "/admin/workspaces/${workspace.slug}/applications/" +
                        "${application.clientId}/authorized-apis"
                div("ov-card") {
                    div("ov-card__section-label") {
                        h2("ov-card__heading") { +EnglishStrings.AUTHORIZED_APIS_CARD_TITLE }
                        a(
                            href = authorizedApisHref,
                            classes = "btn btn--ghost btn--sm",
                        ) { +EnglishStrings.AUTHORIZED_APIS_CARD_ACTION }
                    }
                    if (authorizedApis.isEmpty()) {
                        emptyState(
                            iconName = "code",
                            title = EnglishStrings.AUTHORIZED_APIS_CARD_EMPTY_TITLE,
                            description = EnglishStrings.AUTHORIZED_APIS_CARD_EMPTY,
                        ) {
                            a(
                                href = authorizedApisHref,
                                classes = "empty-state__cta",
                            ) { +EnglishStrings.AUTHORIZED_APIS_CARD_ACTION }
                        }
                    } else {
                        authorizedApis.forEach { rs ->
                            div("ov-card__row") {
                                span("ov-card__value") { +rs.name }
                                span("ov-card__value ov-card__value--mono") { +rs.identifier }
                            }
                        }
                    }
                }
            }

            if (interactive) {
                // ── Launcher ───────────────────────────────────────────
                div("ov-card") {
                    div("ov-card__section-label") {
                        h2("ov-card__heading") { +"Launcher" }
                        a(
                            href = "/admin/workspaces/${workspace.slug}/applications/${application.clientId}/edit",
                            classes = "btn btn--ghost btn--sm",
                        ) { +"Configure" }
                    }
                    if (application.launcherUrl.isNullOrBlank()) {
                        emptyState(
                            iconName = "redirect",
                            title = "Not in the launcher",
                            description = "Set a launcher URL to surface this app in the workspace launcher.",
                        ) {
                            a(
                                href = "/admin/workspaces/${workspace.slug}/applications/${application.clientId}/edit",
                                classes = "empty-state__cta",
                            ) { +"+ Set launcher URL" }
                        }
                    } else {
                        ovRowMono("Launcher URL", application.launcherUrl, copyable = true)
                        if (!application.iconUrl.isNullOrBlank()) {
                            ovRowMono("Icon URL", application.iconUrl, copyable = true)
                        } else {
                            ovRowMuted("Icon URL", "Using letter fallback")
                        }
                        ovRow("Visibility") {
                            if (application.launcherVisible) {
                                span("badge badge--active") {
                                    span("badge__dot") {}
                                    +"Visible"
                                }
                            } else {
                                span("badge badge--inactive") {
                                    span("badge__dot") {}
                                    +"Hidden"
                                }
                            }
                        }
                        ovRowText("Display order", application.launcherDisplayOrder.toString())
                    }
                }

                // ── Registration Defaults ──────────────────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +"Registration Defaults" }
                    if (defaultRoles.isEmpty()) {
                        p("edit-row__hint") {
                            style = "padding:8px 16px 12px;"
                            +"No default roles configured. Roles added here are granted "
                            +"automatically to users who self-register through this app."
                        }
                    } else {
                        p("edit-row__hint") {
                            style = "padding:0 16px 4px;"
                            +"Roles granted automatically to users who self-register through this "
                            +"application. Does not affect users created by an admin."
                        }
                        table("data-table") {
                            thead {
                                tr {
                                    th { +"Role" }
                                    th { style = "width:80px;" }
                                }
                            }
                            tbody {
                                defaultRoles.forEach { role ->
                                    tr {
                                        td { span("data-table__name") { +role.name } }
                                        td {
                                            form(
                                                action =
                                                    "/admin/workspaces/${workspace.slug}/applications/" +
                                                        "${application.clientId}/default-roles/remove",
                                                method = FormMethod.post,
                                            ) {
                                                input(type = InputType.hidden, name = "roleId") {
                                                    value = role.id?.value.toString()
                                                }
                                                button(type = ButtonType.submit) {
                                                    classes = setOf("btn", "btn--ghost", "btn--sm")
                                                    +"Remove"
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (availableDefaultRoles.isNotEmpty()) {
                        div("edit-actions") {
                            form(
                                action =
                                    "/admin/workspaces/${workspace.slug}/applications/" +
                                        "${application.clientId}/default-roles",
                                method = FormMethod.post,
                            ) {
                                style = "display:flex; align-items:center; gap:8px;"
                                select {
                                    classes = setOf("edit-row__field", "edit-row__field--select")
                                    name = "roleId"
                                    required = true
                                    attributes["aria-label"] = EnglishStrings.APP_DEFAULT_ROLE_SELECT_LABEL
                                    option {
                                        value = ""
                                        disabled = true
                                        selected = true
                                        +EnglishStrings.APP_DEFAULT_ROLE_PLACEHOLDER
                                    }
                                    availableDefaultRoles.forEach { role ->
                                        option {
                                            value = role.id?.value.toString()
                                            +role.name
                                        }
                                    }
                                }
                                button(type = ButtonType.submit) {
                                    classes = setOf("btn", "btn--ghost")
                                    +"Add Role"
                                }
                            }
                        }
                    }
                }
            }

            // ── Danger zone ──────────────────────────────────────────
            div("ov-card") {
                h2("ov-card__section-label ov-card__section-label--danger") { +EnglishStrings.DANGER_ZONE_HEADING }
                div("danger-zone") {
                    dangerZoneCard(
                        title =
                            if (application.enabled) {
                                "Disable this application"
                            } else {
                                "Enable this application"
                            },
                        description =
                            if (application.enabled) {
                                "All login attempts will be rejected. This can be reversed at any time."
                            } else {
                                "Login attempts are being rejected. Enabling accepts them again."
                            },
                    ) {
                        postButton(
                            action = "/admin/workspaces/${workspace.slug}/applications/${application.clientId}/toggle",
                            label = if (application.enabled) "Disable" else "Enable",
                            btnClass = "btn btn--danger btn--sm",
                        )
                    }
                    if (application.accessType == AccessType.CONFIDENTIAL) {
                        dangerZoneCard(
                            title = "Regenerate client secret",
                            description =
                                "The current secret will be invalidated immediately. All " +
                                    "integrations using it will break.",
                            warning = true,
                        ) {
                            postButton(
                                action =
                                    "/admin/workspaces/${workspace.slug}/applications/" +
                                        "${application.clientId}/regenerate-secret",
                                label = "Regenerate",
                                btnClass = "btn btn--warning btn--sm",
                            )
                        }
                    }
                }
            }
                    }
}
    }

// Create application form.
internal fun createApplicationPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    error: String? = null,
    prefill: ApplicationPrefill = ApplicationPrefill(),
): HTML.() -> Unit =
    {
        adminShell(
            pageTitle = "Create Application · ${workspace.displayName}",
            activeRail = "apps",
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = workspace.slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            showSidebar = false,
        ) {
            div("content-inner") {
            breadcrumb(
                "Workspaces" to "/admin",
                workspace.slug to "/admin/workspaces/${workspace.slug}",
                "Create Application" to null,
            )

            // ── Page header with external submit ───────────────────
            div("page-header") {
                div("page-header__left") {
                    div("page-header__identity") {
                        h1("page-header__title") { +"Create Application" }
                        p("page-header__sub") {
                            +"Register a new OAuth2 / OIDC application in the "
                            strong { +workspace.displayName }
                            +" workspace."
                        }
                    }
                }
                div("page-header__actions") {
                    a("/admin/workspaces/${workspace.slug}", classes = "btn btn--ghost") { +"Cancel" }
                    button(type = ButtonType.submit, classes = "btn btn--primary") {
                        attributes["form"] = "create-app-form"
                        +"Create Application"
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
                    action = "/admin/workspaces/${workspace.slug}/applications",
                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                    method = FormMethod.post,
                ) {
                    id = "create-app-form"

                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "clientId"
                            +"Client ID"
                        }
                        div {
                            input(type = InputType.text, name = "clientId") {
                                classes = setOf("edit-row__field", "edit-row__field--mono")
                                this.id = "clientId"
                                placeholder = "my-frontend"
                                required = true
                                value = prefill.clientId
                                attributes["pattern"] = "[a-z0-9-]+"
                            }
                            div("edit-row__hint") {
                                +"Unique identifier, e.g. my-frontend. Immutable after creation."
                            }
                        }
                    }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "name"
                            +"Name"
                        }
                        input(type = InputType.text, name = "name") {
                            classes = setOf("edit-row__field")
                            this.id = "name"
                            placeholder = "My Frontend App"
                            required = true
                            value = prefill.name
                        }
                    }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "description"
                            +"Description"
                        }
                        div {
                            input(type = InputType.text, name = "description") {
                                classes = setOf("edit-row__field")
                                this.id = "description"
                                placeholder = "Short description of this application"
                                value = prefill.description
                            }
                            div("edit-row__hint") { +"Optional." }
                        }
                    }
                }
            }

            // ── Access card ────────────────────────────────────────
            div("ov-card") {
                h2("ov-card__section-label") { +"Access" }
                div("edit-row") {
                    label("edit-row__label") {
                        htmlFor = "accessType"
                        +"Access Type"
                    }
                    select {
                        attributes["form"] = "create-app-form"
                        name = "accessType"
                        id = "accessType"
                        classes = setOf("edit-row__field")
                        option {
                            value = "public"
                            selected = (prefill.accessType == "public")
                            +"Public (browser, SPA or mobile app, no secret)"
                        }
                        option {
                            value = "confidential"
                            selected = (prefill.accessType == "confidential")
                            +"Confidential (server-side app with a secret)"
                        }
                        option {
                            value = "bearer_only"
                            selected = (prefill.accessType == "bearer_only")
                            +"Bearer only (resource server, validates tokens only)"
                        }
                    }
                }
                div("edit-row") {
                    label("edit-row__label") {
                        htmlFor = "redirectUris"
                        +"Redirect URIs"
                    }
                    div {
                        textArea {
                            attributes["form"] = "create-app-form"
                            name = "redirectUris"
                            id = "redirectUris"
                            rows = "4"
                            classes = setOf("edit-row__field")
                            attributes["placeholder"] =
                                "https://app.example.com/callback\nhttps://localhost:3000/callback"
                            +prefill.redirectUris
                        }
                        div("edit-row__hint") {
                            +"One URI per line. Their origins are automatically CORS-allowed "
                            +"for SPAs in this workspace."
                        }
                    }
                }
                grantTypeCheckboxes(
                    formId = "create-app-form",
                    selected = prefill.grantTypes,
                )
                consentCheckRow(formId = "create-app-form", checked = prefill.consentRequired)
                div("edit-row") {
                    label("edit-row__label") {
                        htmlFor = "audience"
                        +EnglishStrings.APPLICATION_AUDIENCE_LABEL
                    }
                    div {
                        input(type = InputType.text, name = "audience") {
                            attributes["form"] = "create-app-form"
                            classes = setOf("edit-row__field", "edit-row__field--mono")
                            this.id = "audience"
                            placeholder = EnglishStrings.APPLICATION_AUDIENCE_PLACEHOLDER
                            value = prefill.audience
                        }
                        div("edit-row__hint") {
                            +EnglishStrings.APPLICATION_AUDIENCE_HINT_PREFIX
                            code { +EnglishStrings.APPLICATION_AUDIENCE_HINT_CLAIM }
                            +EnglishStrings.APPLICATION_AUDIENCE_HINT_SUFFIX
                        }
                    }
                }
            }
                    }
}
    }

// Edit application form.
internal fun editApplicationPageImpl(
    workspace: Tenant,
    application: Application,
    allWorkspaces: List<WorkspaceStub>,
    allApps: List<Application>,
    loggedInAs: String,
    error: String? = null,
): HTML.() -> Unit =
    {
        val appPairs = allApps.map { it.clientId to it.name }
        adminShell(
            pageTitle = "Edit ${application.name}",
            activeRail = "apps",
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = workspace.slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            apps = appPairs,
            activeAppSlug = application.clientId,
            activeAppSection = "overview",
            loggedInAs = loggedInAs,
        ) {
            div("content-inner") {
            breadcrumb(
                "Workspaces" to "/admin",
                workspace.slug to "/admin/workspaces/${workspace.slug}",
                application.clientId to
                    "/admin/workspaces/${workspace.slug}/applications/${application.clientId}",
                "Edit Application" to null,
            )

            // ── Page header with external submit ───────────────────
            div("page-header") {
                div("page-header__left") {
                    div("page-header__identity") {
                        h1("page-header__title") { +"Edit Application" }
                        p("page-header__sub") { +"Update settings for ${application.name}." }
                    }
                }
                div("page-header__actions") {
                    a(
                        "/admin/workspaces/${workspace.slug}/applications/${application.clientId}",
                        classes = "btn btn--ghost",
                    ) { +"Cancel" }
                    button(type = ButtonType.submit, classes = "btn btn--primary") {
                        attributes["form"] = "edit-app-form"
                        +"Save Changes"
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
                    action = "/admin/workspaces/${workspace.slug}/applications/${application.clientId}/edit",
                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                    method = FormMethod.post,
                ) {
                    id = "edit-app-form"

                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "clientId"
                            +"Client ID"
                        }
                        div {
                            input(type = InputType.text) {
                                classes = setOf("edit-row__field", "edit-row__field--mono")
                                this.id = "clientId"
                                disabled = true
                                value = application.clientId
                            }
                            div("edit-row__hint") {
                                +"Client ID is immutable, because it may appear in issued tokens."
                            }
                        }
                    }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "name"
                            +"Name"
                        }
                        input(type = InputType.text, name = "name") {
                            classes = setOf("edit-row__field")
                            this.id = "name"
                            required = true
                            value = application.name
                        }
                    }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "description"
                            +"Description"
                        }
                        div {
                            input(type = InputType.text, name = "description") {
                                classes = setOf("edit-row__field")
                                this.id = "description"
                                placeholder = "Short description of this application"
                                value = application.description ?: ""
                            }
                            div("edit-row__hint") { +"Optional." }
                        }
                    }
                }
            }

            // ── Access card ────────────────────────────────────────
            div("ov-card") {
                h2("ov-card__section-label") { +"Access" }
                div("edit-row") {
                    label("edit-row__label") {
                        htmlFor = "accessType"
                        +"Access Type"
                    }
                    select {
                        attributes["form"] = "edit-app-form"
                        name = "accessType"
                        id = "accessType"
                        classes = setOf("edit-row__field")
                        option {
                            value = "public"
                            selected = (application.accessType == AccessType.PUBLIC)
                            +"Public (browser, SPA or mobile app, no secret)"
                        }
                        option {
                            value = "confidential"
                            selected = (application.accessType == AccessType.CONFIDENTIAL)
                            +"Confidential (server-side app with a secret)"
                        }
                        option {
                            value = "bearer_only"
                            selected = (application.accessType == AccessType.BEARER_ONLY)
                            +"Bearer only (resource server, validates tokens only)"
                        }
                    }
                }
                div("edit-row") {
                    label("edit-row__label") {
                        htmlFor = "redirectUris"
                        +"Redirect URIs"
                    }
                    div {
                        textArea {
                            attributes["form"] = "edit-app-form"
                            name = "redirectUris"
                            id = "redirectUris"
                            rows = "4"
                            classes = setOf("edit-row__field")
                            attributes["placeholder"] =
                                "https://app.example.com/callback\nhttps://localhost:3000/callback"
                            +application.redirectUris.joinToString("\n")
                        }
                        div("edit-row__hint") {
                            +"One URI per line. Their origins are automatically CORS-allowed "
                            +"for SPAs in this workspace."
                        }
                    }
                }
                grantTypeCheckboxes(
                    formId = "edit-app-form",
                    selected = application.grantTypes,
                )
                if (!ConsentService.isBuiltIn(application.clientId)) {
                    consentCheckRow(formId = "edit-app-form", checked = application.consentRequired)
                }
                div("edit-row") {
                    label("edit-row__label") {
                        htmlFor = "audience"
                        +EnglishStrings.APPLICATION_AUDIENCE_LABEL
                    }
                    div {
                        input(type = InputType.text, name = "audience") {
                            attributes["form"] = "edit-app-form"
                            classes = setOf("edit-row__field", "edit-row__field--mono")
                            this.id = "audience"
                            placeholder = EnglishStrings.APPLICATION_AUDIENCE_PLACEHOLDER
                            value = application.audience ?: ""
                        }
                        div("edit-row__hint") {
                            +EnglishStrings.APPLICATION_AUDIENCE_HINT_PREFIX
                            code { +EnglishStrings.APPLICATION_AUDIENCE_HINT_CLAIM }
                            +EnglishStrings.APPLICATION_AUDIENCE_HINT_SUFFIX
                        }
                    }
                }
                div("edit-row") {
                    label("edit-row__label") {
                        htmlFor = "tokenExpiryOverride"
                        +EnglishStrings.APPLICATION_TOKEN_EXPIRY_LABEL
                    }
                    div {
                        input(type = InputType.number, name = "tokenExpiryOverride") {
                            attributes["form"] = "edit-app-form"
                            classes = setOf("edit-row__field")
                            this.id = "tokenExpiryOverride"
                            attributes["min"] = "60"
                            attributes["max"] = "86400"
                            placeholder = workspace.tokenExpirySeconds.toString()
                            value = application.tokenExpiryOverride?.toString() ?: ""
                        }
                        div("edit-row__hint") {
                            +EnglishStrings.APPLICATION_TOKEN_EXPIRY_HINT_PREFIX
                            +workspace.tokenExpirySeconds.toString()
                            +EnglishStrings.APPLICATION_TOKEN_EXPIRY_HINT_SUFFIX
                        }
                    }
                }
            }

            // ── Launcher card ──────────────────────────────────────
            div("ov-card") {
                h2("ov-card__section-label") { +"Launcher" }
                div("edit-row") {
                    label("edit-row__label") {
                        htmlFor = "launcherUrl"
                        +"Launcher URL"
                    }
                    div {
                        input(type = InputType.url, name = "launcherUrl") {
                            attributes["form"] = "edit-app-form"
                            classes = setOf("edit-row__field")
                            this.id = "launcherUrl"
                            placeholder = "https://app.example.com/"
                            value = application.launcherUrl ?: ""
                        }
                        div("edit-row__hint") {
                            +"Public URL the launcher tile navigates to. Leave blank to omit "
                            +"this app from the workspace launcher. Origin must match one of the "
                            +"redirect URIs above."
                        }
                    }
                }
                div("edit-row") {
                    label("edit-row__label") {
                        htmlFor = "iconUrl"
                        +"Icon URL"
                    }
                    div {
                        input(type = InputType.url, name = "iconUrl") {
                            attributes["form"] = "edit-app-form"
                            classes = setOf("edit-row__field")
                            this.id = "iconUrl"
                            placeholder = "https://cdn.example.com/icon.svg"
                            value = application.iconUrl ?: ""
                        }
                        div("edit-row__hint") {
                            +"Optional. May be served from a different origin (e.g. CDN). "
                            +"Falls back to the first letter of the app name when blank or unreachable."
                        }
                    }
                }
                label("check-row") {
                    input(type = InputType.checkBox, name = "launcherVisible") {
                        attributes["form"] = "edit-app-form"
                        if (application.launcherVisible) checked = true
                        attributes["value"] = "true"
                    }
                    div("check-row__body") {
                        span("check-row__label") { +"Show in launcher" }
                        span("check-row__desc") {
                            +"Hide this app from the launcher without unsetting the URL above."
                        }
                    }
                }
                div("edit-row") {
                    label("edit-row__label") {
                        htmlFor = "launcherDisplayOrder"
                        +"Display order"
                    }
                    div {
                        input(type = InputType.number, name = "launcherDisplayOrder") {
                            attributes["form"] = "edit-app-form"
                            classes = setOf("edit-row__field")
                            this.id = "launcherDisplayOrder"
                            attributes["min"] = "0"
                            attributes["max"] = "9999"
                            value = application.launcherDisplayOrder.toString()
                        }
                        div("edit-row__hint") {
                            +"Lower numbers appear first. Ties are broken alphabetically by name."
                        }
                    }
                }
            }

            // ── Sign-in page card ──────────────────────────────────
            div("ov-card") {
                h2("ov-card__section-label") { +"Sign-in page" }
                div("edit-row") {
                    label("edit-row__label") {
                        htmlFor = "loginTagline"
                        +"Tagline"
                    }
                    div {
                        input(type = InputType.text, name = "loginTagline") {
                            attributes["form"] = "edit-app-form"
                            classes = setOf("edit-row__field")
                            this.id = "loginTagline"
                            maxLength = "200"
                            placeholder = "Invoicing for small businesses"
                            value = application.loginTagline ?: ""
                        }
                        div("edit-row__hint") {
                            +"Shown on the left panel of the split sign-in layout while someone signs in "
                            +"to this application. Blank uses the workspace's tagline."
                        }
                    }
                }
                div("edit-row") {
                    label("edit-row__label") {
                        htmlFor = "brandColor"
                        +"Brand colour"
                    }
                    div {
                        input(type = InputType.text, name = "brandColor") {
                            attributes["form"] = "edit-app-form"
                            classes = setOf("edit-row__field", "edit-row__field--mono")
                            this.id = "brandColor"
                            maxLength = "9"
                            attributes["pattern"] = "#([0-9a-fA-F]{3,4}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})"
                            placeholder = "#1FBCFF"
                            value = application.brandColor ?: ""
                        }
                        div("edit-row__hint") {
                            +"Hex colour for the split layout's panel and this application's icon. "
                            +"Buttons keep the workspace accent. Blank uses the workspace colours."
                        }
                    }
                }
                div("edit-row__hint") {
                    +"The sign-in pages also show this application's name and the icon set under Launcher."
                }
            }
                    }
}
    }

/**
 * The hosted login as this application's users reach it: a complete authorization request to its
 * first redirect URI, with `prompt=login` so an open session still shows the page. The PKCE
 * verifier is thrown away, so the code a sign-in returns can't be exchanged. Null when the
 * application can't start a sign-in.
 */
internal fun loginPreviewUrl(
    workspaceSlug: String,
    application: Application,
): String? {
    if (GrantType.AUTHORIZATION_CODE !in application.grantTypes || !application.enabled) return null
    val redirectUri = application.redirectUris.firstOrNull() ?: return null
    fun enc(value: String) = java.net.URLEncoder.encode(value, Charsets.UTF_8)
    return buildString {
        append("/t/").append(workspaceSlug).append("/authorize")
        append("?response_type=code")
        append("&client_id=").append(enc(application.clientId))
        append("&redirect_uri=").append(enc(redirectUri))
        append("&scope=openid")
        append("&state=").append(SecureTokens.randomBase64Url(16))
        append("&code_challenge=").append(generatePkceChallenge(generatePkceVerifier()))
        append("&code_challenge_method=S256")
        append("&prompt=login")
    }
}
