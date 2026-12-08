package com.kauth.domain.model

import java.time.Instant

/**
 * An immutable audit log entry describing a security-relevant event.
 *
 * Audit events are append-only — they are never updated or deleted.
 * The [details] map carries arbitrary per-event metadata (scopes, error
 * reasons, client names, etc.) serialized to JSONB in the database.
 */
data class AuditEvent(
    val tenantId: TenantId?,
    val userId: UserId?,
    val clientId: ApplicationId?,
    val eventType: AuditEventType,
    val ipAddress: String?,
    val userAgent: String?,
    val details: Map<String, String> = emptyMap(),
    val createdAt: Instant = Instant.now(),
)

enum class AuditEventType {
    LOGIN_SUCCESS,
    LOGIN_FAILED,
    LOGIN_RATE_LIMITED,
    LOGIN_REJECTED_POLICY,
    ACCOUNT_LOCKED,
    ACCOUNT_UNLOCKED,

    REGISTER_SUCCESS,
    REGISTER_FAILED,

    TOKEN_ISSUED,
    TOKEN_REFRESHED,
    TOKEN_REVOKED,
    TOKEN_INTROSPECTED,

    AUTHORIZATION_CODE_ISSUED,

    /** A user allowed an application the scopes it asked for, on the consent screen. */
    CONSENT_GRANTED,
    CONSENT_DENIED,
    CONSENT_REVOKED,
    ADMIN_CONSENT_REVOKED,
    AUTHORIZATION_CODE_USED,
    AUTHORIZATION_CODE_EXPIRED,

    SESSION_CREATED,
    SESSION_REVOKED,

    ADMIN_TENANT_CREATED,
    ADMIN_TENANT_UPDATED,
    ADMIN_CLIENT_CREATED,
    ADMIN_CLIENT_UPDATED,
    ADMIN_CLIENT_SECRET_REGENERATED,
    ADMIN_CLIENT_ENABLED,
    ADMIN_CLIENT_DISABLED,
    ADMIN_CLIENT_DELETED,

    /** The APIs an application is authorized for, or the scopes it may request on one, changed. */
    ADMIN_CLIENT_APIS_UPDATED,
    ADMIN_API_CREATED,
    ADMIN_API_UPDATED,
    ADMIN_API_ENABLED,
    ADMIN_API_DISABLED,
    ADMIN_API_DELETED,

    /** A management API key created, revoked, deleted or given a new SCIM dialect; `keyName` names it. */
    ADMIN_API_KEY_CREATED,
    ADMIN_API_KEY_REVOKED,
    ADMIN_API_KEY_DELETED,
    ADMIN_API_KEY_UPDATED,

    /**
     * A webhook endpoint changed, or an operator sent it a test event or retried a delivery. The endpoint is named by
     * `endpointId`, `description` and `host` (scheme://host[:port]), never its full URL or secret.
     */
    ADMIN_WEBHOOK_CREATED,
    ADMIN_WEBHOOK_UPDATED,
    ADMIN_WEBHOOK_ENABLED,
    ADMIN_WEBHOOK_DISABLED,
    ADMIN_WEBHOOK_DELETED,
    ADMIN_WEBHOOK_SECRET_REGENERATED,
    ADMIN_WEBHOOK_TEST_SENT,
    ADMIN_WEBHOOK_DELIVERY_RETRIED,
    ADMIN_USER_CREATED,

    /** An image uploaded to a workspace or application branding slot; `slot` names it. */
    BRANDING_IMAGE_UPLOADED,
    BRANDING_IMAGE_REMOVED,

    /** A user account created by the broker on a first sign-in, with no admin action behind it. */
    JIT_USER_PROVISIONED,

    /** A brokered sign-in that did not end in a session. See [BrokeredSignInFailure] for details. */
    SOCIAL_LOGIN_FAILED,
    ADMIN_USER_UPDATED,
    ADMIN_USER_ENABLED,
    ADMIN_USER_DISABLED,
    ADMIN_SESSION_REVOKED,
    ADMIN_SESSIONS_REVOKED_ALL,
    ADMIN_SMTP_TEST,

    EMAIL_VERIFICATION_SENT,
    EMAIL_VERIFIED,
    PASSWORD_RESET_REQUESTED,
    PASSWORD_RESET_COMPLETED,

    USER_PROFILE_UPDATED,

    /** A user renamed their own account; an administrator rename records ADMIN_USER_UPDATED. */
    USER_USERNAME_CHANGED,
    USER_PASSWORD_CHANGED,
    USER_SESSION_REVOKED_SELF,
    USER_ACCOUNT_DISABLED_SELF,

    ADMIN_USER_PASSWORD_RESET,
    ADMIN_FORCED_PASSWORD_CHANGE,
    ADMIN_SMTP_UPDATED,

    /** The register page's bot check was turned on or off, or its keys changed. */
    ADMIN_BOT_CHECK_UPDATED,

    MAGIC_LINK_REQUESTED,
    MAGIC_LINK_CONSUMED,

    ADMIN_ROLE_CREATED,
    ADMIN_ROLE_UPDATED,
    ADMIN_ROLE_DELETED,
    ADMIN_ROLE_ASSIGNED,
    ADMIN_ROLE_UNASSIGNED,
    ADMIN_GROUP_CREATED,
    ADMIN_GROUP_UPDATED,
    ADMIN_GROUP_DELETED,
    ADMIN_GROUP_ROLE_ASSIGNED,
    ADMIN_GROUP_ROLE_UNASSIGNED,
    ADMIN_GROUP_MEMBER_ADDED,
    ADMIN_GROUP_MEMBER_REMOVED,

    MFA_ENROLLMENT_STARTED,
    MFA_ENROLLMENT_VERIFIED,
    MFA_CHALLENGE_SUCCESS,
    MFA_CHALLENGE_FAILED,
    MFA_RECOVERY_CODE_USED,
    MFA_RECOVERY_CODES_REGENERATED,
    MFA_DISABLED,
    MFA_TOTP_LOCKOUT,

    USER_INVITE_SENT,
    USER_INVITE_ACCEPTED,

    ADMIN_KEY_ROTATED,
    ADMIN_KEY_RETIRED,

    ADMIN_TENANT_EXPORTED,
    ADMIN_TENANT_IMPORTED,

    /** A workspace was soft-deleted. Recorded in the master workspace's log, not the deleted one's. */
    ADMIN_TENANT_DELETED,

    ADMIN_SECURITY_CONFIG_UPDATED,

    ADMIN_IMPERSONATION_STARTED,
    ADMIN_IMPERSONATION_ENDED,

    EMAIL_OTP_SENT,
    EMAIL_OTP_VERIFIED,
    EMAIL_OTP_REJECTED,
    EMAIL_OTP_LOCKOUT,

    PASSKEY_ENROLLED,
    PASSKEY_AUTH_SUCCESS,
    PASSKEY_AUTH_FAILED,
    PASSKEY_REVOKED,
    PASSKEY_REPLAY_REJECTED,
    PASSKEY_ADMIN_RESET_ALL,
    PASSKEY_ADMIN_REVOKED,
    MFA_ADMIN_RESET,

    IDENTITY_UNLINKED,
    ADMIN_IDENTITY_UNLINKED,

    /** Only ever read, never written: a stored type name this build does not know, such as one a newer build wrote. */
    UNKNOWN,
}
