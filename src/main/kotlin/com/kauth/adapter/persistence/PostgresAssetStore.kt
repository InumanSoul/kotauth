package com.kauth.adapter.persistence

import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.Asset
import com.kauth.domain.model.AssetFormat
import com.kauth.domain.model.AssetSlot
import com.kauth.domain.model.TenantId
import com.kauth.domain.port.AssetStore
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.ZoneOffset

class PostgresAssetStore : AssetStore {
    override fun replace(asset: Asset): Asset =
        transaction {
            AssetsTable.deleteWhere { slotMatches(asset.tenantId, asset.slot, asset.applicationId) }
            val newId =
                AssetsTable.insert {
                    it[tenantId] = asset.tenantId.value
                    it[applicationId] = asset.applicationId?.value
                    it[slot] = asset.slot.name
                    it[contentType] = asset.format.contentType
                    it[sha256] = asset.sha256
                    it[bytes] = asset.bytes
                    it[width] = asset.width
                    it[height] = asset.height
                    it[createdAt] = asset.createdAt.atOffset(ZoneOffset.UTC)
                }[AssetsTable.id]
            asset.copy(id = newId)
        }

    override fun findCurrent(
        tenantId: TenantId,
        slot: AssetSlot,
        applicationId: ApplicationId?,
    ): Asset? =
        transaction {
            AssetsTable
                .selectAll()
                .where { slotMatches(tenantId, slot, applicationId) }
                .singleOrNull()
                ?.toAsset()
        }

    override fun findByHash(
        tenantId: TenantId,
        sha256: String,
    ): Asset? =
        transaction {
            AssetsTable
                .selectAll()
                .where { (AssetsTable.tenantId eq tenantId.value) and (AssetsTable.sha256 eq sha256) }
                .orderBy(AssetsTable.id)
                .limit(1)
                .singleOrNull()
                ?.toAsset()
        }

    override fun deleteCurrent(
        tenantId: TenantId,
        slot: AssetSlot,
        applicationId: ApplicationId?,
    ) {
        transaction { AssetsTable.deleteWhere { slotMatches(tenantId, slot, applicationId) } }
    }

    override fun listForTenant(tenantId: TenantId): List<Asset> =
        transaction {
            AssetsTable
                .selectAll()
                .where { AssetsTable.tenantId eq tenantId.value }
                .orderBy(AssetsTable.id)
                .map { it.toAsset() }
        }

    private fun slotMatches(
        tenantId: TenantId,
        slot: AssetSlot,
        applicationId: ApplicationId?,
    ): Op<Boolean> {
        val owner =
            if (applicationId == null) {
                AssetsTable.applicationId.isNull()
            } else {
                AssetsTable.applicationId eq applicationId.value
            }
        return (AssetsTable.tenantId eq tenantId.value) and (AssetsTable.slot eq slot.name) and owner
    }

    private fun ResultRow.toAsset() =
        Asset(
            id = this[AssetsTable.id],
            tenantId = TenantId(this[AssetsTable.tenantId]),
            applicationId = this[AssetsTable.applicationId]?.let { ApplicationId(it) },
            slot = AssetSlot.valueOf(this[AssetsTable.slot]),
            format = AssetFormat.entries.first { it.contentType == this[AssetsTable.contentType] },
            sha256 = this[AssetsTable.sha256],
            bytes = this[AssetsTable.bytes],
            width = this[AssetsTable.width],
            height = this[AssetsTable.height],
            createdAt = this[AssetsTable.createdAt].toInstant(),
        )
}
