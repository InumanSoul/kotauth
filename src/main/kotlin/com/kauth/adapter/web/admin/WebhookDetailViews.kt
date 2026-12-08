package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.service.WebhookHealthState
import kotlinx.html.*

internal fun webhookDetailPageView(page: WebhookDetailPage): HTML.() -> Unit =
    {
        adminShell(
            pageTitle = "${page.name} · ${page.workspace.displayName}",
            activeRail = Rail.SETTINGS,
            allWorkspaces = page.allWorkspaces,
            workspaceName = page.workspace.displayName,
            workspaceSlug = page.slug,
            workspaceLogoUrl = page.workspace.theme.logoUrl,
            loggedInAs = page.loggedInAs,
            activeAppSection = "webhooks",
        ) {
            pageBody(PageKind.WIDE) {
                webhookDetailHeader(page)
                if (page.testSent) {
                    notice(modifier = "notice--success", iconName = "check-circle") {
                        attributes["role"] = "status"
                        span("notice__title") { +EnglishStrings.WEBHOOK_TEST_SENT }
                    }
                }
                if (page.health.state == WebhookHealthState.FAILING) {
                    WebhookDeliveryText.failingBanner(page.recent)?.let { errorNotice(it) }
                }
                div("detail-columns") {
                    div("detail-columns__main") { deliveriesCard(page) }
                    div("detail-columns__aside") {
                        healthCard(page)
                        eventsCard(page)
                        secretCard(page)
                    }
                }
            }
        }
    }

// ─── Header ─────────────────────────────────────────────────────────────────

private fun DIV.webhookDetailHeader(page: WebhookDetailPage) {
    val endpoint = page.endpoint
    adminPage(
        EnglishStrings.ADMIN_CRUMB_WORKSPACES to "/admin",
        page.slug to "/admin/workspaces/${page.slug}",
        EnglishStrings.ADMIN_CRUMB_SETTINGS to "/admin/workspaces/${page.slug}/settings",
        EnglishStrings.ADMIN_NAV_WEBHOOKS to page.list,
        title = page.name,
        titleSuffix = {
            if (endpoint.enabled) {
                span("badge badge--active") { +EnglishStrings.WEBHOOK_ENABLED }
            } else {
                span("badge badge--inactive") { +EnglishStrings.WEBHOOK_DISABLED }
            }
            webhookHealthBadge(page.health.state)
        },
        subtitleContent = { span("wh-url") { +endpoint.url } },
        actions = {
            form(action = "${page.base}/test", method = FormMethod.post, classes = "inline-form") {
                filterField(page)
                button(type = ButtonType.submit, classes = "btn btn--ghost") { +EnglishStrings.WEBHOOK_SEND_TEST }
            }
            a("${page.base}/edit", classes = "btn btn--ghost") { +EnglishStrings.WEBHOOK_EDIT }
            dropdownMenu(EnglishStrings.WEBHOOK_MORE) { webhookMoreItems(page) }
        },
    )
}

internal fun FlowOrPhrasingContent.webhookHealthBadge(state: WebhookHealthState) {
    val (modifier, label) =
        when (state) {
            WebhookHealthState.HEALTHY -> "badge--active" to EnglishStrings.WEBHOOK_HEALTH_HEALTHY
            WebhookHealthState.SOME_FAILURES -> "badge--warn" to EnglishStrings.WEBHOOK_HEALTH_SOME_FAILURES
            WebhookHealthState.FAILING -> "badge--danger" to EnglishStrings.WEBHOOK_HEALTH_FAILING
            WebhookHealthState.NO_DELIVERIES -> "badge--muted" to EnglishStrings.WEBHOOK_HEALTH_NO_DELIVERIES
        }
    span("badge $modifier") { +label }
}

private fun MenuItems.webhookMoreItems(page: WebhookDetailPage) {
    if (page.endpoint.enabled) {
        post(
            "${page.base}/toggle",
            EnglishStrings.WEBHOOK_DISABLE,
            hint = EnglishStrings.WEBHOOK_DISABLE_HINT,
            fields = mapOf("enabled" to "false"),
        )
    } else {
        post("${page.base}/toggle", EnglishStrings.WEBHOOK_ENABLE, fields = mapOf("enabled" to "true"))
    }
    divider()
    confirmPost(
        "${page.base}/delete",
        EnglishStrings.WEBHOOK_DELETE,
        message = EnglishStrings.WEBHOOK_DELETE_CONFIRM,
        submitLabel = EnglishStrings.WEBHOOK_DELETE_SUBMIT,
        cancelHref = page.base,
    )
}

// ─── Deliveries ─────────────────────────────────────────────────────────────

private fun DIV.deliveriesCard(page: WebhookDetailPage) {
    div("ov-card") {
        id = "deliveries"
        detailCardHead(EnglishStrings.WEBHOOK_DELIVERIES, page.allTotal) {
            nav("segmented") {
                attributes["aria-label"] = EnglishStrings.WEBHOOK_FILTER_LABEL
                a(page.base, classes = "segmented__item") {
                    if (!page.failedOnly) attributes["aria-current"] = "true"
                    +EnglishStrings.WEBHOOK_FILTER_ALL
                }
                a("${page.base}?f=failed", classes = "segmented__item") {
                    if (page.failedOnly) attributes["aria-current"] = "true"
                    +EnglishStrings.WEBHOOK_FILTER_FAILED
                }
            }
        }
        if (page.deliveries.isEmpty()) {
            p("detail-card__empty") {
                +if (page.failedOnly) EnglishStrings.WEBHOOK_EMPTY_FAILED else EnglishStrings.WEBHOOK_EMPTY
            }
            return@div
        }
        div("wh-deliveries") {
            div("wh-delivery__row wh-delivery__head") {
                span { +EnglishStrings.LOGS_COL_TIME }
                span { +EnglishStrings.COL_EVENT }
                span { +EnglishStrings.WEBHOOK_COL_RESULT }
                span { +EnglishStrings.WEBHOOK_COL_HTTP }
                span { +EnglishStrings.WEBHOOK_COL_ATTEMPTS }
            }
            page.deliveries.forEach { deliveryRow(page, it) }
        }
        if (page.total > page.deliveries.size) {
            p("detail-card__empty") {
                +EnglishStrings.WEBHOOK_SHOWING_NEWEST.replace("{n}", page.deliveries.size.toString())
            }
        }
    }
}

// A disclosure per delivery, so a row opens without JS; ?open= opens one after a retry.
private fun DIV.deliveryRow(
    page: WebhookDetailPage,
    d: WebhookDelivery,
) {
    val result = WebhookDeliveryText.result(d)
    details("wh-delivery") {
        id = "delivery-${d.id}"
        if (d.id == page.openId) attributes["open"] = "open"
        summary("wh-delivery__row") {
            span("wh-delivery__time") { timestamp(d.createdAt) }
            srOnly(EnglishStrings.WEBHOOK_SR_SEPARATOR)
            span("wh-mono") { +d.eventType.value }
            srOnly(EnglishStrings.WEBHOOK_SR_SEPARATOR)
            span { span("badge ${result.badge}") { +result.label } }
            srOnly(if (d.responseStatus != null) EnglishStrings.WEBHOOK_SR_HTTP else EnglishStrings.WEBHOOK_SR_SEPARATOR)
            span("wh-mono") { +(d.responseStatus?.toString() ?: "—") }
            srOnly(EnglishStrings.WEBHOOK_SR_ATTEMPT)
            span { +WebhookDeliveryText.attempts(d) }
        }
        dl("wh-delivery__detail") {
            detailRow(EnglishStrings.WEBHOOK_DETAIL_RESPONSE) { +WebhookDeliveryText.response(d) }
            d.responseSnippet?.takeIf { it.isNotEmpty() }?.let { snippet ->
                detailRow(EnglishStrings.WEBHOOK_DETAIL_BODY) { pre("wh-pre") { +snippet } }
            }
            detailRow(EnglishStrings.WEBHOOK_DETAIL_NEXT) { +WebhookDeliveryText.nextAttempt(d, page.now) }
            detailRow(EnglishStrings.WEBHOOK_DETAIL_PAYLOAD) { pre("wh-pre") { +d.payload } }
        }
        if (WebhookDeliveryText.canRetry(d)) {
            form(
                action = "${page.base}/deliveries/${d.id}/retry",
                method = FormMethod.post,
                classes = "wh-delivery__retry",
            ) {
                filterField(page)
                button(type = ButtonType.submit, classes = "btn btn--ghost btn--sm") {
                    +EnglishStrings.WEBHOOK_RETRY_NOW
                }
            }
        }
    }
}

/** Keeps the Failed filter across a retry or test event. */
private fun FORM.filterField(page: WebhookDetailPage) {
    if (page.failedOnly) hiddenInput(name = "f") { value = "failed" }
}

private fun FlowOrPhrasingContent.srOnly(text: String) {
    span("sr-only") { +text }
}

private fun DL.detailRow(
    label: String,
    value: DD.() -> Unit,
) {
    dt { +label }
    dd { value() }
}

// ─── Side column ────────────────────────────────────────────────────────────

private fun DIV.healthCard(page: WebhookDetailPage) {
    val health = page.health
    div("ov-card") {
        id = "health"
        detailCardHead(EnglishStrings.WEBHOOK_HEALTH)
        ovRowText(
            EnglishStrings.WEBHOOK_HEALTH_RECENT,
            if (health.total == 0) {
                EnglishStrings.WEBHOOK_HEALTH_NO_DELIVERIES
            } else {
                EnglishStrings.WEBHOOK_HEALTH_COUNTS
                    .replace("{d}", health.delivered.toString())
                    .replace("{n}", health.notDelivered.toString())
            },
        )
        ovRow(EnglishStrings.WEBHOOK_LAST_SUCCESS) { timestampOr(page.lastSuccessAt, EnglishStrings.WEBHOOK_NEVER) }
        ovRowText(
            EnglishStrings.WEBHOOK_LAST_ERROR,
            health.lastError?.let(WebhookDeliveryText::lastError) ?: EnglishStrings.WEBHOOK_NONE,
        )
    }
}

private fun DIV.eventsCard(page: WebhookDetailPage) {
    div("ov-card") {
        id = "events"
        detailCardHead(EnglishStrings.WEBHOOK_EVENTS_HERE) {
            a("${page.base}/edit", classes = "btn btn--ghost btn--sm") { +EnglishStrings.WEBHOOK_CHANGE }
        }
        div("detail-card__body wh-events") {
            page.endpoint.events
                .map { it.value }
                .sorted()
                .forEach { span("badge badge--muted wh-mono") { +it } }
        }
    }
}

private fun DIV.secretCard(page: WebhookDetailPage) {
    val endpoint = page.endpoint
    div("ov-card secret-card") {
        id = "signing-secret"
        detailCardHead(EnglishStrings.WEBHOOK_SECRET)
        secretRegenerateDisclosure(
            action = "${page.base}/regenerate-secret",
            cancelHref = page.base,
            warning = EnglishStrings.WEBHOOK_SECRET_REGENERATE_WARNING,
        )
        val secret = page.newSecret
        if (secret != null) {
            if (page.justCreated) {
                p("detail-card__body wh-secret__help") { +EnglishStrings.WEBHOOK_CREATED }
            }
            newSecretBlock(
                secret,
                if (page.justCreated) EnglishStrings.WEBHOOK_SECRET else EnglishStrings.WEBHOOK_SECRET_NEW_LABEL,
            )
            p("detail-card__body wh-secret__help") { +EnglishStrings.WEBHOOK_SECRET_SIGNATURE_HELP }
        } else {
            maskedSecret(EnglishStrings.WEBHOOK_SECRET_MASKED_LABEL)
            p("detail-card__body wh-secret__help") { +EnglishStrings.WEBHOOK_SECRET_HELP }
        }
        val expiresAt = endpoint.previousSecretExpiresAt
        if (endpoint.previousSecret != null && expiresAt != null && expiresAt.isAfter(page.now)) {
            // Split before filling in, so the time renders as a <time> element.
            val (before, after) = EnglishStrings.WEBHOOK_SECRET_OVERLAP.split("{time}", limit = 2)
            p("detail-card__body wh-secret__help") {
                +before
                timestamp(expiresAt)
                +after
            }
        }
    }
}
