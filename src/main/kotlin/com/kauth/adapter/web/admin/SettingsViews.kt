package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.Tenant
import kotlinx.html.*

/**
 * Per-workspace SMTP configuration page.
 *
 * Password field behaviour: when blank, the existing encrypted password is preserved.
 * The hint communicates this to the operator so they don't accidentally clear it.
 */
internal fun smtpSettingsPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    error: String? = null,
    savedParam: String? = null,
): HTML.() -> Unit =
    {
        val slug = workspace.slug

        adminShell(
            pageTitle = "SMTP · ${workspace.displayName}",
            activeRail = Rail.SETTINGS,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            activeAppSection = "email",
            toastMessage = when (savedParam) {
                "true" -> EnglishStrings.TOAST_SMTP_SAVED
                "test_sent" -> "Test email sent successfully."
                else -> null
            },
        ) {
            pageBody(PageKind.FORM) {
            adminPage(
                "Workspaces" to "/admin",
                slug to "/admin/workspaces/$slug",
                "Settings" to "/admin/workspaces/$slug/settings",
                title = "SMTP",
                subtitle = "Configure outbound email for verification and password reset flows.",
                sticky = true,
                actions = {
                    if (workspace.isSmtpReady) {
                        postButton(
                            action = "/admin/workspaces/$slug/settings/smtp/test",
                            label = "Send test email",
                            btnClass = "btn btn--ghost",
                        )
                    }
                    saveBarActions("smtp-form", saved = savedParam == "true")
                },
            )
            if (error != null) {
                errorNotice(error)
            }

            // ── Form (wraps all cards) ───────────────────────────────
            form(
                action = "/admin/workspaces/$slug/settings/smtp",
                encType = FormEncType.applicationXWwwFormUrlEncoded,
                method = FormMethod.post,
            ) {
                id = "smtp-form"
                attributes["data-dirty-form"] = ""

                // ── Enable toggle ────────────────────────────────────
                div("ov-card") {
                    switchRow(
                        name = "smtpEnabled",
                        checked = workspace.smtpEnabled,
                        label = "Enable email delivery",
                        description = "When off, verification and reset emails will not be sent.",
                    )
                }

                // ── Server ───────────────────────────────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +"Server" }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-smtpHost"
                            +"Host"
                        }
                        input(type = InputType.text, name = "smtpHost") {
                            this.id = "field-smtpHost"
                            classes = setOf("edit-row__field")
                            placeholder = "smtp.example.com"
                            value = workspace.smtpHost ?: ""
                        }
                    }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-smtpPort"
                            +"Port"
                        }
                        div {
                            input(type = InputType.number, name = "smtpPort") {
                                this.id = "field-smtpPort"
                                classes = setOf("edit-row__field", "edit-row__field--mono")
                                placeholder = "587"
                                attributes["min"] = "1"
                                attributes["max"] = "65535"
                                value = workspace.smtpPort.toString()
                            }
                            div("edit-row__hint") { +"Common: 25 (SMTP), 465 (SMTPS), 587 (STARTTLS)." }
                        }
                    }
                    switchRow(
                        name = "smtpTlsEnabled",
                        checked = workspace.smtpTlsEnabled,
                        label = "Enable TLS / STARTTLS",
                    )
                }

                // ── Authentication ───────────────────────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +"Authentication" }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-smtpUsername"
                            +"Username"
                        }
                        input(type = InputType.text, name = "smtpUsername") {
                            this.id = "field-smtpUsername"
                            classes = setOf("edit-row__field")
                            placeholder = "user@example.com"
                            attributes["autocomplete"] = "off"
                            value = workspace.smtpUsername ?: ""
                        }
                    }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-smtpPassword"
                            +"Password"
                        }
                        div {
                            input(type = InputType.password, name = "smtpPassword") {
                                this.id = "field-smtpPassword"
                                classes = setOf("edit-row__field")
                                placeholder = "\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022\u2022"
                                attributes["autocomplete"] = "new-password"
                            }
                            div("edit-row__hint") {
                                if (workspace.smtpPassword != null) {
                                    +"Stored encrypted. Leave blank to keep existing password."
                                } else {
                                    +"Enter the SMTP password. It is stored encrypted."
                                }
                            }
                        }
                    }
                }

                // ── Sender ───────────────────────────────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +"Sender" }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-smtpFromAddress"
                            +"From address"
                        }
                        input(type = InputType.email, name = "smtpFromAddress") {
                            this.id = "field-smtpFromAddress"
                            classes = setOf("edit-row__field")
                            placeholder = "noreply@example.com"
                            value = workspace.smtpFromAddress ?: ""
                        }
                    }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-smtpFromName"
                            +"From name"
                        }
                        input(type = InputType.text, name = "smtpFromName") {
                            this.id = "field-smtpFromName"
                            classes = setOf("edit-row__field")
                            placeholder = workspace.displayName
                            value = workspace.smtpFromName ?: ""
                        }
                    }
                }
            }
                    }
}
    }
