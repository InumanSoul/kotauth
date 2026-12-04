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

private const val CREATE_FORM_ID = "create-app-form"
private const val EDIT_FORM_ID = "edit-app-form"

/** One section of an application form: a card with a sentence-case heading, optionally an anchor target. */
private fun FlowContent.formCard(
    heading: String,
    anchor: String? = null,
    body: DIV.() -> Unit,
) {
    div("ov-card") {
        if (anchor != null) id = anchor
        ovSectionLabel(heading)
        body()
    }
}

/** A labelled field row with an optional hint under the control. */
private fun FlowContent.fieldRow(
    fieldId: String,
    label: String,
    hint: (DIV.() -> Unit)? = null,
    control: DIV.() -> Unit,
) {
    div("edit-row") {
        label("edit-row__label") {
            htmlFor = fieldId
            +label
        }
        div {
            control()
            if (hint != null) div("edit-row__hint") { hint() }
        }
    }
}

private fun FlowContent.textField(
    formId: String,
    name: String,
    label: String,
    value: String,
    hint: String? = null,
    configure: INPUT.() -> Unit = {},
) {
    fieldRow(name, label, hint?.let { text -> { +text } }) {
        input(type = InputType.text, name = name) {
            attributes["form"] = formId
            classes = setOf("edit-row__field")
            this.id = name
            this.value = value
            configure()
        }
    }
}

private fun FlowContent.accessTypeField(
    formId: String,
    selected: String,
) {
    fieldRow("accessType", EnglishStrings.APPLICATION_FORM_ACCESS_TYPE, { +EnglishStrings.APPLICATION_FORM_ACCESS_HINT }) {
        select {
            attributes["form"] = formId
            name = "accessType"
            id = "accessType"
            classes = setOf("edit-row__field")
            listOf(
                AccessType.PUBLIC to EnglishStrings.APPLICATION_FORM_ACCESS_PUBLIC,
                AccessType.CONFIDENTIAL to EnglishStrings.APPLICATION_FORM_ACCESS_CONFIDENTIAL,
                AccessType.BEARER_ONLY to EnglishStrings.APPLICATION_FORM_ACCESS_BEARER,
            ).forEach { (type, text) ->
                option {
                    value = type.value
                    this.selected = (type.value == selected)
                    +text
                }
            }
        }
    }
}

private fun FlowContent.audienceField(
    formId: String,
    audience: String,
) {
    fieldRow(
        "audience",
        EnglishStrings.APPLICATION_AUDIENCE_LABEL,
        {
            +EnglishStrings.APPLICATION_AUDIENCE_HINT_PREFIX
            code { +EnglishStrings.APPLICATION_AUDIENCE_HINT_CLAIM }
            +EnglishStrings.APPLICATION_AUDIENCE_HINT_SUFFIX
        },
    ) {
        input(type = InputType.text, name = "audience") {
            attributes["form"] = formId
            classes = setOf("edit-row__field", "edit-row__field--mono")
            this.id = "audience"
            placeholder = EnglishStrings.APPLICATION_AUDIENCE_PLACEHOLDER
            value = audience
        }
    }
}

private fun FlowContent.redirectUrisSection(
    formId: String,
    uris: String,
) {
    formCard(EnglishStrings.APPLICATION_FORM_REDIRECTS_HEADING) {
        fieldRow(
            "redirectUris",
            EnglishStrings.APPLICATION_FORM_REDIRECTS_LABEL,
            { +EnglishStrings.APPLICATION_FORM_REDIRECTS_HINT },
        ) {
            textArea {
                attributes["form"] = formId
                name = "redirectUris"
                id = "redirectUris"
                rows = "4"
                classes = setOf("edit-row__field")
                attributes["placeholder"] = "https://app.example.com/callback\nhttps://localhost:3000/callback"
                +uris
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
        val slug = workspace.slug
        adminShell(
            pageTitle = "${EnglishStrings.APPLICATION_FORM_CREATE_TITLE} · ${workspace.displayName}",
            activeRail = Rail.APPS,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            activeAppSection = "applications",
            loggedInAs = loggedInAs,
        ) {
            pageBody(PageKind.FORM) {
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    EnglishStrings.ADMIN_NAV_APPLICATIONS to "/admin/workspaces/$slug/applications",
                    title = EnglishStrings.APPLICATION_FORM_CREATE_TITLE,
                    subtitleContent = {
                        +EnglishStrings.APPLICATION_FORM_CREATE_SUBTITLE_PREFIX
                        strong { +workspace.displayName }
                        +EnglishStrings.APPLICATION_FORM_CREATE_SUBTITLE_SUFFIX
                    },
                    sticky = true,
                    actions = {
                        a("/admin/workspaces/$slug/applications", classes = "btn btn--ghost") {
                            +EnglishStrings.APPLICATION_FORM_CANCEL
                        }
                        button(type = ButtonType.submit, classes = "btn btn--primary") {
                            attributes["form"] = CREATE_FORM_ID
                            +EnglishStrings.APPLICATION_FORM_CREATE_TITLE
                        }
                    },
                )
                if (error != null) errorNotice(error)

                form(
                    action = "/admin/workspaces/$slug/applications",
                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                    method = FormMethod.post,
                ) { id = CREATE_FORM_ID }

                formCard(EnglishStrings.APPLICATION_FORM_BASICS_HEADING) {
                    textField(
                        CREATE_FORM_ID,
                        "clientId",
                        EnglishStrings.APPLICATION_FORM_CLIENT_ID,
                        prefill.clientId,
                        EnglishStrings.APPLICATION_FORM_CLIENT_ID_HINT_NEW,
                    ) {
                        classes = setOf("edit-row__field", "edit-row__field--mono")
                        placeholder = "my-frontend"
                        required = true
                        attributes["pattern"] = "[a-z0-9-]+"
                    }
                    textField(CREATE_FORM_ID, "name", EnglishStrings.APPLICATION_FORM_NAME, prefill.name) {
                        placeholder = "My Frontend App"
                        required = true
                    }
                    textField(
                        CREATE_FORM_ID,
                        "description",
                        EnglishStrings.APPLICATION_FORM_DESCRIPTION,
                        prefill.description,
                        EnglishStrings.APPLICATION_FORM_DESCRIPTION_HINT,
                    ) { placeholder = EnglishStrings.APPLICATION_FORM_DESCRIPTION_PLACEHOLDER }
                    accessTypeField(CREATE_FORM_ID, prefill.accessType)
                }
                formCard(EnglishStrings.APPLICATION_FORM_SIGN_IN_TOKENS_HEADING) {
                    grantTypeCheckboxes(CREATE_FORM_ID, prefill.grantTypes)
                    consentCheckRow(CREATE_FORM_ID, prefill.consentRequired)
                    audienceField(CREATE_FORM_ID, prefill.audience)
                }
                redirectUrisSection(CREATE_FORM_ID, prefill.redirectUris)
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
    storedIconUrl: String? = application.iconUrl,
): HTML.() -> Unit =
    {
        val slug = workspace.slug
        val appBase = "/admin/workspaces/$slug/applications/${application.clientId}"
        adminShell(
            pageTitle = "${EnglishStrings.APPLICATION_FORM_EDIT_TITLE} · ${application.name}",
            activeRail = Rail.APPS,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            activeAppSection = "applications",
            loggedInAs = loggedInAs,
        ) {
            pageBody(PageKind.FORM) {
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    EnglishStrings.ADMIN_NAV_APPLICATIONS to "/admin/workspaces/$slug/applications",
                    application.clientId to appBase,
                    title = EnglishStrings.APPLICATION_FORM_EDIT_TITLE,
                    subtitle = EnglishStrings.APPLICATION_FORM_EDIT_SUBTITLE.replace("{name}", application.name),
                    sticky = true,
                    actions = {
                        a(appBase, classes = "btn btn--ghost") { +EnglishStrings.APPLICATION_FORM_CANCEL }
                        saveBarActions(EDIT_FORM_ID, saved = false)
                    },
                )
                if (error != null) errorNotice(error)

                form(
                    action = "$appBase/edit",
                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                    method = FormMethod.post,
                ) {
                    id = EDIT_FORM_ID
                    attributes["data-dirty-form"] = ""
                }

                editBasicsSection(application)
                editSignInTokensSection(workspace, application)
                redirectUrisSection(EDIT_FORM_ID, application.redirectUris.joinToString("\n"))
                editLauncherSection(application, appBase, storedIconUrl)
                editSignInPageSection(application)
            }
        }
    }

private fun FlowContent.editBasicsSection(application: Application) {
    formCard(EnglishStrings.APPLICATION_FORM_BASICS_HEADING) {
        fieldRow(
            "clientId",
            EnglishStrings.APPLICATION_FORM_CLIENT_ID,
            { +EnglishStrings.APPLICATION_FORM_CLIENT_ID_HINT_LOCKED },
        ) {
            input(type = InputType.text) {
                classes = setOf("edit-row__field", "edit-row__field--mono")
                this.id = "clientId"
                disabled = true
                value = application.clientId
            }
        }
        textField(EDIT_FORM_ID, "name", EnglishStrings.APPLICATION_FORM_NAME, application.name) { required = true }
        textField(
            EDIT_FORM_ID,
            "description",
            EnglishStrings.APPLICATION_FORM_DESCRIPTION,
            application.description.orEmpty(),
            EnglishStrings.APPLICATION_FORM_DESCRIPTION_HINT,
        ) { placeholder = EnglishStrings.APPLICATION_FORM_DESCRIPTION_PLACEHOLDER }
        accessTypeField(EDIT_FORM_ID, application.accessType.value)
    }
}

private fun FlowContent.editSignInTokensSection(
    workspace: Tenant,
    application: Application,
) {
    formCard(EnglishStrings.APPLICATION_FORM_SIGN_IN_TOKENS_HEADING) {
        grantTypeCheckboxes(EDIT_FORM_ID, application.grantTypes)
        if (!ConsentService.isBuiltIn(application.clientId)) {
            consentCheckRow(EDIT_FORM_ID, application.consentRequired)
        }
        audienceField(EDIT_FORM_ID, application.audience.orEmpty())
        fieldRow(
            "tokenExpiryOverride",
            EnglishStrings.APPLICATION_TOKEN_EXPIRY_LABEL,
            {
                +EnglishStrings.APPLICATION_TOKEN_EXPIRY_HINT_PREFIX
                +workspace.tokenExpirySeconds.toString()
                +EnglishStrings.APPLICATION_TOKEN_EXPIRY_HINT_SUFFIX
            },
        ) {
            input(type = InputType.number, name = "tokenExpiryOverride") {
                attributes["form"] = EDIT_FORM_ID
                classes = setOf("edit-row__field")
                this.id = "tokenExpiryOverride"
                attributes["min"] = "60"
                attributes["max"] = "86400"
                placeholder = workspace.tokenExpirySeconds.toString()
                value = application.tokenExpiryOverride?.toString() ?: ""
            }
        }
    }
}

private fun FlowContent.editLauncherSection(
    application: Application,
    appBase: String,
    storedIconUrl: String?,
) {
    formCard(EnglishStrings.APPLICATION_FORM_LAUNCHER_HEADING, anchor = "launcher") {
        textField(
            EDIT_FORM_ID,
            "launcherUrl",
            EnglishStrings.APPLICATION_FORM_LAUNCHER_URL,
            application.launcherUrl.orEmpty(),
            EnglishStrings.APPLICATION_FORM_LAUNCHER_URL_HINT,
        ) {
            type = InputType.url
            placeholder = "https://app.example.com/"
        }
        div("edit-row") {
            imageSlot(
                label = EnglishStrings.IMAGE_ICON_FIELD,
                currentUrl = application.iconUrl,
                uploadAction = "$appBase/icon",
                removeAction = "$appBase/icon/remove",
                urlFieldName = "iconUrl",
                urlFormId = EDIT_FORM_ID,
                hint = EnglishStrings.IMAGE_ICON_HINT,
                renderedUrl = storedIconUrl,
            )
        }
        switchRow(
            name = "launcherVisible",
            checked = application.launcherVisible,
            label = EnglishStrings.APPLICATION_FORM_LAUNCHER_SHOW,
            description = EnglishStrings.APPLICATION_FORM_LAUNCHER_SHOW_DESC,
            form = EDIT_FORM_ID,
        )
        textField(
            EDIT_FORM_ID,
            "launcherDisplayOrder",
            EnglishStrings.APPLICATION_FORM_LAUNCHER_ORDER,
            application.launcherDisplayOrder.toString(),
            EnglishStrings.APPLICATION_FORM_LAUNCHER_ORDER_HINT,
        ) {
            type = InputType.number
            attributes["min"] = "0"
            attributes["max"] = "9999"
        }
    }
}

private fun FlowContent.editSignInPageSection(application: Application) {
    formCard(EnglishStrings.APPLICATION_FORM_SIGN_IN_PAGE_HEADING, anchor = "sign-in-page") {
        textField(
            EDIT_FORM_ID,
            "loginTagline",
            EnglishStrings.APPLICATION_FORM_TAGLINE,
            application.loginTagline.orEmpty(),
            EnglishStrings.APPLICATION_FORM_TAGLINE_HINT,
        ) {
            maxLength = "200"
            placeholder = EnglishStrings.APPLICATION_FORM_TAGLINE_PLACEHOLDER
        }
        textField(
            EDIT_FORM_ID,
            "brandColor",
            EnglishStrings.APPLICATION_FORM_BRAND_COLOR,
            application.brandColor.orEmpty(),
            EnglishStrings.APPLICATION_FORM_BRAND_COLOR_HINT,
        ) {
            classes = setOf("edit-row__field", "edit-row__field--mono")
            maxLength = "9"
            attributes["pattern"] = "#([0-9a-fA-F]{3,4}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})"
            placeholder = "#1FBCFF"
        }
        div("edit-row__hint") { +EnglishStrings.APPLICATION_FORM_SIGN_IN_PAGE_NOTE }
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
