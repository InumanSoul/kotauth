package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AuthorizedApplication
import com.kauth.domain.model.ResourceServer
import com.kauth.domain.model.Tenant
import com.kauth.domain.service.MAX_SCOPE_DESCRIPTION
import com.kauth.domain.service.MAX_SCOPE_LENGTH
import kotlinx.html.*

/** The register and edit API form. [api] is the stored API when editing, null when registering. */
data class ApiFormPage(
    val workspace: Tenant,
    val allWorkspaces: List<WorkspaceStub>,
    val loggedInAs: String,
    val api: ResourceServer? = null,
    val identifier: String = "",
    val name: String = "",
    val description: String = "",
    /** The scopes field as it posts: one scope per line, its consent text after it. */
    val scopesText: String = "",
    val usedBy: List<AuthorizedApplication> = emptyList(),
    val error: String? = null,
    /** Scopes the server refused, so the rows can mark them. */
    val flaggedScopes: List<String> = emptyList(),
) {
    val slug: String get() = workspace.slug
    val list: String get() = "/admin/workspaces/${workspace.slug}/apis"
}

/** The typed-confirmation page for deleting an API. */
data class ApiDeletePage(
    val workspace: Tenant,
    val allWorkspaces: List<WorkspaceStub>,
    val loggedInAs: String,
    val api: ResourceServer,
    val authorizations: Int,
    val error: String? = null,
    val typed: String = "",
) {
    val base: String get() = "/admin/workspaces/${workspace.slug}/apis/${api.id?.value}"
}

private const val FORM_ID = "api-form"

internal fun apiFormPageView(page: ApiFormPage): HTML.() -> Unit =
    {
        val title = page.api?.name ?: EnglishStrings.API_FORM_NEW_TITLE
        adminShell(
            pageTitle = "$title · ${page.workspace.displayName}",
            activeRail = Rail.APPS,
            allWorkspaces = page.allWorkspaces,
            workspaceName = page.workspace.displayName,
            workspaceSlug = page.slug,
            workspaceLogoUrl = page.workspace.theme.logoUrl,
            loggedInAs = page.loggedInAs,
            activeAppSection = "apis",
        ) {
            pageBody(PageKind.FORM) {
                apiFormHeader(page, title)
                page.error?.let { errorNotice(it) }
                form(action = page.api?.id?.let { "${page.list}/${it.value}" } ?: page.list, method = FormMethod.post) {
                    id = FORM_ID
                    classes = setOf("edit-form")
                    if (page.api != null) attributes["data-dirty-form"] = ""
                    apiIdentityCard(page)
                    apiScopesCard(page)
                }
                if (page.api != null) {
                    apiUsedByCard(page)
                    apiDangerZone(page, page.api)
                }
            }
        }
    }

private fun DIV.apiFormHeader(
    page: ApiFormPage,
    title: String,
) {
    adminPage(
        "Workspaces" to "/admin",
        page.slug to "/admin/workspaces/${page.slug}",
        EnglishStrings.API_NAV_LABEL to page.list,
        title = title,
        titleSuffix = page.api?.let { api -> { apiStatusBadge(api.enabled) } },
        sticky = true,
        actions = {
            a(href = page.list, classes = "btn btn--ghost") { +EnglishStrings.FORM_CANCEL }
            if (page.api != null) {
                saveBarActions(FORM_ID, saved = false)
            } else {
                button(type = ButtonType.submit, classes = "btn btn--primary") {
                    attributes["form"] = FORM_ID
                    +EnglishStrings.API_ADD
                }
            }
        },
    )
}

private fun FORM.apiIdentityCard(page: ApiFormPage) {
    div("ov-card") {
        detailCardHead(EnglishStrings.API_SECTION_IDENTITY)
        div("edit-row") {
            if (page.api == null) {
                label("edit-row__label") {
                    htmlFor = "field-identifier"
                    +EnglishStrings.API_FIELD_IDENTIFIER
                }
            } else {
                span("edit-row__label") { +EnglishStrings.API_FIELD_IDENTIFIER }
            }
            div {
                if (page.api == null) {
                    input(type = InputType.text, name = "identifier") {
                        id = "field-identifier"
                        classes = setOf("edit-row__field", "edit-row__field--mono")
                        value = page.identifier
                        required = true
                        maxLength = "255"
                        placeholder = "https://api.example.com"
                        attributes["autocomplete"] = "off"
                        attributes["spellcheck"] = "false"
                    }
                } else {
                    div("api-identifier") {
                        span("api-identifier__value") { +page.identifier }
                        copyBtn(page.identifier)
                    }
                }
                div("edit-row__hint") {
                    +if (page.api == null) {
                        EnglishStrings.API_FIELD_IDENTIFIER_HINT_NEW
                    } else {
                        EnglishStrings.API_FIELD_IDENTIFIER_HINT_LOCKED
                    }
                }
            }
        }
        div("edit-row") {
            label("edit-row__label") {
                htmlFor = "field-name"
                +EnglishStrings.API_FIELD_NAME
            }
            div {
                input(type = InputType.text, name = "name") {
                    id = "field-name"
                    classes = setOf("edit-row__field")
                    value = page.name
                    required = true
                    maxLength = "100"
                }
                div("edit-row__hint") { +EnglishStrings.API_FIELD_NAME_HINT }
            }
        }
        div("edit-row") {
            label("edit-row__label") {
                htmlFor = "field-description"
                +EnglishStrings.API_FIELD_DESCRIPTION
            }
            div {
                textArea(rows = "2", classes = "edit-row__field") {
                    id = "field-description"
                    name = "description"
                    +page.description
                }
            }
        }
    }
}

/**
 * The scopes field is one textarea in today's one-per-line format, and that is all the form posts.
 * Without JS it is the editor. `scope-rows.js` shows it as rows instead and writes every row edit
 * back into it, so the posted value and the unsaved-changes count both come from the textarea.
 */
private fun FORM.apiScopesCard(page: ApiFormPage) {
    val count = parseScopeLines(page.scopesText).first.size
    val flagged = page.flaggedScopes.isNotEmpty()
    div("ov-card") {
        id = "api-scopes"
        div("detail-card__head") {
            div {
                h2("detail-card__title") {
                    +EnglishStrings.API_SCOPES_HEADING
                    span("detail-card__count") {
                        attributes["data-scope-count"] = ""
                        +count.toString()
                    }
                }
                p("detail-card__hint") { +EnglishStrings.API_SCOPES_HINT }
            }
            button(type = ButtonType.button, classes = "btn btn--ghost btn--sm") {
                hidden = true
                attributes["data-scope-mode"] = ""
                attributes["data-label-text"] = EnglishStrings.API_SCOPES_EDIT_AS_TEXT
                attributes["data-label-rows"] = EnglishStrings.API_SCOPES_EDIT_AS_ROWS
                +EnglishStrings.API_SCOPES_EDIT_AS_TEXT
            }
        }
        p("detail-card__empty detail-card__empty--warn") {
            attributes["role"] = "status"
            attributes["data-scope-empty"] = ""
            if (count > 0) hidden = true
            +EnglishStrings.API_SCOPES_EMPTY
        }
        div {
            attributes["data-scope-editor"] = ""
            attributes["data-flagged"] = page.flaggedScopes.joinToString("\n")
            attributes["data-label-name"] = EnglishStrings.API_SCOPES_NAME_LABEL
            attributes["data-label-description"] = EnglishStrings.API_SCOPES_DESCRIPTION_LABEL
            attributes["data-placeholder-description"] = EnglishStrings.API_SCOPES_DESCRIPTION_PLACEHOLDER
            attributes["data-label-remove"] = EnglishStrings.API_SCOPES_REMOVE
            attributes["data-invalid-message"] =
                EnglishStrings.API_SCOPES_ROW_INVALID.replace("{max}", MAX_SCOPE_LENGTH.toString())
            attributes["data-scope-max-length"] = MAX_SCOPE_LENGTH.toString()
            // Scopes the API already declares save as they are, so the rows don't hold them to the rules.
            page.api?.let { attributes["data-declared"] = it.scopes.joinToString("\n") }
            attributes["data-description-max"] = MAX_SCOPE_DESCRIPTION.toString()
            scopeRows()
            div("scope-text") {
                attributes["data-scope-text"] = ""
                textArea(rows = "8", classes = "edit-row__field edit-row__field--mono scope-text__field") {
                    id = "field-scopes"
                    name = "scopes"
                    attributes["aria-label"] = EnglishStrings.API_SCOPES_TEXT_LABEL
                    attributes["aria-describedby"] = "field-scopes-hint"
                    attributes["spellcheck"] = "false"
                    if (flagged) attributes["aria-invalid"] = "true"
                    +page.scopesText
                }
                div("edit-row__hint") {
                    id = "field-scopes-hint"
                    +EnglishStrings.API_SCOPES_TEXT_HINT
                }
            }
        }
    }
}

private fun DIV.scopeRows() {
    div {
        hidden = true
        attributes["data-scope-rows"] = ""
        div("scope-rows__head") {
            span { +EnglishStrings.API_SCOPES_COLUMN_SCOPE }
            span { +EnglishStrings.API_SCOPES_COLUMN_DESCRIPTION }
        }
        div("scope-rows__list") { attributes["data-scope-row-list"] = "" }
        div("detail-card__foot") {
            button(type = ButtonType.button, classes = "btn btn--ghost btn--sm") {
                attributes["data-scope-add"] = ""
                +EnglishStrings.API_SCOPES_ADD
            }
        }
    }
}

private fun DIV.apiUsedByCard(page: ApiFormPage) {
    div("ov-card") {
        id = "api-used-by"
        detailCardHead(EnglishStrings.API_USED_BY_HEADING, page.usedBy.size, EnglishStrings.API_USED_BY_HINT)
        if (page.usedBy.isEmpty()) {
            p("detail-card__empty") { +EnglishStrings.API_USED_BY_EMPTY }
            return@div
        }
        page.usedBy.forEach { app ->
            div("detail-list__row") {
                div("detail-list__main") {
                    a("/admin/workspaces/${page.slug}/applications/${app.clientId}", classes = "api-used-by__name") {
                        +app.name
                    }
                    if (!app.enabled) span("badge badge--warn") { +EnglishStrings.API_STATUS_DISABLED }
                }
                span("detail-list__meta detail-list__name--mono") { +app.clientId }
            }
        }
    }
}

private fun DIV.apiDangerZone(
    page: ApiFormPage,
    api: ResourceServer,
) {
    val base = "${page.list}/${api.id?.value}"
    dangerZone {
        if (api.enabled) {
            dangerZoneCard(EnglishStrings.API_DISABLE_TITLE, EnglishStrings.API_DISABLE_HINT) {
                postButton(
                    action = "$base/disable",
                    label = EnglishStrings.API_DISABLE_BUTTON,
                    btnClass = enableToggleButtonClass(currentlyEnabled = true),
                    confirmMessage = EnglishStrings.API_DISABLE_CONFIRM.replace("{name}", api.name),
                )
            }
        } else {
            dangerZoneCard(EnglishStrings.API_ENABLE_TITLE, EnglishStrings.API_ENABLE_HINT) {
                postButton(
                    action = "$base/enable",
                    label = EnglishStrings.API_ENABLE_BUTTON,
                    btnClass = enableToggleButtonClass(currentlyEnabled = false),
                )
            }
        }
        dangerZoneCard(EnglishStrings.API_DELETE_CARD_TITLE, deleteHint(page.usedBy.size)) {
            a("$base/delete", classes = "btn btn--danger btn--sm") { +EnglishStrings.API_DELETE_BUTTON }
        }
    }
}

private fun deleteHint(authorizations: Int): String =
    when (authorizations) {
        0 -> EnglishStrings.API_DELETE_CARD_HINT_NONE
        1 -> EnglishStrings.API_DELETE_CARD_HINT_ONE
        else -> EnglishStrings.API_DELETE_CARD_HINT_MANY.replace("{count}", authorizations.toString())
    }

// ─── Delete ─────────────────────────────────────────────────────────────────

internal fun apiDeletePageView(page: ApiDeletePage): HTML.() -> Unit =
    {
        val api = page.api
        val slug = page.workspace.slug
        adminShell(
            pageTitle = "${EnglishStrings.API_DELETE_TITLE} · ${api.name}",
            activeRail = Rail.APPS,
            allWorkspaces = page.allWorkspaces,
            workspaceName = page.workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = page.workspace.theme.logoUrl,
            activeAppSection = "apis",
            loggedInAs = page.loggedInAs,
        ) {
            pageBody(PageKind.FORM) {
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    EnglishStrings.API_NAV_LABEL to "/admin/workspaces/$slug/apis",
                    api.name to "${page.base}/edit",
                    title = EnglishStrings.API_DELETE_TITLE,
                    subtitle = EnglishStrings.API_DELETE_INTRO.replace("{api}", api.name),
                )
                page.error?.let { errorNotice(it) }
                apiDeleteCard(page)
            }
        }
    }

private fun DIV.apiDeleteCard(page: ApiDeletePage) {
    val identifier = page.api.identifier
    div("ov-card danger-zone") {
        ul("app-delete__effects") {
            li { +EnglishStrings.API_DELETE_EFFECT_REFUSED }
            li { +EnglishStrings.API_DELETE_EFFECT_TOKENS }
            if (page.authorizations > 0) li { +EnglishStrings.API_DELETE_EFFECT_AUTHORIZATIONS }
            li { +EnglishStrings.API_DELETE_EFFECT_AUDIT }
        }
        form(action = "${page.base}/delete", method = FormMethod.post, classes = "app-delete__form") {
            label("app-delete__label") {
                htmlFor = "field-confirmIdentifier"
                +EnglishStrings.API_DELETE_CONFIRM_LABEL.replace("{identifier}", identifier)
            }
            input(type = InputType.text, name = "confirmIdentifier") {
                id = "field-confirmIdentifier"
                classes = setOf("edit-row__field", "edit-row__field--mono")
                attributes["pattern"] = escapeForHtmlPattern(identifier)
                attributes["autocomplete"] = "off"
                attributes["spellcheck"] = "false"
                attributes["data-confirm-slug"] = identifier
                attributes["data-confirm-target"] = "#api-delete-button"
                if (page.error != null) attributes["aria-invalid"] = "true"
                required = true
                placeholder = identifier
                value = page.typed
            }
            div("app-delete__actions") {
                a("${page.base}/edit", classes = "btn btn--ghost") { +EnglishStrings.API_DELETE_CANCEL }
                button(type = ButtonType.submit, classes = "btn btn--danger") {
                    id = "api-delete-button"
                    +EnglishStrings.API_DELETE_BUTTON
                }
            }
        }
    }
}
