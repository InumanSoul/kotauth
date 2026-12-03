package com.kauth.adapter.persistence

import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.jdbc.*

/**
 * Exposed ORM mapping for the 'tenant_security_config' table.
 *
 * Stores password policy, MFA policy, and account lockout settings for each tenant.
 * This table has a 1:1 relationship with tenants and is loaded via LEFT JOIN in
 * [PostgresTenantRepository], composed into [com.kauth.domain.model.Tenant.securityConfig].
 */
object TenantSecurityConfigTable : Table("tenant_security_config") {
    val id = integer("id").autoIncrement()
    val tenantId = integer("tenant_id").references(TenantsTable.id)
    val passwordMinLength = integer("password_min_length").default(8)
    val passwordRequireSpecial = bool("password_require_special").default(false)
    val passwordRequireUppercase = bool("password_require_uppercase").default(false)
    val passwordRequireNumber = bool("password_require_number").default(false)
    val passwordHistoryCount = integer("password_history_count").default(0)
    val passwordMaxAgeDays = integer("password_max_age_days").default(0)
    val passwordBlacklistEnabled = bool("password_blacklist_enabled").default(false)
    val mfaPolicy = varchar("mfa_policy", 30).default("optional")
    val lockoutMaxAttempts = integer("lockout_max_attempts").default(0)
    val lockoutDurationMinutes = integer("lockout_duration_minutes").default(15)
    val corsAllowCredentials = bool("cors_allow_credentials").default(false)
    val hibpCheckEnabled = bool("hibp_check_enabled").default(false)
    val magicLinkEnabled = bool("magic_link_enabled").default(false)
    val magicLinkTokenTtlMinutes = integer("magic_link_token_ttl_minutes").default(15)
    val passwordLoginEnabled = bool("password_login_enabled").default(true)
    val emailOtpSignupEnabled = bool("email_otp_signup_enabled").default(false)
    val emailOtpLockoutThreshold = integer("email_otp_lockout_threshold").default(5)
    val emailOtpLoginEnabled = bool("email_otp_login_enabled").default(false)
    val usernameChangeEnabled = bool("username_change_enabled").default(false)
    val identifierFirstLogin = bool("identifier_first_login").default(false)
    val loginIdentifierMode = varchar("login_identifier_mode", 10).default("USERNAME")
    val createdAt = timestampWithTimeZone("created_at")
    val updatedAt = timestampWithTimeZone("updated_at")

    override val primaryKey = PrimaryKey(id)
}
