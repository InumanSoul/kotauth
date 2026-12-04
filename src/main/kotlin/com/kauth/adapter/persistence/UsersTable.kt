package com.kauth.adapter.persistence

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.jdbc.*

/**
 * Exposed ORM mapping for the 'users' table (V1 + V9 migrations).
 *
 * Schema is now owned by Flyway — no uniqueIndex() calls here.
 * Uniqueness constraints (username + email per tenant) live in the SQL migration.
 * Exposed is used purely for querying, not schema management.
 */
object UsersTable : Table("users") {
    val id = integer("id").autoIncrement()
    val tenantId = integer("tenant_id") references TenantsTable.id
    val username = varchar("username", 255)
    val email = varchar("email", 255)
    val passwordHash = varchar("password_hash", 128)
    val fullName = varchar("full_name", 255)
    val externalId = varchar("external_id", 255).nullable()
    val givenName = varchar("given_name", 255).nullable()
    val familyName = varchar("family_name", 255).nullable()
    val emailVerified = bool("email_verified").default(false)
    val enabled = bool("enabled").default(true)
    val requiredActions = textArray("required_actions").default(emptyList())

    val lastPasswordChangeAt = timestampWithTimeZone("last_password_change_at").nullable()

    val mfaEnabled = bool("mfa_enabled").default(false)

    val failedLoginAttempts = integer("failed_login_attempts").default(0)
    val lockedUntil = timestampWithTimeZone("locked_until").nullable()
    val failedOtpChallenges = integer("failed_otp_challenges").default(0)

    val createdAt = timestampWithTimeZone("created_at")
    val subject = text("subject")
    val usernameSelfChangedAt = timestampWithTimeZone("username_self_changed_at").nullable()
    val lastLoginAt = timestampWithTimeZone("last_login_at").nullable()

    override val primaryKey = PrimaryKey(id)
}
