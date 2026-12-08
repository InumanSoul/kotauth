package com.kauth.domain.service

import com.kauth.domain.model.AuditActor
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.model.WebhookEventType
import com.kauth.domain.model.by
import com.kauth.domain.model.webhookOrigin
import com.kauth.domain.port.AuditLogPort
import com.kauth.domain.port.WebhookEndpointRepository
import com.kauth.domain.port.WebhookSenderPort
import com.kauth.domain.util.SecureTokens
import java.time.Instant

/**
 * Manages a workspace's webhook endpoints and audits every change with its actor. An endpoint is named in the
 * audit log by id, description and origin; its full URL and secrets never are.
 */
class WebhookEndpointService(
    private val endpoints: WebhookEndpointRepository,
    private val auditLog: AuditLogPort,
    private val sender: WebhookSenderPort,
    private val clock: () -> Instant = Instant::now,
) {
    fun list(tenantId: TenantId): List<WebhookEndpoint> = endpoints.findByTenantId(tenantId)

    fun find(
        tenantId: TenantId,
        id: Int,
    ): WebhookEndpoint? = endpoints.findById(id, tenantId)

    /** Registers an endpoint; [WebhookResult.Success] carries its signing secret, shown once. */
    fun create(
        tenantId: TenantId,
        url: String,
        events: Set<WebhookEventType>,
        description: String = "",
        actor: AuditActor? = null,
    ): WebhookResult {
        (urlError(url) ?: descriptionError(description))?.let { return WebhookResult.Failure(it) }
        val secret = generateSecret()
        val saved =
            endpoints.save(
                WebhookEndpoint(
                    tenantId = tenantId,
                    url = url,
                    secret = secret,
                    events = events,
                    description = description,
                ),
            )
        recordAction(tenantId, saved, AuditEventType.ADMIN_WEBHOOK_CREATED, actor)
        return WebhookResult.Success(saved, plaintextSecret = secret)
    }

    /** Changes the URL, events and description; the secrets and the enabled flag stay, even if changed meanwhile. */
    fun update(
        tenantId: TenantId,
        id: Int,
        url: String,
        events: Set<WebhookEventType>,
        description: String,
        actor: AuditActor?,
    ): WebhookEndpointResult {
        val existing = endpoints.findById(id, tenantId) ?: return WebhookEndpointResult.NotFound
        (urlError(url) ?: descriptionError(description))?.let { return WebhookEndpointResult.Invalid(it) }
        if (events.isEmpty()) return WebhookEndpointResult.Invalid("Choose at least one event.")
        val updated = existing.copy(url = url, events = events, description = description)
        endpoints.update(updated)
        recordAction(
            tenantId,
            updated,
            AuditEventType.ADMIN_WEBHOOK_UPDATED,
            actor,
            mapOf("events" to events.map { it.value }.sorted().joinToString(",")),
        )
        return WebhookEndpointResult.Success(updated)
    }

    /** Enables or disables the endpoint; asking for the state it is already in changes and records nothing. */
    fun setEnabled(
        tenantId: TenantId,
        id: Int,
        enabled: Boolean,
        actor: AuditActor?,
    ): WebhookEndpointResult {
        val existing = endpoints.findById(id, tenantId) ?: return WebhookEndpointResult.NotFound
        if (existing.enabled == enabled) return WebhookEndpointResult.Success(existing)
        endpoints.setEnabled(id, tenantId, enabled)
        val type = if (enabled) AuditEventType.ADMIN_WEBHOOK_ENABLED else AuditEventType.ADMIN_WEBHOOK_DISABLED
        val updated = existing.copy(enabled = enabled)
        recordAction(tenantId, updated, type, actor)
        return WebhookEndpointResult.Success(updated)
    }

    fun delete(
        tenantId: TenantId,
        id: Int,
        actor: AuditActor?,
    ): WebhookEndpointResult {
        val existing = endpoints.findById(id, tenantId) ?: return WebhookEndpointResult.NotFound
        endpoints.delete(id, tenantId)
        recordAction(tenantId, existing, AuditEventType.ADMIN_WEBHOOK_DELETED, actor)
        return WebhookEndpointResult.Success(existing)
    }

    /**
     * Issues a new signing secret. The replaced one keeps signing for [WebhookService.SECRET_OVERLAP]; an older
     * previous secret stops at once.
     */
    fun regenerateSecret(
        tenantId: TenantId,
        id: Int,
        actor: AuditActor?,
    ): WebhookSecretResult {
        endpoints.findById(id, tenantId) ?: return WebhookSecretResult.NotFound
        val secret = generateSecret()
        if (!endpoints.rotateSecret(id, tenantId, secret, clock().plus(WebhookService.SECRET_OVERLAP))) {
            return WebhookSecretResult.NotFound
        }
        val rotated = endpoints.findById(id, tenantId) ?: return WebhookSecretResult.NotFound
        recordAction(tenantId, rotated, AuditEventType.ADMIN_WEBHOOK_SECRET_REGENERATED, actor)
        return WebhookSecretResult.Success(rotated, plaintextSecret = secret)
    }

    /** Records [type] against [endpoint], named by id, description and origin, plus [extra] details. */
    fun recordAction(
        tenantId: TenantId,
        endpoint: WebhookEndpoint,
        type: AuditEventType,
        actor: AuditActor?,
        extra: Map<String, String> = emptyMap(),
    ) {
        val subject =
            buildMap {
                endpoint.id?.let { put("endpointId", it.toString()) }
                if (endpoint.description.isNotBlank()) put("description", endpoint.description)
                webhookOrigin(endpoint.url)?.let { put("host", it) }
            }
        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = null,
                clientId = null,
                eventType = type,
                ipAddress = null,
                userAgent = null,
                details = subject + extra,
            ).by(actor),
        )
    }

    private fun urlError(url: String): String? =
        when {
            url.isBlank() -> "URL cannot be blank."
            !url.startsWith("http://") && !url.startsWith("https://") -> "URL must start with http:// or https://."
            url.length > MAX_URL_LENGTH -> "URL must be 2048 characters or fewer."
            else -> sender.refusalFor(url)
        }

    private fun descriptionError(description: String): String? =
        "Description must be $MAX_DESCRIPTION_LENGTH characters or fewer."
            .takeIf { description.length > MAX_DESCRIPTION_LENGTH }

    private fun generateSecret(): String = SecureTokens.randomHex(SECRET_BYTES)

    private companion object {
        const val MAX_URL_LENGTH = 2048
        const val MAX_DESCRIPTION_LENGTH = 256
        const val SECRET_BYTES = 32
    }
}

sealed interface WebhookEndpointResult {
    data class Success(
        val endpoint: WebhookEndpoint,
    ) : WebhookEndpointResult

    data object NotFound : WebhookEndpointResult

    data class Invalid(
        val error: String,
    ) : WebhookEndpointResult
}

sealed interface WebhookSecretResult {
    data class Success(
        val endpoint: WebhookEndpoint,
        /** The new signing secret, shown once. */
        val plaintextSecret: String,
    ) : WebhookSecretResult

    data object NotFound : WebhookSecretResult
}

sealed class WebhookResult {
    data class Success(
        val endpoint: WebhookEndpoint,
        /** The signing secret, shown once. */
        val plaintextSecret: String,
    ) : WebhookResult()

    data class Failure(
        val error: String,
    ) : WebhookResult()
}
