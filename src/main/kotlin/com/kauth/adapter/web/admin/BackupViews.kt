package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.domain.model.Tenant
import kotlinx.html.*

/**
 * Per-workspace export view — `/admin/workspaces/{slug}/settings/backup`.
 *
 * One form, one submit, one downloaded file. Confirmation is the slug typed back,
 * enforced in three places: the route rejects a mismatch, `backup-slug-validation.js`
 * disables the submit button until the value matches, and the HTML5 `pattern`
 * attribute is the fallback when scripting is off. The route is the authority — the
 * other two only shorten the round trip.
 */
internal fun workspaceBackupPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    error: String? = null,
): HTML.() -> Unit =
    {
        val slug = workspace.slug
        adminShell(
            pageTitle = "${EnglishStrings.BACKUP_PAGE_TITLE} · ${workspace.displayName}",
            activeRail = Rail.SETTINGS,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            activeAppSection = "backup",
        ) {
            pageBody(PageKind.FORM) {
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    EnglishStrings.ADMIN_RAIL_SETTINGS to "/admin/workspaces/$slug/settings",
                    title = EnglishStrings.BACKUP_PAGE_TITLE,
                    subtitle = EnglishStrings.BACKUP_PAGE_SUBTITLE,
                    sticky = true,
                    actions = {
                        button(type = ButtonType.submit) {
                            id = "backup-export-button"
                            classes = setOf("btn", "btn--primary")
                            attributes["form"] = "backup-export-form"
                            +EnglishStrings.BACKUP_DOWNLOAD_BUTTON
                        }
                    },
                )

                if (error != null) {
                    errorNotice(error)
                }

                notice(
                    title = EnglishStrings.BACKUP_SCOPE_NOTICE_TITLE,
                    description = EnglishStrings.BACKUP_SCOPE_NOTICE_BODY,
                    modifier = "notice--info",
                    iconName = "info",
                )

                form(
                    action = "/admin/workspaces/$slug/settings/backup",
                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                    method = FormMethod.post,
                ) {
                    id = "backup-export-form"
                    attributes["data-toast-on-submit"] = EnglishStrings.TOAST_BACKUP_EXPORTED

                    // Passphrase + confirm
                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.BACKUP_PASSPHRASE_LABEL }
                        div("edit-row") {
                            label("edit-row__label") {
                                htmlFor = "field-passphrase"
                                +EnglishStrings.BACKUP_PASSPHRASE_LABEL
                            }
                            div {
                                input(type = InputType.password, name = "passphrase") {
                                    this.id = "field-passphrase"
                                    classes = setOf("edit-row__field")
                                    attributes["minlength"] = "16"
                                    attributes["autocomplete"] = "new-password"
                                    attributes["required"] = "required"
                                }
                                div("edit-row__hint") { +EnglishStrings.BACKUP_PASSPHRASE_HINT }
                            }
                        }
                        div("edit-row") {
                            label("edit-row__label") {
                                htmlFor = "field-confirmPassphrase"
                                +EnglishStrings.BACKUP_CONFIRM_PASSPHRASE_LABEL
                            }
                            input(type = InputType.password, name = "confirmPassphrase") {
                                this.id = "field-confirmPassphrase"
                                classes = setOf("edit-row__field")
                                attributes["minlength"] = "16"
                                attributes["autocomplete"] = "new-password"
                                attributes["required"] = "required"
                            }
                        }
                    }

                    // Optional includes
                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.BACKUP_OPTIONAL_SECTION }
                        label("check-row") {
                            input(type = InputType.checkBox, name = "includeSigningKeys") {
                                attributes["value"] = "true"
                            }
                            div("check-row__body") {
                                span("check-row__label") { +EnglishStrings.BACKUP_INCLUDE_SIGNING_KEYS_LABEL }
                                span("check-row__desc") { +EnglishStrings.BACKUP_INCLUDE_SIGNING_KEYS_DESC }
                            }
                        }
                        label("check-row") {
                            input(type = InputType.checkBox, name = "includeAuditLog") {
                                attributes["value"] = "true"
                            }
                            div("check-row__body") {
                                span("check-row__label") { +EnglishStrings.BACKUP_INCLUDE_AUDIT_LOG_LABEL }
                                span("check-row__desc") { +EnglishStrings.BACKUP_INCLUDE_AUDIT_LOG_DESC }
                            }
                        }
                    }

                    // Confirm-by-typing-slug gate
                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.BACKUP_CONFIRM_SLUG_LABEL }
                        div("edit-row") {
                            label("edit-row__label") {
                                htmlFor = "field-confirmSlug"
                                +EnglishStrings.BACKUP_SLUG_LABEL
                            }
                            div {
                                input(type = InputType.text, name = "confirmSlug") {
                                    this.id = "field-confirmSlug"
                                    classes = setOf("edit-row__field", "edit-row__field--mono")
                                    attributes["pattern"] = escapeForHtmlPattern(slug)
                                    attributes["required"] = "required"
                                    attributes["autocomplete"] = "off"
                                    attributes["data-confirm-slug"] = slug
                                    attributes["data-confirm-target"] = "#backup-export-button"
                                    placeholder = slug
                                }
                                div("edit-row__hint") {
                                    +EnglishStrings.BACKUP_CONFIRM_SLUG_HINT_PREFIX
                                    span("edit-row__field--mono") { +slug }
                                    +EnglishStrings.BACKUP_CONFIRM_SLUG_HINT_SUFFIX
                                }
                            }
                        }
                    }
                }
            }
        }
    }

/**
 * Top-level import view — `/admin/workspaces/import`.
 *
 * Multipart form: file picker for the encrypted envelope, a new slug, and the
 * matching passphrase. On success the route redirects to the new workspace's
 * detail page; on any failure the typed [BackupError] message is rendered above
 * the form so the operator can correct the input without losing what they typed.
 */
internal fun importTenantPageImpl(
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    error: String? = null,
    prefillSlug: String? = null,
): HTML.() -> Unit =
    {
        adminShell(
            pageTitle = EnglishStrings.IMPORT_PAGE_TITLE,
            activeRail = Rail.OVERVIEW,
            allWorkspaces = allWorkspaces,
            loggedInAs = loggedInAs,
        ) {
            pageBody(PageKind.FORM) {
                adminPage(
                    "Workspaces" to "/admin",
                    title = EnglishStrings.IMPORT_PAGE_TITLE,
                    subtitle = EnglishStrings.IMPORT_PAGE_SUBTITLE,
                    sticky = true,
                    actions = {
                        button(type = ButtonType.submit) {
                            classes = setOf("btn", "btn--primary")
                            attributes["form"] = "backup-import-form"
                            +EnglishStrings.IMPORT_SUBMIT_BUTTON
                        }
                    },
                )

                if (error != null) {
                    errorNotice(error)
                }

                notice(modifier = "notice--info", iconName = "info") {
                    span("notice__title") { +EnglishStrings.IMPORT_RECOVERY_NOTICE_TITLE }
                    span("notice__desc") { +EnglishStrings.IMPORT_RECOVERY_NOTICE_BODY }
                    ul {
                        li { +EnglishStrings.IMPORT_RECOVERY_OAUTH_SECRETS }
                        li { +EnglishStrings.IMPORT_RECOVERY_SOCIAL_SECRETS }
                        li { +EnglishStrings.IMPORT_RECOVERY_SMTP_PASSWORD }
                        li { +EnglishStrings.IMPORT_RECOVERY_MFA_SEEDS }
                        li { +EnglishStrings.IMPORT_RECOVERY_SESSIONS }
                    }
                }

                form(
                    action = "/admin/workspaces/import",
                    encType = FormEncType.multipartFormData,
                    method = FormMethod.post,
                ) {
                    id = "backup-import-form"

                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.IMPORT_SOURCE_SECTION }
                        div("edit-row") {
                            label("edit-row__label") {
                                htmlFor = "field-envelope"
                                +EnglishStrings.IMPORT_FILE_LABEL
                            }
                            input(type = InputType.file, name = "envelope") {
                                this.id = "field-envelope"
                                classes = setOf("edit-row__field")
                                attributes["accept"] = ".enc,.json,application/octet-stream"
                                attributes["required"] = "required"
                            }
                        }
                        div("edit-row") {
                            label("edit-row__label") {
                                htmlFor = "field-passphrase"
                                +EnglishStrings.IMPORT_PASSPHRASE_LABEL
                            }
                            div {
                                input(type = InputType.password, name = "passphrase") {
                                    this.id = "field-passphrase"
                                    classes = setOf("edit-row__field")
                                    attributes["autocomplete"] = "off"
                                    attributes["required"] = "required"
                                }
                                div("edit-row__hint") { +EnglishStrings.IMPORT_PASSPHRASE_HINT }
                            }
                        }
                    }

                    div("ov-card") {
                        h2("ov-card__section-label") { +EnglishStrings.IMPORT_DESTINATION_SECTION }
                        div("edit-row") {
                            label("edit-row__label") {
                                htmlFor = "field-newSlug"
                                +EnglishStrings.IMPORT_NEW_SLUG_LABEL
                            }
                            div {
                                input(type = InputType.text, name = "newSlug") {
                                    this.id = "field-newSlug"
                                    classes = setOf("edit-row__field", "edit-row__field--mono")
                                    attributes["pattern"] = "[a-z0-9][a-z0-9-]{1,49}"
                                    attributes["required"] = "required"
                                    attributes["autocomplete"] = "off"
                                    placeholder = "acme-staging"
                                    if (!prefillSlug.isNullOrBlank()) value = prefillSlug
                                }
                                div("edit-row__hint") { +EnglishStrings.IMPORT_NEW_SLUG_HINT }
                            }
                        }
                    }
                }
            }
        }
    }

/** What an import that kept legacy values shows in place of the toast: the toast text, each kept value, then the workspace. */
internal fun importResultPageImpl(
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    slug: String,
    importedMessage: String,
    kept: List<String>,
): HTML.() -> Unit =
    {
        adminShell(
            pageTitle = EnglishStrings.IMPORT_RESULT_TITLE,
            activeRail = Rail.OVERVIEW,
            allWorkspaces = allWorkspaces,
            loggedInAs = loggedInAs,
        ) {
            pageBody(PageKind.FORM) {
                adminPage(
                    "Workspaces" to "/admin",
                    title = EnglishStrings.IMPORT_RESULT_TITLE,
                    subtitle = EnglishStrings.IMPORT_RESULT_SUBTITLE,
                    actions = {
                        a("/admin/workspaces/$slug", classes = "btn btn--primary") {
                            +EnglishStrings.IMPORT_RESULT_OPEN
                        }
                    },
                )
                notice(modifier = "notice--success", iconName = "check-circle") {
                    span("notice__title") { +importedMessage }
                }
                notice(modifier = "notice--info", iconName = "info") {
                    span("notice__title") { +EnglishStrings.IMPORT_KEPT_HEADING }
                    ul { kept.forEach { li { +it } } }
                }
            }
        }
    }
