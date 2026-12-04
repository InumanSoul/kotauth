package com.kauth.domain.service

import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.Asset
import com.kauth.domain.model.AssetBackup
import com.kauth.domain.model.AssetSlot
import com.kauth.domain.model.IMAGE_MAX_BYTES
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.assetPath
import com.kauth.domain.model.isAssetPath
import com.kauth.domain.port.AssetStore
import com.kauth.domain.port.ImageProcessResult
import com.kauth.domain.port.ImageProcessor
import com.kauth.domain.util.sha256Hex
import java.time.Instant
import java.util.Base64

/** Carries a workspace's uploaded images through a backup; with no store wired, a backup carries none. */
class BackupAssets(
    private val assetStore: AssetStore?,
    private val imageProcessor: ImageProcessor? = null,
) {
    fun export(
        tenantId: TenantId,
        applications: List<Application>,
    ): List<AssetBackup> {
        val store = assetStore ?: return emptyList()
        val clientIdByPk = applications.associate { it.id to it.clientId }
        return store.listForTenant(tenantId).mapNotNull { asset ->
            val clientId = asset.applicationId?.let { clientIdByPk[it] ?: return@mapNotNull null }
            AssetBackup(
                slot = asset.slot,
                applicationClientId = clientId,
                sha256 = asset.sha256,
                width = asset.width,
                height = asset.height,
                dataBase64 = Base64.getEncoder().encodeToString(asset.bytes),
            )
        }
    }

    /**
     * Verifies and re-processes every image for [tenant]; throws [IllegalStateException] on a bad one so the
     * importer's transaction rolls back. Nothing is stored until the returned [ImportedAssets] is asked to.
     */
    fun prepareImport(
        backups: List<AssetBackup>,
        sourceSlug: String,
        tenant: Tenant,
    ): ImportedAssets {
        backups
            .groupBy { it.slot to it.applicationClientId }
            .filterValues { it.size > 1 }
            .keys
            .firstOrNull()
            ?.let { (slot, clientId) ->
                error("Backup import rejected: it carries more than one ${label(slot, clientId)}.")
            }
        val store = assetStore
        val processor = imageProcessor
        if (store == null || processor == null) return ImportedAssets(sourceSlug, emptyList(), null)
        return ImportedAssets(sourceSlug, backups.map { prepare(it, tenant, processor) }, store)
    }

    private fun prepare(
        backup: AssetBackup,
        tenant: Tenant,
        processor: ImageProcessor,
    ): PreparedAsset {
        val label = label(backup.slot, backup.applicationClientId)
        if (backup.dataBase64.length > MAX_ENCODED_LENGTH) {
            error("Backup import rejected: the $label is larger than $IMAGE_MAX_BYTES bytes.")
        }
        val bytes =
            runCatching { Base64.getDecoder().decode(backup.dataBase64) }
                .getOrElse { error("Backup import rejected: the $label is not valid base64.") }
        if (sha256Hex(bytes) != backup.sha256) {
            error("Backup import rejected: the $label does not match its recorded SHA-256.")
        }
        val processed =
            when (val result = processor.process(bytes, backup.slot)) {
                is ImageProcessResult.Refused ->
                    error("Backup import rejected: the $label could not be processed (${result.reason}).")
                is ImageProcessResult.Processed -> result
            }
        val asset =
            Asset(
                tenantId = tenant.id,
                applicationId = null,
                slot = backup.slot,
                format = processed.format,
                sha256 = sha256Hex(processed.bytes),
                bytes = processed.bytes,
                width = processed.width,
                height = processed.height,
                createdAt = Instant.now(),
            )
        return PreparedAsset(backup.sha256, backup.applicationClientId, asset, assetPath(tenant.slug, asset))
    }

    private fun label(
        slot: AssetSlot,
        clientId: String?,
    ): String = clientId?.let { "$slot image of application '$it'" } ?: "$slot image"
}

// Base64 length of an image of exactly IMAGE_MAX_BYTES, so the size is checked before decoding.
private const val MAX_ENCODED_LENGTH = (IMAGE_MAX_BYTES + 2) / 3 * 4

class PreparedAsset(
    val sourceSha256: String,
    val applicationClientId: String?,
    val asset: Asset,
    val path: String,
)

class ImportedAssets(
    private val sourceSlug: String,
    private val prepared: List<PreparedAsset>,
    private val assetStore: AssetStore?,
) {
    private val cleared = mutableListOf<String>()
    private val pathBySourceHash = prepared.associate { it.sourceSha256 to it.path }

    /** URLs that pointed at an image the backup did not carry, and were cleared. */
    val clearedImageUrls: List<String> get() = cleared.toList()

    /** Maps a source workspace's asset path to the new one; any other asset path is cleared and noted. */
    fun rewrite(
        url: String?,
        field: String,
    ): String? {
        if (url == null || !isAssetPath(url)) return url
        val hash = url.substringAfterLast('/').substringBefore('.')
        val rewritten = pathBySourceHash[hash]?.takeIf { url.startsWith("/t/$sourceSlug/assets/") }
        if (rewritten == null) cleared += "$field: $url"
        return rewritten
    }

    /** Clears an asset path from a field that never holds one, noting it; any other URL is kept. */
    fun clearAssetPath(
        url: String?,
        field: String,
    ): String? {
        if (url == null || !isAssetPath(url)) return url
        cleared += "$field: $url"
        return null
    }

    fun storeWorkspaceImages() {
        val store = assetStore ?: return
        prepared.filter { it.applicationClientId == null }.forEach { store.replace(it.asset) }
    }

    /** Icons of applications absent from [appPkByClientId] are dropped with them. */
    fun storeApplicationIcons(appPkByClientId: Map<String, ApplicationId>) {
        val store = assetStore ?: return
        prepared.forEach { p ->
            val appId = p.applicationClientId?.let { appPkByClientId[it] } ?: return@forEach
            store.replace(p.asset.copy(applicationId = appId))
        }
    }
}
