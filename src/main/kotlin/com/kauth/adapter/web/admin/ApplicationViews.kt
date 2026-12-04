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
    switchRow(
        name = "consentRequired",
        checked = checked,
        label = EnglishStrings.APPLICATION_CONSENT_LABEL,
        description = EnglishStrings.APPLICATION_CONSENT_DESC,
        form = formId,
    )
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

// Applications list: every client in the workspace, one row link each.
internal fun applicationsListPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    apps: List<Application>,
    loggedInAs: String,
    toastMessage: String? = null,
): HTML.() -> Unit =
    {
        val slug = workspace.slug
        adminShell(
            pageTitle = "${EnglishStrings.ADMIN_NAV_APPLICATIONS} · ${workspace.displayName}",
            toastMessage = toastMessage,
            activeRail = Rail.APPS,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            activeAppSection = "applications",
            loggedInAs = loggedInAs,
        ) {
            pageBody(PageKind.WIDE) {
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    title = EnglishStrings.ADMIN_NAV_APPLICATIONS,
                    actions = {
                        primaryLink(
                            "/admin/workspaces/$slug/applications/new",
                            EnglishStrings.APPLICATIONS_CREATE,
                            "plus",
                        )
                    },
                )

                if (apps.isEmpty()) {
                    emptyLine(EnglishStrings.EMPTY_APPLICATIONS)
                } else {
                    scrollingDataTable {
                        thead {
                            tr {
                                th { +EnglishStrings.COL_NAME }
                                th { +EnglishStrings.COL_CLIENT_ID }
                                th { +EnglishStrings.COL_TYPE }
                                th { +EnglishStrings.COL_STATUS }
                                th { style = "width:32px;" }
                            }
                        }
                        tbody {
                            apps.forEach { app ->
                                tr {
                                    td {
                                        a(
                                            href = "/admin/workspaces/$slug/applications/${app.clientId}",
                                            classes = "data-table__name",
                                        ) { +app.name }
                                    }
                                    td { span("data-table__meta") { +app.clientId } }
                                    td { accessTypeLabel(app.accessType) }
                                    td { applicationStatus(app.enabled) }
                                    rowChevronCell()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

internal fun applicationDetailPageImpl(
    workspace: Tenant,
    application: Application,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    newSecret: String? = null,
    defaultRoles: List<Role> = emptyList(),
    // Tenant-scoped + this app's client-scoped roles, minus those already set.
    availableDefaultRoles: List<Role> = emptyList(),
    // Null when the resource-server feature is disabled — the card is omitted rather than
    // linking to a route that doesn't exist.
    authorizedApis: List<ResourceServer>? = null,
): HTML.() -> Unit =
    applicationDetailPageView(
        ApplicationDetailPage(
            workspace = workspace,
            application = application,
            allWorkspaces = allWorkspaces,
            loggedInAs = loggedInAs,
            newSecret = newSecret,
            defaultRoles = defaultRoles,
            availableDefaultRoles = availableDefaultRoles,
            authorizedApis = authorizedApis,
        ),
    )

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
            pageTitle = "Create application · ${workspace.displayName}",
            activeRail = Rail.APPS,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = workspace.slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            activeAppSection = "applications",
            loggedInAs = loggedInAs,
        ) {
            pageBody(PageKind.FORM) {
            adminPage(
                "Workspaces" to "/admin",
                workspace.slug to "/admin/workspaces/${workspace.slug}",
                EnglishStrings.ADMIN_NAV_APPLICATIONS to "/admin/workspaces/${workspace.slug}/applications",
                title = "Create application",
                subtitleContent = {
                    +"Register a new OAuth2 / OIDC application in the "
                    strong { +workspace.displayName }
                    +" workspace."
                },
                sticky = true,
                actions = {
                    a("/admin/workspaces/${workspace.slug}/applications", classes = "btn btn--ghost") { +"Cancel" }
                    button(type = ButtonType.submit, classes = "btn btn--primary") {
                        attributes["form"] = "create-app-form"
                        +"Create application"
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
                        +"Access type"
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
    loggedInAs: String,
    error: String? = null,
): HTML.() -> Unit =
    {
        val appBase = "/admin/workspaces/${workspace.slug}/applications/${application.clientId}"
        adminShell(
            pageTitle = "Edit ${application.name}",
            activeRail = Rail.APPS,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = workspace.slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            activeAppSection = "applications",
            loggedInAs = loggedInAs,
        ) {
            pageBody(PageKind.FORM) {
            adminPage(
                "Workspaces" to "/admin",
                workspace.slug to "/admin/workspaces/${workspace.slug}",
                EnglishStrings.ADMIN_NAV_APPLICATIONS to "/admin/workspaces/${workspace.slug}/applications",
                application.clientId to "/admin/workspaces/${workspace.slug}/applications/${application.clientId}",
                title = "Edit application",
                subtitle = "Update settings for ${application.name}.",
                sticky = true,
                actions = {
                    a(
                        "/admin/workspaces/${workspace.slug}/applications/${application.clientId}",
                        classes = "btn btn--ghost",
                    ) { +"Cancel" }
                    saveBarActions("edit-app-form", saved = false)
                },
            )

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
                    attributes["data-dirty-form"] = ""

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
                        +"Access type"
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
                id = "launcher"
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
                    imageSlot(
                        label = EnglishStrings.IMAGE_ICON_FIELD,
                        currentUrl = application.iconUrl,
                        uploadAction = "$appBase/icon",
                        removeAction = "$appBase/icon/remove",
                        urlFieldName = "iconUrl",
                        urlFormId = "edit-app-form",
                        hint = EnglishStrings.IMAGE_ICON_HINT,
                    )
                }
                switchRow(
                    name = "launcherVisible",
                    checked = application.launcherVisible,
                    label = "Show in launcher",
                    description = "Hide this app from the launcher without unsetting the URL above.",
                    form = "edit-app-form",
                )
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
                id = "sign-in-page"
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
