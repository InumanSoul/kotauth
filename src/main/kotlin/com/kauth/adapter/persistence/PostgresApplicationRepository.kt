package com.kauth.adapter.persistence

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.TenantId
import com.kauth.domain.port.ApplicationRepository
import org.jetbrains.exposed.v1.core.*
import org.jetbrains.exposed.v1.jdbc.*
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

/**
 * Persistence adapter — implements ApplicationRepository using PostgreSQL + Exposed.
 *
 * Reads from ClientsTable + ClientRedirectUrisTable (V2 migration schema).
 * Follows the same pattern as PostgresTenantRepository.
 */
class PostgresApplicationRepository : ApplicationRepository {
    override fun findByTenantId(tenantId: TenantId): List<Application> =
        transaction {
            val rows =
                ClientsTable
                    .selectAll()
                    .where { (ClientsTable.tenantId eq tenantId.value) and (ClientsTable.isDeleted eq false) }
                    .orderBy(ClientsTable.id)
                    .toList()

            val clientPks = rows.map { it[ClientsTable.id] }
            val urisByClientPk = urisForClientPks(clientPks)
            val grantsByClientPk = grantsForClientPks(clientPks)

            rows.map { row ->
                val pk = row[ClientsTable.id]
                row.toApplication(urisByClientPk[pk].orEmpty(), grantsByClientPk[pk].orEmpty())
            }
        }

    override fun findByClientId(
        tenantId: TenantId,
        clientId: String,
    ): Application? =
        transaction {
            val row =
                ClientsTable
                    .selectAll()
                    .where {
                        (ClientsTable.tenantId eq tenantId.value) and
                            (ClientsTable.clientId eq clientId) and
                            (ClientsTable.isDeleted eq false)
                    }.singleOrNull() ?: return@transaction null
            val uris = urisForClientPk(row[ClientsTable.id])
            row.toApplication(uris, grantsForClientPk(row[ClientsTable.id]))
        }

    override fun findById(id: ApplicationId): Application? =
        transaction {
            val row =
                ClientsTable
                    .selectAll()
                    .where { (ClientsTable.id eq id.value) and (ClientsTable.isDeleted eq false) }
                    .singleOrNull() ?: return@transaction null
            val uris = urisForClientPk(row[ClientsTable.id])
            row.toApplication(uris, grantsForClientPk(row[ClientsTable.id]))
        }

    override fun findClientSecretHash(clientPk: ApplicationId): String? =
        transaction {
            ClientsTable
                .selectAll()
                .where { ClientsTable.id eq clientPk.value }
                .map { it[ClientsTable.clientSecretHash] }
                .singleOrNull()
        }

    override fun setClientSecretHash(
        clientPk: ApplicationId,
        secretHash: String,
    ) = transaction {
        ClientsTable.update({ ClientsTable.id eq clientPk.value }) {
            it[clientSecretHash] = secretHash
        }
        Unit
    }

    override fun existsByClientId(
        tenantId: TenantId,
        clientId: String,
    ): Boolean =
        transaction {
            ClientsTable
                .selectAll()
                .where { (ClientsTable.tenantId eq tenantId.value) and (ClientsTable.clientId eq clientId) }
                .count() > 0
        }

    override fun create(
        tenantId: TenantId,
        clientId: String,
        name: String,
        description: String?,
        accessType: String,
        redirectUris: List<String>,
        grantTypes: Set<GrantType>,
        clientSecretHash: String?,
        audience: String?,
        consentRequired: Boolean,
        loginTagline: String?,
        brandColor: String?,
        launcherUrl: String?,
        iconUrl: String?,
    ): Application =
        transaction {
            val insertedPk =
                ClientsTable.insert {
                    it[ClientsTable.tenantId] = tenantId.value
                    it[ClientsTable.clientId] = clientId
                    it[ClientsTable.name] = name
                    it[ClientsTable.description] = description
                    it[ClientsTable.accessType] = AccessType.fromValue(accessType)
                    it[ClientsTable.clientSecretHash] = clientSecretHash
                    it[ClientsTable.audience] = audience
                    it[ClientsTable.consentRequired] = consentRequired
                    it[ClientsTable.loginTagline] = loginTagline
                    it[ClientsTable.brandColor] = brandColor
                    it[ClientsTable.launcherUrl] = launcherUrl
                    it[ClientsTable.iconUrl] = iconUrl
                } get ClientsTable.id

            if (redirectUris.isNotEmpty()) {
                ClientRedirectUrisTable.batchInsert(redirectUris) { uri ->
                    this[ClientRedirectUrisTable.clientId] = insertedPk
                    this[ClientRedirectUrisTable.uri] = uri
                }
            }
            replaceGrantsForClientPk(insertedPk, grantTypes)

            val row = ClientsTable.selectAll().where { ClientsTable.id eq insertedPk }.single()
            val uris = urisForClientPk(insertedPk)
            row.toApplication(uris, grantsForClientPk(insertedPk))
        }

    override fun update(
        appId: ApplicationId,
        name: String,
        description: String?,
        accessType: String,
        redirectUris: List<String>,
        grantTypes: Set<GrantType>,
        launcherUrl: String?,
        iconUrl: String?,
        launcherVisible: Boolean,
        launcherDisplayOrder: Int,
        audience: String?,
        tokenExpiryOverride: Int?,
        consentRequired: Boolean,
        loginTagline: String?,
        brandColor: String?,
    ): Application =
        transaction {
            ClientsTable.update({ ClientsTable.id eq appId.value }) {
                it[ClientsTable.name] = name
                it[ClientsTable.description] = description
                it[ClientsTable.accessType] = AccessType.fromValue(accessType)
                it[ClientsTable.launcherUrl] = launcherUrl
                it[ClientsTable.iconUrl] = iconUrl
                it[ClientsTable.launcherVisible] = launcherVisible
                it[ClientsTable.launcherDisplayOrder] = launcherDisplayOrder
                it[ClientsTable.audience] = audience
                it[ClientsTable.tokenExpiryOverride] = tokenExpiryOverride
                it[ClientsTable.consentRequired] = consentRequired
                it[ClientsTable.loginTagline] = loginTagline
                it[ClientsTable.brandColor] = brandColor
            }
            // Replace all redirect URIs atomically
            ClientRedirectUrisTable.deleteWhere { ClientRedirectUrisTable.clientId eq appId.value }
            if (redirectUris.isNotEmpty()) {
                ClientRedirectUrisTable.batchInsert(redirectUris) { uri ->
                    this[ClientRedirectUrisTable.clientId] = appId.value
                    this[ClientRedirectUrisTable.uri] = uri
                }
            }
            replaceGrantsForClientPk(appId.value, grantTypes)
            val row = ClientsTable.selectAll().where { ClientsTable.id eq appId.value }.single()
            row.toApplication(urisForClientPk(appId.value), grantsForClientPk(appId.value))
        }

    override fun setEnabled(
        appId: ApplicationId,
        enabled: Boolean,
    ) = transaction {
        ClientsTable.update({ ClientsTable.id eq appId.value }) {
            it[ClientsTable.enabled] = enabled
        }
        Unit
    }

    override fun softDelete(appId: ApplicationId): Boolean =
        transaction {
            ClientsTable
                .update({ ClientsTable.id eq appId.value }) {
                    it[isDeleted] = true
                } > 0
        }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private fun urisForClientPk(clientPk: Int): List<String> =
        ClientRedirectUrisTable
            .selectAll()
            .where { ClientRedirectUrisTable.clientId eq clientPk }
            .map { it[ClientRedirectUrisTable.uri] }

    private fun grantsForClientPk(clientPk: Int): Set<GrantType> =
        ClientGrantTypesTable
            .selectAll()
            .where { ClientGrantTypesTable.clientId eq clientPk }
            .mapNotNull { GrantType.fromValue(it[ClientGrantTypesTable.grantType]) }
            .toSet()

    /** Batched form of [urisForClientPk] for list endpoints — one query for all client PKs. */
    private fun urisForClientPks(clientPks: List<Int>): Map<Int, List<String>> {
        if (clientPks.isEmpty()) return emptyMap()
        return ClientRedirectUrisTable
            .selectAll()
            .where { ClientRedirectUrisTable.clientId inList clientPks }
            .orderBy(ClientRedirectUrisTable.id)
            .groupBy({ it[ClientRedirectUrisTable.clientId] }) { it[ClientRedirectUrisTable.uri] }
    }

    /** Batched form of [grantsForClientPk] for list endpoints — one query for all client PKs. */
    private fun grantsForClientPks(clientPks: List<Int>): Map<Int, Set<GrantType>> {
        if (clientPks.isEmpty()) return emptyMap()
        return ClientGrantTypesTable
            .selectAll()
            .where { ClientGrantTypesTable.clientId inList clientPks }
            .mapNotNull { row ->
                val grant = GrantType.fromValue(row[ClientGrantTypesTable.grantType]) ?: return@mapNotNull null
                row[ClientGrantTypesTable.clientId] to grant
            }.groupBy({ it.first }) { it.second }
            .mapValues { it.value.toSet() }
    }

    private fun replaceGrantsForClientPk(
        clientPk: Int,
        grantTypes: Set<GrantType>,
    ) {
        ClientGrantTypesTable.deleteWhere { ClientGrantTypesTable.clientId eq clientPk }
        if (grantTypes.isNotEmpty()) {
            ClientGrantTypesTable.batchInsert(grantTypes) { grant ->
                this[ClientGrantTypesTable.clientId] = clientPk
                this[ClientGrantTypesTable.grantType] = grant.value
            }
        }
    }

    private fun ResultRow.toApplication(
        uris: List<String> = emptyList(),
        grantTypes: Set<GrantType> = emptySet(),
    ): Application =
        Application(
            id = ApplicationId(this[ClientsTable.id]),
            tenantId = TenantId(this[ClientsTable.tenantId]),
            clientId = this[ClientsTable.clientId],
            name = this[ClientsTable.name],
            description = this[ClientsTable.description],
            accessType = this[ClientsTable.accessType],
            enabled = this[ClientsTable.enabled],
            redirectUris = uris,
            grantTypes = grantTypes,
            tokenExpiryOverride = this[ClientsTable.tokenExpiryOverride],
            launcherUrl = this[ClientsTable.launcherUrl],
            iconUrl = this[ClientsTable.iconUrl],
            launcherVisible = this[ClientsTable.launcherVisible],
            launcherDisplayOrder = this[ClientsTable.launcherDisplayOrder],
            audience = this[ClientsTable.audience],
            consentRequired = this[ClientsTable.consentRequired],
            loginTagline = this[ClientsTable.loginTagline],
            brandColor = this[ClientsTable.brandColor],
        )
}
