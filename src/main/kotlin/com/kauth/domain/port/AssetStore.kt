package com.kauth.domain.port

import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.Asset
import com.kauth.domain.model.AssetSlot
import com.kauth.domain.model.TenantId

interface AssetStore {
    /** Deletes the slot's current row and inserts [asset] atomically. */
    fun replace(asset: Asset): Asset

    fun findCurrent(
        tenantId: TenantId,
        slot: AssetSlot,
        applicationId: ApplicationId?,
    ): Asset?

    fun findByHash(
        tenantId: TenantId,
        sha256: String,
    ): Asset?

    fun deleteCurrent(
        tenantId: TenantId,
        slot: AssetSlot,
        applicationId: ApplicationId?,
    )

    fun listForTenant(tenantId: TenantId): List<Asset>
}
