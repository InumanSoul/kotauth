package com.kauth.domain.service

import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.PersonName
import com.kauth.domain.model.RequiredAction
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.AuditLogPort
import com.kauth.domain.port.PasswordHasher
import com.kauth.domain.port.PasswordPolicyPort
import com.kauth.domain.port.RoleRepository
import com.kauth.domain.port.TenantRepository
import com.kauth.domain.port.UserRepository
import java.time.Duration
import java.time.Instant

/**
 * Application use cases for authentication — tenant-scoped.
 *
 * Every operation begins by resolving the tenant slug to a Tenant entity.
 * If the tenant doesn't exist, all operations fail with TenantNotFound.
 * This is the correct security posture: a non-existent tenant is
 * indistinguishable from a wrong password — no slug enumeration leaks.
 *
 * Flow — login:
 *   slug → Tenant → resolve User by the workspace's identifier mode (username, email, or
 *   either — see UserIdentifierResolver) in that tenant → verify password → tokens + session
 *
 * Flow — register:
 *   slug → Tenant → check policy → validate → hash password → save User
 */
class AuthService(
    private val userRepository: UserRepository,
    private val tenantRepository: TenantRepository,
    private val passwordHasher: PasswordHasher,
    private val auditLog: AuditLogPort,
    private val credentialFlowService: CredentialFlowService? = null,
    private val passwordPolicy: PasswordPolicyPort? = null,
    private val applicationRepository: ApplicationRepository? = null,
    private val roleRepository: RoleRepository? = null,
    private val identifierResolver: UserIdentifierResolver,
    private val collisionCheck: IdentifierCollisionCheck,
    private val usernameGenerator: UsernameGenerator = UsernameGenerator(userRepository),
) {
    // Equalises latency so wrong-password vs. user-not-found / disabled / locked / pending-setup
    // are indistinguishable timing-wise — closes the bcrypt-skipped enumeration vector.
    private val timingEqualizationHash: String by lazy { passwordHasher.hash(TIMING_EQUALIZATION_PROBE) }

    private fun runDummyVerify(rawPassword: String) {
        passwordHasher.verify(rawPassword, timingEqualizationHash)
    }

    private companion object {
        const val TIMING_EQUALIZATION_PROBE = "__kauth_timing_equalization_probe__"
    }

    /**
     * Authenticates a user and returns the User domain object.
     * Records LOGIN_SUCCESS or LOGIN_FAILED audit events.
     * Does NOT issue tokens — use this when the caller needs to decide
     * what to do after authentication (e.g. issue code vs issue tokens directly).
     */
    fun authenticate(
        tenantSlug: String,
        username: String,
        rawPassword: String,
        ipAddress: String? = null,
        userAgent: String? = null,
        baseUrl: String? = null,
    ): AuthResult<User> {
        val tenant =
            tenantRepository.findBySlug(tenantSlug)
                ?: return AuthResult.Failure(AuthError.TenantNotFound)

        if (!tenant.securityConfig.passwordLoginEnabled) {
            auditLog.record(
                AuditEvent(
                    tenantId = tenant.id,
                    userId = null,
                    clientId = null,
                    eventType = AuditEventType.LOGIN_REJECTED_POLICY,
                    ipAddress = ipAddress,
                    userAgent = userAgent,
                    details = mapOf("reason" to "password_login_disabled"),
                ),
            )
            return AuthResult.Failure(AuthError.PasswordLoginDisabled)
        }

        if (username.isBlank() || rawPassword.isBlank()) {
            return AuthResult.Failure(AuthError.InvalidCredentials)
        }

        val resolution =
            identifierResolver.resolve(
                tenant.id,
                tenant.securityConfig.loginIdentifierMode,
                username,
            )
        if (resolution is IdentifierResolution.Ambiguous) {
            runDummyVerify(rawPassword)
            auditLog.record(
                AuditEvent(
                    tenantId = tenant.id,
                    userId = null,
                    clientId = null,
                    eventType = AuditEventType.LOGIN_FAILED,
                    ipAddress = ipAddress,
                    userAgent = userAgent,
                    details = mapOf("reason" to "ambiguous_identifier"),
                ),
            )
            return AuthResult.Failure(AuthError.InvalidCredentials)
        }
        val user = (resolution as? IdentifierResolution.Found)?.user
        if (user == null) {
            runDummyVerify(rawPassword)
            auditLog.record(
                AuditEvent(
                    tenantId = tenant.id,
                    userId = null,
                    clientId = null,
                    eventType = AuditEventType.LOGIN_FAILED,
                    ipAddress = ipAddress,
                    userAgent = userAgent,
                ),
            )
            return AuthResult.Failure(AuthError.InvalidCredentials)
        }

        if (!user.enabled) {
            runDummyVerify(rawPassword)
            auditLog.record(
                AuditEvent(
                    tenantId = tenant.id,
                    userId = user.id,
                    clientId = null,
                    eventType = AuditEventType.LOGIN_FAILED,
                    ipAddress = ipAddress,
                    userAgent = userAgent,
                ),
            )
            return AuthResult.Failure(AuthError.InvalidCredentials)
        }

        val security = tenant.securityConfig
        if (security.isLockoutEnabled && user.isLocked) {
            runDummyVerify(rawPassword)
            auditLog.record(
                AuditEvent(
                    tenantId = tenant.id,
                    userId = user.id,
                    clientId = null,
                    eventType = AuditEventType.ACCOUNT_LOCKED,
                    ipAddress = ipAddress,
                    userAgent = userAgent,
                    details = mapOf("reason" to "still_locked"),
                ),
            )
            return AuthResult.Failure(AuthError.AccountLocked(user.lockedUntil!!))
        }

        if (RequiredAction.SET_PASSWORD in user.requiredActions) {
            runDummyVerify(rawPassword)
            auditLog.record(
                AuditEvent(
                    tenantId = tenant.id,
                    userId = user.id,
                    clientId = null,
                    eventType = AuditEventType.LOGIN_FAILED,
                    ipAddress = ipAddress,
                    userAgent = userAgent,
                    details = mapOf("reason" to "pending_setup"),
                ),
            )
            return AuthResult.Failure(AuthError.PendingSetup)
        }

        if (!passwordHasher.verify(rawPassword, user.passwordHash)) {
            // Increment failed attempt counter and apply lockout if threshold reached
            if (security.isLockoutEnabled) {
                val newCount = user.failedLoginAttempts + 1
                val lockUntil =
                    if (newCount >= security.lockoutMaxAttempts) {
                        Instant.now().plusSeconds(security.lockoutDurationMinutes * 60L)
                    } else {
                        null
                    }
                userRepository.recordFailedLogin(user.id!!, newCount, lockUntil)
                if (lockUntil != null) {
                    auditLog.record(
                        AuditEvent(
                            tenantId = tenant.id,
                            userId = user.id,
                            clientId = null,
                            eventType = AuditEventType.ACCOUNT_LOCKED,
                            ipAddress = ipAddress,
                            userAgent = userAgent,
                            details = mapOf("attempts" to newCount.toString()),
                        ),
                    )
                    credentialFlowService?.sendAccountLockedNotification(user, tenant, baseUrl ?: "")
                }
            }
            auditLog.record(
                AuditEvent(
                    tenantId = tenant.id,
                    userId = user.id,
                    clientId = null,
                    eventType = AuditEventType.LOGIN_FAILED,
                    ipAddress = ipAddress,
                    userAgent = userAgent,
                ),
            )
            return AuthResult.Failure(AuthError.InvalidCredentials)
        }

        // Admin-initiated forced password change — checked AFTER password verify so
        // attackers cannot enumerate which users have the CHANGE_PASSWORD flag by
        // observing response differences on invalid credentials. Unlike SET_PASSWORD
        // (sentinel hash), these users have a real password and authenticate normally
        // before being routed to the change-password page.
        if (RequiredAction.CHANGE_PASSWORD in user.requiredActions) {
            auditLog.record(
                AuditEvent(
                    tenantId = tenant.id,
                    userId = user.id,
                    clientId = null,
                    eventType = AuditEventType.LOGIN_FAILED,
                    ipAddress = ipAddress,
                    userAgent = userAgent,
                    details = mapOf("reason" to "password_change_required"),
                ),
            )
            return AuthResult.Failure(AuthError.PasswordChangeRequired)
        }

        // Enforce password expiry if configured and the user has a recorded
        // last-change timestamp. Users created before expiry was enabled (null timestamp)
        // are not affected until they next change their password — prevents mass lockouts
        // when an admin first activates the policy on an existing tenant.
        if (tenant.passwordPolicyMaxAgeDays > 0 && user.lastPasswordChangeAt != null) {
            val ageDays = Duration.between(user.lastPasswordChangeAt, Instant.now()).toDays()
            if (ageDays >= tenant.passwordPolicyMaxAgeDays) {
                auditLog.record(
                    AuditEvent(
                        tenantId = tenant.id,
                        userId = user.id,
                        clientId = null,
                        eventType = AuditEventType.LOGIN_FAILED,
                        ipAddress = ipAddress,
                        userAgent = userAgent,
                    ),
                )
                return AuthResult.Failure(AuthError.PasswordExpired)
            }
        }

        // Reset failed login counter on successful authentication
        if (security.isLockoutEnabled && user.failedLoginAttempts > 0) {
            userRepository.resetFailedLogins(user.id!!)
        }

        auditLog.record(
            AuditEvent(
                tenantId = tenant.id,
                userId = user.id,
                clientId = null,
                eventType = AuditEventType.LOGIN_SUCCESS,
                ipAddress = ipAddress,
                userAgent = userAgent,
            ),
        )
        return AuthResult.Success(user)
    }

    /**
     * Registers a new user within the given tenant.
     * Respects the tenant's registration policy, name format and password requirements.
     * In a workspace that signs in by email alone [username] is ignored and an opaque one assigned.
     * [baseUrl] is used to construct the verification email link.
     */
    fun register(
        tenantSlug: String,
        username: String,
        email: String,
        fullName: String,
        rawPassword: String,
        baseUrl: String,
        givenName: String? = null,
        familyName: String? = null,
        /**
         * The `client_id` of the OAuth client whose `/authorize` flow this
         * registration originated from. When set, that client's configured
         * default roles are granted to the new user. Null for non-OAuth
         * registrations (no defaults are granted).
         */
        originatingClientId: String? = null,
        ipAddress: String? = null,
        userAgent: String? = null,
        /** The browser is signed in as the new user right away, so LOGIN_SUCCESS is recorded too. */
        signsIn: Boolean = false,
    ): AuthResult<User> {
        val tenant =
            tenantRepository.findBySlug(tenantSlug)
                ?: return AuthResult.Failure(AuthError.TenantNotFound)

        if (!tenant.registrationEnabled) {
            return AuthResult.Failure(AuthError.RegistrationDisabled)
        }

        // Passwordless tenants: registration is allowed only if magic-link is on,
        // since the user has no other email-based path to actually sign in.
        val passwordlessMode = !tenant.securityConfig.passwordLoginEnabled
        if (passwordlessMode && !tenant.securityConfig.magicLinkEnabled) {
            return AuthResult.Failure(AuthError.PasswordLoginDisabled)
        }

        val emailOnly = tenant.securityConfig.loginIdentifierMode == LoginIdentifierMode.EMAIL
        val allRequired = AuthResult.Failure(AuthError.ValidationError("All fields are required."))
        val name = PersonName.from(tenant.nameFormat, fullName, givenName, familyName) ?: return allRequired
        val coreFieldsBlank = (!emailOnly && username.isBlank()) || email.isBlank()
        if (coreFieldsBlank || (!passwordlessMode && rawPassword.isBlank())) return allRequired

        if (!email.contains("@")) {
            return AuthResult.Failure(AuthError.ValidationError("Please enter a valid email address."))
        }

        // Normalize FIRST, then validate — "Dave" becomes "dave" and is accepted, while
        // "john doe" is rejected rather than silently rewritten. This was previously the only
        // write path with no username format validation at all.
        val normalizedUsername =
            if (emailOnly) {
                usernameGenerator.opaque(
                    tenant.id,
                )
            } else {
                UsernamePolicy.normalize(username)
            }
        val normalizedEmail = email.trim().lowercase()

        when (UsernamePolicy.validate(normalizedUsername)) {
            UsernamePolicy.Violation.INVALID_FORMAT ->
                return AuthResult.Failure(
                    AuthError.ValidationError(
                        "Username may only contain letters, digits, dots, underscores, hyphens, @, and +.",
                    ),
                )
            UsernamePolicy.Violation.TOO_LONG ->
                return AuthResult.Failure(
                    AuthError.ValidationError("Username must be ${UsernamePolicy.MAX_LENGTH} characters or fewer."),
                )
            null -> Unit
        }

        // In passwordless mode the password is generated server-side and never used by
        // the user — skip policy/confirmation checks. The User table still requires a
        // hash, so we mint a random unguessable secret to satisfy the schema.
        val effectivePassword =
            if (passwordlessMode) {
                generateSyntheticPassword()
            } else {
                val policyError = passwordPolicy?.validate(rawPassword, tenant)
                if (policyError != null) {
                    return AuthResult.Failure(AuthError.ValidationError(policyError))
                } else if (passwordPolicy == null && rawPassword.length < tenant.passwordPolicyMinLength) {
                    return AuthResult.Failure(AuthError.WeakPassword(tenant.passwordPolicyMinLength))
                }
                rawPassword
            }

        // Hashed before the duplicate checks, so a taken email or username costs the same time as
        // a new account and the response timing doesn't say which it was.
        val passwordHash = passwordHasher.hash(effectivePassword)

        if (userRepository.existsByUsername(tenant.id, normalizedUsername)) {
            return AuthResult.Failure(AuthError.UserAlreadyExists)
        }

        if (userRepository.existsByEmail(tenant.id, normalizedEmail)) {
            return AuthResult.Failure(AuthError.EmailAlreadyExists)
        }

        // Same-namespace duplicates are ruled out above; this catches the cross-namespace
        // pair — this username equal to a DIFFERENT user's email, or vice versa — that the
        // database's separate unique constraints would otherwise allow through.
        collisionCheck
            .check(tenant.id, normalizedUsername, normalizedEmail)
            ?.let { return AuthResult.Failure(AuthError.IdentifierCollision(it)) }

        val newUser =
            User(
                tenantId = tenant.id,
                username = normalizedUsername,
                email = normalizedEmail,
                fullName = name.fullName,
                givenName = name.givenName,
                familyName = name.familyName,
                passwordHash = passwordHash,
            )

        val savedUser = userRepository.save(newUser)

        if (!passwordlessMode && passwordPolicy != null && tenant.passwordPolicyHistoryCount > 0) {
            passwordPolicy.recordPasswordHistory(savedUser.id!!, tenant.id, newUser.passwordHash)
        }

        grantClientDefaultRoles(tenant.id, savedUser.id!!, originatingClientId)

        auditLog.record(
            AuditEvent(
                tenantId = tenant.id,
                userId = savedUser.id,
                clientId = null,
                eventType = AuditEventType.REGISTER_SUCCESS,
                ipAddress = ipAddress,
                userAgent = userAgent,
            ),
        )
        if (signsIn) {
            auditLog.record(
                AuditEvent(
                    tenantId = tenant.id,
                    userId = savedUser.id,
                    clientId = null,
                    eventType = AuditEventType.LOGIN_SUCCESS,
                    ipAddress = ipAddress,
                    userAgent = userAgent,
                    details = mapOf("method" to "register"),
                ),
            )
        }

        if (tenant.emailVerificationRequired && tenant.isSmtpReady && credentialFlowService != null) {
            try {
                credentialFlowService.initiateEmailVerification(savedUser.id, tenant.id, baseUrl)
            } catch (_: Exception) {
                // non-fatal
            }
        }

        return AuthResult.Success(savedUser)
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun grantClientDefaultRoles(
        tenantId: TenantId,
        userId: UserId,
        originatingClientId: String?,
    ) = applyClientDefaultRolesGrant(
        tenantId,
        userId,
        originatingClientId,
        applicationRepository,
        roleRepository,
    )

    // Two UUIDs concatenated — 256 bits of entropy. Used as the stored hash for
    // passwordless registrations; the user never sees or types this value.
    private fun generateSyntheticPassword(): String {
        val a = java.util.UUID.randomUUID()
        val b = java.util.UUID.randomUUID()
        return "$a$b"
    }
}

/**
 * Discriminated union for auth operation results.
 * Avoids exception-based flow control across layer boundaries.
 */
sealed class AuthResult<out T> {
    data class Success<T>(
        val value: T,
    ) : AuthResult<T>()

    data class Failure(
        val error: AuthError,
    ) : AuthResult<Nothing>()
}

/**
 * Typed errors the domain can produce.
 * The web adapter maps these to HTTP status codes or UI error messages.
 */
sealed class AuthError {
    /** Credentials don't match — vague by design to prevent user enumeration. */
    object InvalidCredentials : AuthError()

    /** The requested tenant slug does not exist. */
    object TenantNotFound : AuthError()

    /** Self-registration is disabled on this tenant. */
    object RegistrationDisabled : AuthError()

    /** Username is already taken within this tenant. */
    object UserAlreadyExists : AuthError()

    /** Email is already registered within this tenant. */
    object EmailAlreadyExists : AuthError()

    /** The username equals another user's email, or the email another user's username. */
    data class IdentifierCollision(
        val message: String,
    ) : AuthError()

    /** One of the identifiers given to [AuthService.register] belongs to an account already. */
    val isTakenIdentifier: Boolean
        get() = this is UserAlreadyExists || this is EmailAlreadyExists || this is IdentifierCollision

    /** Password doesn't meet the tenant's minimum length policy. */
    data class WeakPassword(
        val minLength: Int,
    ) : AuthError()

    /** Generic validation failure with a human-readable message. */
    data class ValidationError(
        val message: String,
    ) : AuthError()

    /**
     * The user's password has exceeded the tenant's `passwordPolicyMaxAgeDays` limit.
     * The user must reset their password before they can log in.
     * We surface this explicitly (rather than as InvalidCredentials) so the UI can
     * direct the user to the forgot-password flow with an actionable message.
     */
    object PasswordExpired : AuthError()

    /** The account has been locked after too many failed login attempts. */
    class AccountLocked(
        @Suppress("unused") val lockedUntil: Instant,
    ) : AuthError()

    /** The user was created via invite and has not yet set a password. */
    object PendingSetup : AuthError()

    /**
     * Admin forced a password change. Surface to the web adapter so it can
     * redirect the user to the change-password page instead of issuing tokens.
     */
    object PasswordChangeRequired : AuthError()

    /** Tenant policy disables password authentication. Surface so the UI can direct the user to passwordless paths. */
    object PasswordLoginDisabled : AuthError()
}
