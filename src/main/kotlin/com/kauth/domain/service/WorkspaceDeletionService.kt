package com.kauth.domain.service

import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.UserId
import com.kauth.domain.port.AuditLogPort
import com.kauth.domain.port.SessionRepository
import com.kauth.domain.port.TenantRepository
import com.kauth.domain.port.TransactionRunner
import java.time.Clock

/**
 * Retires a workspace. The console, the master admin API and the CLI all delete through here.
 *
 * The delete is soft: the workspace stops resolving, so every `/t/{slug}/...` route, the admin
 * API and the console answer 404, and its sessions and refresh tokens are revoked. Its rows stay,
 * audit log included, so its tamper-evident chain still verifies, and its slug stays reserved, so
 * no later workspace (created or imported) takes over its issuer.
 *
 * The event is recorded in the master workspace's log: the deleted workspace's own chain is left
 * exactly as it was.
 */
class WorkspaceDeletionService(
    private val tenantRepository: TenantRepository,
    private val sessionRepository: SessionRepository,
    private val auditLog: AuditLogPort,
    private val transactionRunner: TransactionRunner? = null,
    private val clock: Clock = Clock.systemUTC(),
    // Drops what other components cache about the workspace (CORS origins, public domains).
    private val onDeleted: (Tenant) -> Unit = {},
) {
    /** Who asked for the delete, for the audit event. */
    data class Actor(
        /** `console`, `api` or `cli`. */
        val via: String,
        /** The administrator's user id in the master workspace, when a person is signed in. */
        val userId: UserId? = null,
        val ipAddress: String? = null,
        val userAgent: String? = null,
        /** Extra audit details, such as the API key that made the call. */
        val details: Map<String, String> = emptyMap(),
    )

    data class Deleted(
        val tenant: Tenant,
        val sessionsRevoked: Int,
    )

    /**
     * Deletes the workspace [slug]. [confirmSlug] must repeat the slug exactly, the same gate as
     * the export form, so a copy-pasted request against the wrong workspace fails.
     */
    fun delete(
        slug: String,
        confirmSlug: String?,
        actor: Actor,
    ): AdminResult<Deleted> {
        if (slug == Tenant.MASTER_SLUG) {
            return AdminResult.Failure(AdminError.Validation("The master workspace cannot be deleted."))
        }
        val tenant =
            tenantRepository.findBySlug(slug)
                ?: return AdminResult.Failure(AdminError.NotFound("Workspace '$slug' not found."))
        if (confirmSlug != tenant.slug) {
            return AdminResult.Failure(
                AdminError.Validation("Type the workspace slug exactly to confirm the delete."),
            )
        }
        val master =
            tenantRepository.findBySlug(Tenant.MASTER_SLUG)
                ?: return AdminResult.Failure(AdminError.NotFound("The master workspace could not be resolved."))

        val block = {
            val now = clock.instant()
            if (!tenantRepository.softDelete(tenant.id, now)) {
                AdminResult.Failure(AdminError.NotFound("Workspace '$slug' not found."))
            } else {
                val revoked = sessionRepository.revokeAllForTenant(tenant.id, now)
                auditLog.record(
                    AuditEvent(
                        tenantId = master.id,
                        userId = actor.userId,
                        clientId = null,
                        eventType = AuditEventType.ADMIN_TENANT_DELETED,
                        ipAddress = actor.ipAddress,
                        userAgent = actor.userAgent,
                        details =
                            actor.details +
                                mapOf(
                                    "slug" to tenant.slug,
                                    "tenantId" to tenant.id.value.toString(),
                                    "displayName" to tenant.displayName,
                                    "sessionsRevoked" to revoked.toString(),
                                    "via" to actor.via,
                                ),
                        createdAt = now,
                    ),
                )
                AdminResult.Success(Deleted(tenant, revoked))
            }
        }
        val result = transactionRunner?.runInTransaction(block) ?: block()
        if (result is AdminResult.Success) onDeleted(result.value.tenant)
        return result
    }
}
