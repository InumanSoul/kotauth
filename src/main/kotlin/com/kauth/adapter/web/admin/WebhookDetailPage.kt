package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.model.webhookOrigin
import com.kauth.domain.service.WebhookHealth
import com.kauth.domain.service.WebhookHealthSummary
import java.time.Instant

/** Everything the webhook endpoint page shows. */
data class WebhookDetailPage(
    val workspace: Tenant,
    val endpoint: WebhookEndpoint,
    /** The newest deliveries for the chosen filter. */
    val deliveries: List<WebhookDelivery>,
    /** How many deliveries the filter matches in all. */
    val total: Int,
    /** How many deliveries the endpoint has in all, whichever filter is on. */
    val allTotal: Int,
    val failedOnly: Boolean,
    /** The newest deliveries that count toward health, newest first. */
    val recent: List<WebhookDelivery>,
    val lastSuccessAt: Instant?,
    val openId: Int?,
    val testSent: Boolean,
    val now: Instant,
    val allWorkspaces: List<WorkspaceStub>,
    val loggedInAs: String,
    /** The signing secret just issued, shown on the one page view after the redirect. */
    val newSecret: String? = null,
    /** True when [newSecret] belongs to an endpoint created a moment ago rather than a regenerated secret. */
    val justCreated: Boolean = false,
) {
    val slug: String get() = workspace.slug
    val list: String get() = "/admin/workspaces/${workspace.slug}/settings/webhooks"
    val base: String get() = "$list/${endpoint.id}"
    val health: WebhookHealthSummary by lazy { WebhookHealth.summarize(recent) }
    val name: String
        get() =
            endpoint.description.ifBlank {
                webhookOrigin(endpoint.url) ?: EnglishStrings.OVERVIEW_WEBHOOK_THIS_ENDPOINT
            }
}
