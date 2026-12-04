package com.kauth.fakes

import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.Asset
import com.kauth.domain.model.AssetSlot
import com.kauth.domain.model.TenantId
import com.kauth.domain.port.AssetStore

class FakeAssetStore :
    AssetStore,
    SnapshotableFake {
    private data class Key(
        val tenantId: TenantId,
        val slot: AssetSlot,
        val applicationId: ApplicationId?,
    )

    private val store = linkedMapOf<Key, Asset>()
    private var nextId = 1L

    override fun replace(asset: Asset): Asset {
        val saved = asset.copy(id = nextId++)
        store[Key(asset.tenantId, asset.slot, asset.applicationId)] = saved
        return saved
    }

    override fun findCurrent(
        tenantId: TenantId,
        slot: AssetSlot,
        applicationId: ApplicationId?,
    ): Asset? = store[Key(tenantId, slot, applicationId)]

    override fun findByHash(
        tenantId: TenantId,
        sha256: String,
    ): Asset? = store.values.firstOrNull { it.tenantId == tenantId && it.sha256 == sha256 }

    override fun deleteCurrent(
        tenantId: TenantId,
        slot: AssetSlot,
        applicationId: ApplicationId?,
    ) {
        store.remove(Key(tenantId, slot, applicationId))
    }

    override fun listForTenant(tenantId: TenantId): List<Asset> = store.values.filter { it.tenantId == tenantId }

    /** Every stored asset across all tenants, for asserting nothing was written. */
    fun all(): List<Asset> = store.values.toList()

    override fun snapshot(): FakeRestore {
        val copy = LinkedHashMap(store)
        val idCopy = nextId
        return FakeRestore {
            store.clear()
            store.putAll(copy)
            nextId = idCopy
        }
    }
}
