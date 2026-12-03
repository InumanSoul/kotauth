package com.kauth.adapter.persistence

import com.kauth.domain.model.AccessType
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.*
import org.postgresql.util.PGobject

/**
 * Exposed ORM mapping for the 'clients' and 'client_redirect_uris' tables
 * created by V2 migration.
 *
 * Full client CRUD is wired up in the admin console.
 * Defined here so the schema is represented in code alongside the SQL.
 */
object ClientsTable : Table("clients") {
    val id = integer("id").autoIncrement()
    val tenantId = integer("tenant_id") references TenantsTable.id
    val clientId = varchar("client_id", 100)
    val clientSecretHash = varchar("client_secret_hash", 128).nullable()
    val name = varchar("name", 100)
    val description = text("description").nullable()
    val accessType =
        customEnumeration(
            name = "access_type",
            sql = "client_access_type",
            fromDb = { AccessType.fromValue(it.toString()) },
            toDb = {
                PGobject().apply {
                    type = "client_access_type"
                    value = it.value
                }
            },
        )
    val tokenExpiryOverride = integer("token_expiry_override").nullable()
    val enabled = bool("enabled").default(true)
    val launcherUrl = varchar("launcher_url", 500).nullable()
    val iconUrl = varchar("icon_url", 500).nullable()
    val launcherVisible = bool("launcher_visible").default(true)
    val launcherDisplayOrder = integer("launcher_display_order").default(0)
    val audience = varchar("audience", 200).nullable()
    val consentRequired = bool("consent_required").default(false)
    val loginTagline = varchar("login_tagline", 200).nullable()
    val brandColor = varchar("brand_color", 9).nullable()
    val isDeleted = bool("is_deleted").default(false)

    override val primaryKey = PrimaryKey(id)
}

object ClientRedirectUrisTable : Table("client_redirect_uris") {
    val id = integer("id").autoIncrement()
    val clientId = integer("client_id") references ClientsTable.id
    val uri = varchar("uri", 500)

    override val primaryKey = PrimaryKey(id)
}

object ClientGrantTypesTable : Table("client_grant_types") {
    val clientId = integer("client_id") references ClientsTable.id
    val grantType = varchar("grant_type", 40)

    override val primaryKey = PrimaryKey(clientId, grantType)
}
