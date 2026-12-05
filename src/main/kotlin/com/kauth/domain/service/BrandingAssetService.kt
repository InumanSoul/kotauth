package com.kauth.domain.service

import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.Asset
import com.kauth.domain.model.AssetSlot
import com.kauth.domain.model.AuditActor
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.assetPath
import com.kauth.domain.model.by
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.AssetStore
import com.kauth.domain.port.AuditLogPort
import com.kauth.domain.port.ImageProcessResult
import com.kauth.domain.port.ImageProcessor
import com.kauth.domain.port.ImageRefusal
import com.kauth.domain.port.TenantRepository
import com.kauth.domain.port.TransactionRunner
import com.kauth.domain.util.sha256Hex
import java.time.Instant

const val IMAGE_UNSUPPORTED_TYPE = "Upload a PNG, JPEG or WebP image."
const val IMAGE_TOO_MANY_PIXELS = "This image is too large. Use one under 40 megapixels."
const val IMAGE_UNREADABLE = "We couldn't read this image. Try saving it as PNG or JPEG."

/**
 * Stores uploaded branding images and points the slot's URL field at them. The URL is set through
 * [WorkspaceSettingsService] and [ApplicationManagementService], so their validation, audit events and
 * release of the replaced image all apply; the stored row and the URL change commit together.
 */
class BrandingAssetService(
    private val assetStore: AssetStore,
    private val imageProcessor: ImageProcessor,
    private val tenantRepository: TenantRepository,
    private val applicationRepository: ApplicationRepository,
    private val workspaceSettingsService: WorkspaceSettingsService,
    private val applicationManagementService: ApplicationManagementService,
    private val transactionRunner: TransactionRunner,
    private val auditLog: AuditLogPort,
) {
    /** Returns the stored asset path. */
    fun uploadWorkspaceImage(
        slug: String,
        slot: AssetSlot,
        bytes: ByteArray,
        actor: AuditActor? = null,
    ): AdminResult<String> {
        if (slot == AssetSlot.APP_ICON) {
            return AdminResult.Failure(AdminError.Validation(APP_ICON_NOT_WORKSPACE_IMAGE))
        }
        val tenant = tenantRepository.findBySlug(slug) ?: return workspaceNotFound()
        return store(tenant, slot, null, bytes, actor) { path ->
            workspaceSettingsService.setThemeImage(slug, slot, path, actor)
        }
    }

    /** Returns the stored asset path. */
    fun uploadApplicationIcon(
        tenantId: TenantId,
        appId: ApplicationId,
        bytes: ByteArray,
        actor: AuditActor? = null,
    ): AdminResult<String> {
        val tenant = workspaceApplicationOwner(tenantId, appId) ?: return applicationNotFound()
        return store(tenant, AssetSlot.APP_ICON, appId, bytes, actor) { path ->
            applicationManagementService.updateApplication(appId, tenantId, iconUrl = path, actor = actor)
        }
    }

    fun removeWorkspaceImage(
        slug: String,
        slot: AssetSlot,
        actor: AuditActor? = null,
    ): AdminResult<Unit> {
        if (slot == AssetSlot.APP_ICON) {
            return AdminResult.Failure(AdminError.Validation(APP_ICON_NOT_WORKSPACE_IMAGE))
        }
        val tenant = tenantRepository.findBySlug(slug) ?: return workspaceNotFound()
        return remove(tenant, slot, null, actor) { workspaceSettingsService.setThemeImage(slug, slot, null, actor) }
    }

    fun removeApplicationIcon(
        tenantId: TenantId,
        appId: ApplicationId,
        actor: AuditActor? = null,
    ): AdminResult<Unit> {
        val tenant = workspaceApplicationOwner(tenantId, appId) ?: return applicationNotFound()
        return remove(tenant, AssetSlot.APP_ICON, appId, actor) {
            applicationManagementService.updateApplication(appId, tenantId, iconUrl = "", actor = actor)
        }
    }

    fun refusalMessage(reason: ImageRefusal): String =
        when (reason) {
            ImageRefusal.UNSUPPORTED_TYPE -> IMAGE_UNSUPPORTED_TYPE
            ImageRefusal.TOO_MANY_PIXELS -> IMAGE_TOO_MANY_PIXELS
            ImageRefusal.UNREADABLE -> IMAGE_UNREADABLE
        }

    private fun store(
        tenant: Tenant,
        slot: AssetSlot,
        appId: ApplicationId?,
        bytes: ByteArray,
        actor: AuditActor?,
        setUrl: (String) -> AdminResult<*>,
    ): AdminResult<String> {
        val processed =
            when (val result = imageProcessor.process(bytes, slot)) {
                is ImageProcessResult.Refused ->
                    return AdminResult.Failure(AdminError.Validation(refusalMessage(result.reason)))
                is ImageProcessResult.Processed -> result
            }
        val asset =
            Asset(
                tenantId = tenant.id,
                applicationId = appId,
                slot = slot,
                format = processed.format,
                sha256 = sha256Hex(processed.bytes),
                bytes = processed.bytes,
                width = processed.width,
                height = processed.height,
                createdAt = Instant.now(),
            )
        val path = assetPath(tenant.slug, asset)
        inTransaction {
            assetStore.replace(asset)
            setUrl(path)
        }?.let { return it }
        record(AuditEventType.BRANDING_IMAGE_UPLOADED, tenant, slot, appId, actor, mapOf("sha256" to asset.sha256))
        return AdminResult.Success(path)
    }

    private fun remove(
        tenant: Tenant,
        slot: AssetSlot,
        appId: ApplicationId?,
        actor: AuditActor?,
        clearUrl: () -> AdminResult<*>,
    ): AdminResult<Unit> {
        inTransaction(clearUrl)?.let { return it }
        record(AuditEventType.BRANDING_IMAGE_REMOVED, tenant, slot, appId, actor)
        return AdminResult.Success(Unit)
    }

    /** Runs [block] in one transaction, rolling it back when it returns a failure. */
    private fun inTransaction(block: () -> AdminResult<*>): AdminResult.Failure? =
        try {
            transactionRunner.runInTransaction {
                val result = block()
                if (result is AdminResult.Failure) throw RollbackSignal(result.error)
            }
            null
        } catch (signal: RollbackSignal) {
            AdminResult.Failure(signal.error)
        }

    private fun workspaceApplicationOwner(
        tenantId: TenantId,
        appId: ApplicationId,
    ): Tenant? {
        val app = applicationRepository.findById(appId)?.takeIf { it.tenantId == tenantId } ?: return null
        return tenantRepository.findById(app.tenantId)
    }

    private fun record(
        type: AuditEventType,
        tenant: Tenant,
        slot: AssetSlot,
        appId: ApplicationId?,
        actor: AuditActor?,
        extra: Map<String, String> = emptyMap(),
    ) {
        auditLog.record(
            AuditEvent(
                tenantId = tenant.id,
                userId = null,
                clientId = appId,
                eventType = type,
                ipAddress = null,
                userAgent = null,
                details = mapOf("slug" to tenant.slug, "slot" to slot.name) + extra,
            ).by(actor),
        )
    }

    private fun workspaceNotFound(): AdminResult.Failure =
        AdminResult.Failure(AdminError.NotFound("Workspace not found."))

    private fun applicationNotFound(): AdminResult.Failure =
        AdminResult.Failure(AdminError.NotFound("Application not found in this workspace."))

    private class RollbackSignal(
        val error: AdminError,
    ) : RuntimeException(error.message, null, false, false)
}
