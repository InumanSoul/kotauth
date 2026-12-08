package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.WorkspaceSettingsUpdate
import kotlinx.html.*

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
