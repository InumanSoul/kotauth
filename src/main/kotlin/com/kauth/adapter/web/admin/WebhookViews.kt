package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.inlineSvgIcon
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.model.webhookOrigin
import com.kauth.domain.service.WebhookHealthState
import kotlinx.html.*

// ─── Webhooks List Page ─────────────────────────────────────────────────────

internal fun webhooksListPageImpl(
    workspace: Tenant,
    endpoints: List<WebhookEndpoint>,
    health: Map<Int, WebhookHealthState>,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    newSecret: String? = null,
): HTML.() -> Unit =
    {
        val slug = workspace.slug

        adminShell(
            pageTitle = "Webhooks · ${workspace.displayName}",
            activeRail = Rail.SETTINGS,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            activeAppSection = "webhooks",
        ) {
            pageBody(PageKind.WIDE) {
                adminPage(
                    "Workspaces" to "/admin",
                    slug to "/admin/workspaces/$slug",
                    "Settings" to "/admin/workspaces/$slug/settings",
                    title = "Webhooks",
                    subtitle = "Receive HTTP callbacks when security events occur. Payloads signed with HMAC-SHA256.",
                    actions = {
                        primaryLink(
                            "/admin/workspaces/$slug/settings/webhooks/new",
                            "Create endpoint",
                            "plus",
                        )
                    },
                )

                if (newSecret != null) createdSecretNotice(newSecret)

                if (endpoints.isEmpty()) {
                    emptyLine(EnglishStrings.EMPTY_WEBHOOKS)
                } else {
                    scrollingDataTable {
                        thead {
                            tr {
                                th { +EnglishStrings.COL_NAME }
                                th { +EnglishStrings.WEBHOOK_COL_HOST }
                                th { +EnglishStrings.WEBHOOK_COL_EVENTS }
                                th { +EnglishStrings.WEBHOOK_HEALTH }
                                th { +EnglishStrings.COL_STATUS }
                            }
                        }
                        tbody {
                            endpoints.forEach { ep ->
                                webhookRow(slug, ep, health[ep.id] ?: WebhookHealthState.NO_DELIVERIES)
                            }
                        }
                    }
                }
            }
        }
    }

private fun TBODY.webhookRow(
    slug: String,
    ep: WebhookEndpoint,
    health: WebhookHealthState,
) {
    val origin = webhookOrigin(ep.url)
    tr {
        td {
            a("/admin/workspaces/$slug/settings/webhooks/${ep.id}", classes = "data-table__name") {
                +ep.description.ifBlank { origin ?: EnglishStrings.OVERVIEW_WEBHOOK_THIS_ENDPOINT }
            }
        }
        td { span("data-table__meta wh-mono") { +(origin ?: "\u2014") } }
        td {
            span("data-table__meta") {
                +if (ep.events.size == 1) {
                    EnglishStrings.WEBHOOK_EVENT_COUNT_ONE
                } else {
                    EnglishStrings.WEBHOOK_EVENT_COUNT_MANY.replace("{n}", ep.events.size.toString())
                }
            }
        }
        td { webhookHealthBadge(health) }
        td {
            if (ep.enabled) {
                span("badge badge--active") { +EnglishStrings.WEBHOOK_ENABLED }
            } else {
                span("badge badge--inactive") { +EnglishStrings.WEBHOOK_DISABLED }
            }
        }
    }
}

// The signing secret of the endpoint just created, shown once.
private fun FlowContent.createdSecretNotice(newSecret: String) {
    notice(modifier = "notice--success", iconName = "check-circle") {
        p {
            +"Webhook created. "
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
        p("edit-row__hint") {
            +"Verify incoming payloads: "
            code { +"X-KotAuth-Signature: sha256=HMAC-SHA256(secret, body)" }
        }
    }
}

// ─── Create Webhook Endpoint Page ───────────────────────────────────────────

internal fun createWebhookPageImpl(
    workspace: Tenant,
    allWorkspaces: List<WorkspaceStub>,
    loggedInAs: String,
    error: String? = null,
): HTML.() -> Unit =
    {
        val slug = workspace.slug
        val totalEvents = WebhookEventType.entries.count { it.subscribable }

        adminShell(
            pageTitle = "Create endpoint · ${workspace.displayName}",
            activeRail = Rail.SETTINGS,
            allWorkspaces = allWorkspaces,
            workspaceName = workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = workspace.theme.logoUrl,
            loggedInAs = loggedInAs,
            activeAppSection = "webhooks",
        ) {
            pageBody(PageKind.FORM) {
            adminPage(
                "Workspaces" to "/admin",
                slug to "/admin/workspaces/$slug",
                "Settings" to "/admin/workspaces/$slug/settings",
                "Webhooks" to "/admin/workspaces/$slug/settings/webhooks",
                title = "Create endpoint",
                subtitle = "KotAuth will POST signed JSON payloads to your endpoint.",
                sticky = true,
                actions = {
                    button(type = ButtonType.submit, classes = "btn btn--primary") {
                        attributes["form"] = "create-webhook-form"
                        +"Create endpoint"
                    }
                },
            )

            if (error != null) {
                errorNotice(error)
            }

            // ── Endpoint details ─────────────────────────────────────
            div("ov-card") {
                h2("ov-card__section-label") { +"Endpoint details" }
                form(
                    action = "/admin/workspaces/$slug/settings/webhooks",
                    method = FormMethod.post,
                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                ) {
                    id = "create-webhook-form"

                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-url"
                            +"Target URL"
                        }
                        div {
                            input(type = InputType.url, name = "url") {
                                this.id = "field-url"
                                classes = setOf("edit-row__field")
                                placeholder = "https://your-app.example.com/webhooks/kotauth"
                                required = true
                                maxLength = "2048"
                            }
                            div("edit-row__hint") { +"Must be HTTPS for production use." }
                        }
                    }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-description"
                            +"Description"
                        }
                        input(type = InputType.text, name = "description") {
                            this.id = "field-description"
                            classes = setOf("edit-row__field")
                            placeholder = "e.g. Slack alerts integration"
                            maxLength = "256"
                        }
                    }
                }
            }

            // ── Events card ──────────────────────────────────────────
            div("ov-card") {
                h2("ov-card__section-label") { +"Events" }
                div {
                    div("chip-grid__header") {
                        span("chip-grid__header-label") { +"Select which events trigger this webhook" }
                        div("chip-grid__header-actions") {
                            span("chip-grid__count") {
                                id = "events-count"
                                +"0 / $totalEvents selected"
                            }
                            button(type = ButtonType.button) {
                                classes = setOf("chip-grid__toggle")
                                attributes["data-chips-all"] = "events-grid"
                                +"All"
                            }
                            button(type = ButtonType.button) {
                                classes = setOf("chip-grid__toggle")
                                attributes["data-chips-none"] = "events-grid"
                                +"None"
                            }
                        }
                    }
                    div("chip-grid") {
                        id = "events-grid"
                        WebhookEventType.entries.filter { it.subscribable }.forEach { event ->
                            label("scope-chip") {
                                input(type = InputType.checkBox, name = "events") {
                                    value = event.value
                                    attributes["form"] = "create-webhook-form"
                                }
                                span("scope-chip__label") { +event.value }
                            }
                        }
                    }
                }
            }
                    }
}
    }
