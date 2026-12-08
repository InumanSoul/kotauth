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
            pageTitle = webhookPageTitle(EnglishStrings.ADMIN_NAV_WEBHOOKS, workspace),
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
                    EnglishStrings.ADMIN_CRUMB_WORKSPACES to "/admin",
                    slug to "/admin/workspaces/$slug",
                    EnglishStrings.ADMIN_CRUMB_SETTINGS to "/admin/workspaces/$slug/settings",
                    title = EnglishStrings.ADMIN_NAV_WEBHOOKS,
                    subtitle = EnglishStrings.WEBHOOKS_SUBTITLE,
                    actions = {
                        primaryLink(
                            "/admin/workspaces/$slug/settings/webhooks/new",
                            EnglishStrings.WEBHOOK_CREATE,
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
        td { span("data-table__meta wh-mono") { +(origin ?: EnglishStrings.WEBHOOK_HOST_UNKNOWN) } }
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
            +"${EnglishStrings.WEBHOOK_CREATED} ${EnglishStrings.SECRET_SHOWN_ONCE}"
        }
        div("copy-field") {
            span("copy-field__value") { +newSecret }
            button(type = ButtonType.button) {
                classes = setOf("copy-field__btn")
                attributes["data-copy"] = newSecret
                title = EnglishStrings.WEBHOOK_COPY
                inlineSvgIcon("copy", EnglishStrings.WEBHOOK_COPY)
            }
        }
        p("edit-row__hint") {
            +"${EnglishStrings.WEBHOOK_VERIFY_PAYLOADS} "
            code { +EnglishStrings.WEBHOOK_SIGNATURE_FORMAT }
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
            pageTitle = webhookPageTitle(EnglishStrings.WEBHOOK_CREATE, workspace),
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
                EnglishStrings.ADMIN_CRUMB_WORKSPACES to "/admin",
                slug to "/admin/workspaces/$slug",
                EnglishStrings.ADMIN_CRUMB_SETTINGS to "/admin/workspaces/$slug/settings",
                EnglishStrings.ADMIN_NAV_WEBHOOKS to "/admin/workspaces/$slug/settings/webhooks",
                title = EnglishStrings.WEBHOOK_CREATE,
                subtitle = EnglishStrings.WEBHOOK_CREATE_SUBTITLE,
                sticky = true,
                actions = {
                    button(type = ButtonType.submit, classes = "btn btn--primary") {
                        attributes["form"] = "create-webhook-form"
                        +EnglishStrings.WEBHOOK_CREATE
                    }
                },
            )

            if (error != null) {
                errorNotice(error)
            }

            // ── Endpoint details ─────────────────────────────────────
            div("ov-card") {
                h2("ov-card__section-label") { +EnglishStrings.WEBHOOK_DETAILS_HEADING }
                form(
                    action = "/admin/workspaces/$slug/settings/webhooks",
                    method = FormMethod.post,
                    encType = FormEncType.applicationXWwwFormUrlEncoded,
                ) {
                    id = "create-webhook-form"

                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-url"
                            +EnglishStrings.WEBHOOK_FIELD_URL
                        }
                        div {
                            input(type = InputType.url, name = "url") {
                                this.id = "field-url"
                                classes = setOf("edit-row__field")
                                placeholder = EnglishStrings.WEBHOOK_FIELD_URL_PLACEHOLDER
                                required = true
                                maxLength = "2048"
                            }
                            div("edit-row__hint") { +EnglishStrings.WEBHOOK_FIELD_URL_HINT }
                        }
                    }
                    div("edit-row") {
                        label("edit-row__label") {
                            htmlFor = "field-description"
                            +EnglishStrings.WEBHOOK_FIELD_DESCRIPTION
                        }
                        input(type = InputType.text, name = "description") {
                            this.id = "field-description"
                            classes = setOf("edit-row__field")
                            placeholder = EnglishStrings.WEBHOOK_FIELD_DESCRIPTION_PLACEHOLDER
                            maxLength = "256"
                        }
                    }
                }
            }

            // ── Events card ──────────────────────────────────────────
            div("ov-card") {
                h2("ov-card__section-label") { +EnglishStrings.WEBHOOK_EVENTS_HEADING }
                div {
                    div("chip-grid__header") {
                        span("chip-grid__header-label") { +EnglishStrings.WEBHOOK_EVENTS_PICK }
                        div("chip-grid__header-actions") {
                            span("chip-grid__count") {
                                id = "events-count"
                                +EnglishStrings.WEBHOOK_EVENTS_SELECTED.replace("{n}", "0").replace("{total}", totalEvents.toString())
                            }
                            button(type = ButtonType.button) {
                                classes = setOf("chip-grid__toggle")
                                attributes["data-chips-all"] = "events-grid"
                                +EnglishStrings.WEBHOOK_EVENTS_ALL
                            }
                            button(type = ButtonType.button) {
                                classes = setOf("chip-grid__toggle")
                                attributes["data-chips-none"] = "events-grid"
                                +EnglishStrings.WEBHOOK_EVENTS_NONE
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

private fun webhookPageTitle(
    page: String,
    workspace: Tenant,
): String = EnglishStrings.WEBHOOK_PAGE_TITLE.replace("{page}", page).replace("{workspace}", workspace.displayName)
