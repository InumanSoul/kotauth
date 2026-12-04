package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.Tenant
import kotlinx.html.*

/**
 * Settings → Email delivery: the workspace's SMTP server.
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
            pageTitle = "${EnglishStrings.EMAIL_DELIVERY_TITLE} · ${workspace.displayName}",
            activeRail = Rail.SETTINGS,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            activeAppSection = "email",
            toastMessage = when (savedParam) {
                "true" -> EnglishStrings.TOAST_EMAIL_DELIVERY_SAVED
                "test_sent" -> EnglishStrings.TOAST_EMAIL_TEST_SENT
                else -> null
            },
        ) {
            pageBody(PageKind.FORM) {
            adminPage(
                "Workspaces" to "/admin",
                slug to "/admin/workspaces/$slug",
                "Settings" to "/admin/workspaces/$slug/settings",
                title = EnglishStrings.EMAIL_DELIVERY_TITLE,
                subtitle = EnglishStrings.EMAIL_DELIVERY_SUBTITLE,
                sticky = true,
                actions = {
                    if (workspace.isSmtpReady) {
                        postButton(
                            action = "/admin/workspaces/$slug/settings/email/test",
                            label = EnglishStrings.EMAIL_DELIVERY_SEND_TEST,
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
                action = "/admin/workspaces/$slug/settings/email",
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
                        label = EnglishStrings.EMAIL_DELIVERY_ENABLE,
                        description = EnglishStrings.EMAIL_DELIVERY_ENABLE_HINT,
                    )
                }

                // ── Server ───────────────────────────────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +EnglishStrings.EMAIL_DELIVERY_SERVER }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-smtpHost"
                            +EnglishStrings.EMAIL_DELIVERY_HOST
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
                            +EnglishStrings.EMAIL_DELIVERY_PORT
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
                            div("edit-row__hint") { +EnglishStrings.EMAIL_DELIVERY_PORT_HINT }
                        }
                    }
                    switchRow(
                        name = "smtpTlsEnabled",
                        checked = workspace.smtpTlsEnabled,
                        label = EnglishStrings.EMAIL_DELIVERY_TLS,
                    )
                }

                // ── Authentication ───────────────────────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +EnglishStrings.EMAIL_DELIVERY_AUTH }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-smtpUsername"
                            +EnglishStrings.EMAIL_DELIVERY_USERNAME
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
                            +EnglishStrings.EMAIL_DELIVERY_PASSWORD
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
                                    +EnglishStrings.EMAIL_DELIVERY_PASSWORD_STORED
                                } else {
                                    +EnglishStrings.EMAIL_DELIVERY_PASSWORD_NEW
                                }
                            }
                        }
                    }
                }

                // ── Sender ───────────────────────────────────────────
                div("ov-card") {
                    h2("ov-card__section-label") { +EnglishStrings.EMAIL_DELIVERY_SENDER }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-smtpFromAddress"
                            +EnglishStrings.EMAIL_DELIVERY_FROM_ADDRESS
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
                            +EnglishStrings.EMAIL_DELIVERY_FROM_NAME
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
