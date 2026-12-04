package com.kauth.adapter.persistence

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/** Uploaded workspace and application images (V85). */
object AssetsTable : Table("assets") {
    val id = long("id").autoIncrement()
    val tenantId = integer("tenant_id") references TenantsTable.id
    val applicationId = integer("application_id").references(ClientsTable.id).nullable()
    val slot = varchar("slot", 32)
    val contentType = varchar("content_type", 32)
    val sha256 = char("sha256", 64)
    val bytes = binary("bytes")
    val width = integer("width")
    val height = integer("height")
    val createdAt = timestampWithTimeZone("created_at")

    override val primaryKey = PrimaryKey(id)
}
