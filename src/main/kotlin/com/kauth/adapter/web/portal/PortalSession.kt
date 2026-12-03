package com.kauth.adapter.web.portal

import kotlinx.serialization.Serializable
import java.time.Instant

/**
 * Self-service portal session — stored as an HMAC-signed cookie per browser session.
 *
 * DESIGN NOTE:
 * The portal authenticates through the standard OAuth 2.0 Authorization Code + PKCE
 * flow using the built-in 'kotauth-portal' PUBLIC client provisioned per tenant.
 *
 * Login flow:
 *   1. GET /t/{slug}/account/login → redirect to /t/{slug}/authorize
 *      (standard auth endpoint — handles password, MFA, email-verification checks)
 *   2. User authenticates → auth endpoint redirects to /t/{slug}/account/callback?code=…
 *   3. Portal callback exchanges the code (PKCE verifier included) for tokens
 *   4. userId + username are decoded from the access token sub/preferred_username claims
 *   5. PortalSession is set and the user is redirected to /account/profile
 *
 * Benefits:
 *   - Single authentication path (no parallel login code duplication)
 *   - MFA, password-expiry, and all future auth checks happen in one place (AuthRoutes)
 *   - Portal session is backed by a real OAuth token issuance
 *   - The PKCE verifier is stored as a short-lived signed cookie, preventing CSRF
 *
 * The session is HMAC-signed by SessionTransportTransformerMessageAuthentication (Application.kt).
 * Session TTL: 4 hours (configured in Application.kt cookie.maxAgeInSeconds).
 * The cookie is HttpOnly.
 */
@Serializable
data class PortalSession(
    val userId: Int,
    val tenantId: Int,
    val tenantSlug: String,
    val username: String,
    val portalSessionId: Int? = null,
    val createdAt: Long = Instant.now().epochSecond,
    /**
     * When this portal session is the result of an admin impersonating a user,
     * these three fields capture the originating admin so the banner can render
     * the "Signed in as admin" caption and the "End session" form can revoke
     * the right server-side row. All three are non-null together, or all null.
     */
    val impersonatorAdminUserId: Int? = null,
    val impersonatorAdminUsername: String? = null,
    val impersonatorAdminSessionId: Int? = null,
    /**
     * What the account menu shows in place of the username: the email address, in a workspace
     * that signs in by email and assigns usernames nobody chose. Null shows `@username`.
     */
    val accountLabel: String? = null,
) {
    val isImpersonation: Boolean get() = impersonatorAdminSessionId != null

    /** The account menu's lines: a name, and the `@username` handle only where people chose one. */
    val account: PortalAccount
        get() = accountLabel?.let { PortalAccount(it, handle = null) } ?: PortalAccount(username, "@$username")
}

data class PortalAccount(
    val name: String,
    val handle: String?,
)
