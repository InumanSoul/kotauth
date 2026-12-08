package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.model.webhookOrigin

/** The webhook endpoint's edit page; [url], [description] and [events] are what the form shows. */
data class WebhookEditPage(
    val workspace: Tenant,
    val endpoint: WebhookEndpoint,
    val url: String = endpoint.url,
    val description: String = endpoint.description,
    val events: Set<WebhookEventType> = endpoint.events,
    val error: String? = null,
    val allWorkspaces: List<WorkspaceStub>,
    val loggedInAs: String,
) {
    val base: String get() = "/admin/workspaces/${workspace.slug}/settings/webhooks/${endpoint.id}"
    val name: String
        get() =
            endpoint.description.ifBlank {
                webhookOrigin(endpoint.url) ?: EnglishStrings.OVERVIEW_WEBHOOK_THIS_ENDPOINT
            }
}
