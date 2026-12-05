package com.kauth.domain.service

import com.kauth.domain.model.AuditActor
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.BOT_CHECK_KEY_MAX_LENGTH
import com.kauth.domain.model.BotCheckPatch
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.by
import com.kauth.domain.port.AuditLogPort
import com.kauth.domain.port.TenantRepository

/** Changes a workspace's register-page bot check, for the console and the API alike. */
class BotCheckSettingsService(
    private val tenantRepository: TenantRepository,
    private val auditLog: AuditLogPort,
) {
    fun update(
        tenantId: TenantId,
        patch: BotCheckPatch,
        actor: AuditActor? = null,
    ): AdminResult<Tenant> {
        val tenant =
            tenantRepository.findById(tenantId)
                ?: return AdminResult.Failure(AdminError.NotFound("Workspace not found."))
        val current = tenant.botCheck
        val siteKey = if (patch.siteKey == null) current.siteKey else patch.siteKey.trim().ifEmpty { null }
        val newSecret = patch.secretKey?.trim()?.takeIf { it.isNotEmpty() }
        if ((siteKey?.length ?: 0) > BOT_CHECK_KEY_MAX_LENGTH || (newSecret?.length ?: 0) > BOT_CHECK_KEY_MAX_LENGTH) {
            return AdminResult.Failure(
                AdminError.Validation("Bot check keys are at most $BOT_CHECK_KEY_MAX_LENGTH characters."),
            )
        }
        val updated =
            current.copy(
                enabled = patch.enabled ?: current.enabled,
                provider = patch.provider ?: current.provider,
                siteKey = siteKey,
                secretKey = newSecret ?: current.secretKey,
                secretUnreadable = current.secretUnreadable && newSecret == null,
                failOpen = patch.failOpen ?: current.failOpen,
            )
        if (updated.enabled && !updated.isConfigured) {
            return AdminResult.Failure(
                AdminError.Validation("The bot check needs a site key and a secret key before it can be turned on."),
            )
        }
        if (updated == current) return AdminResult.Success(tenant)

        val saved = tenantRepository.update(tenant.copy(botCheck = updated))
        auditLog.record(
            AuditEvent(
                tenantId = tenant.id,
                userId = null,
                clientId = null,
                eventType = AuditEventType.ADMIN_BOT_CHECK_UPDATED,
                ipAddress = null,
                userAgent = null,
                details =
                    mapOf(
                        "enabled" to updated.enabled.toString(),
                        "provider" to updated.provider.name,
                        "failOpen" to updated.failOpen.toString(),
                        "secretKeyChanged" to (newSecret != null && newSecret != current.secretKey).toString(),
                    ),
            ).by(actor),
        )
        return AdminResult.Success(saved)
    }
}
