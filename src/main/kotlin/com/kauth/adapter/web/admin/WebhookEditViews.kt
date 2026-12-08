package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.WebhookEventType
import kotlinx.html.*

private const val EDIT_FORM_ID = "edit-webhook-form"

internal fun webhookEditPageView(page: WebhookEditPage): HTML.() -> Unit =
    {
        val slug = page.workspace.slug
        adminShell(
            pageTitle = "${EnglishStrings.WEBHOOK_EDIT_TITLE} · ${page.name}",
            activeRail = Rail.SETTINGS,
            allWorkspaces = page.allWorkspaces,
            workspaceName = page.workspace.displayName,
            workspaceSlug = slug,
            workspaceLogoUrl = page.workspace.theme.logoUrl,
            loggedInAs = page.loggedInAs,
            activeAppSection = "webhooks",
        ) {
            pageBody(PageKind.FORM) {
                adminPage(
                    EnglishStrings.ADMIN_CRUMB_WORKSPACES to "/admin",
                    slug to "/admin/workspaces/$slug",
                    EnglishStrings.ADMIN_CRUMB_SETTINGS to "/admin/workspaces/$slug/settings",
                    EnglishStrings.ADMIN_NAV_WEBHOOKS to "/admin/workspaces/$slug/settings/webhooks",
                    page.name to page.base,
                    title = EnglishStrings.WEBHOOK_EDIT_TITLE,
                    subtitle = EnglishStrings.WEBHOOK_EDIT_SUBTITLE.replace("{name}", page.name),
                    sticky = true,
                    actions = {
                        a(page.base, classes = "btn btn--ghost") { +EnglishStrings.FORM_CANCEL }
                        saveBarActions(EDIT_FORM_ID, saved = false)
                    },
                )
                if (page.error != null) errorNotice(page.error)
                endpointDetailsCard(page)
                eventsCard(page)
            }
        }
    }

private fun FlowContent.endpointDetailsCard(page: WebhookEditPage) {
    div("ov-card") {
        h2("ov-card__section-label") { +EnglishStrings.WEBHOOK_DETAILS_HEADING }
        form(
            action = "${page.base}/edit",
            method = FormMethod.post,
            encType = FormEncType.applicationXWwwFormUrlEncoded,
        ) {
            id = EDIT_FORM_ID
            attributes["data-dirty-form"] = ""
            div("edit-row") {
                label("edit-row__label") {
                    htmlFor = "field-url"
                    +EnglishStrings.WEBHOOK_FIELD_URL
                }
                div {
                    input(type = InputType.url, name = "url") {
                        id = "field-url"
                        classes = setOf("edit-row__field")
                        required = true
                        maxLength = "2048"
                        value = page.url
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
                    id = "field-description"
                    classes = setOf("edit-row__field")
                    placeholder = EnglishStrings.WEBHOOK_FIELD_DESCRIPTION_PLACEHOLDER
                    maxLength = "256"
                    value = page.description
                }
            }
        }
    }
}

// Only subscribable events are offered: a test ping is sent on request, never subscribed to.
private fun FlowContent.eventsCard(page: WebhookEditPage) {
    val offered = WebhookEventType.entries.filter { it.subscribable }
    div("ov-card") {
        h2("ov-card__section-label") { +EnglishStrings.WEBHOOK_EVENTS_HEADING }
        div("chip-grid__header") {
            span("chip-grid__header-label") { +EnglishStrings.WEBHOOK_EVENTS_PICK }
            div("chip-grid__header-actions") {
                span("chip-grid__count") {
                    id = "events-count"
                    +EnglishStrings.WEBHOOK_EVENTS_SELECTED
                        .replace("{n}", offered.count { it in page.events }.toString())
                        .replace("{total}", offered.size.toString())
                }
                button(type = ButtonType.button, classes = "chip-grid__toggle") {
                    attributes["data-chips-all"] = "events-grid"
                    +EnglishStrings.WEBHOOK_EVENTS_ALL
                }
                button(type = ButtonType.button, classes = "chip-grid__toggle") {
                    attributes["data-chips-none"] = "events-grid"
                    +EnglishStrings.WEBHOOK_EVENTS_NONE
                }
            }
        }
        div("chip-grid") {
            id = "events-grid"
            offered.forEach { event ->
                label("scope-chip") {
                    input(type = InputType.checkBox, name = "events") {
                        value = event.value
                        attributes["form"] = EDIT_FORM_ID
                        if (event in page.events) checked = true
                    }
                    span("scope-chip__label") { +event.value }
                }
            }
        }
    }
}
