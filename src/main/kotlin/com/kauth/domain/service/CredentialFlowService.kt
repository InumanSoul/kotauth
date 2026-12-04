package com.kauth.domain.service

import com.kauth.domain.model.AcceptedInvite
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.EmailVerificationToken
import com.kauth.domain.model.NameFormat
import com.kauth.domain.model.PasswordResetToken
import com.kauth.domain.model.PersonName
import com.kauth.domain.model.RequiredAction
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TokenPurpose
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.AuditLogPort
import com.kauth.domain.port.EmailPort
import com.kauth.domain.port.EmailVerificationTokenRepository
import com.kauth.domain.port.PasswordHasher
import com.kauth.domain.port.PasswordPolicyPort
import com.kauth.domain.port.PasswordResetTokenRepository
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.port.SessionRepository
import com.kauth.domain.port.TenantRepository
import com.kauth.domain.port.UserRepository
import com.kauth.domain.util.SecureTokens
import com.kauth.domain.util.sha256Hex
import com.kauth.domain.util.validatePasswordPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.time.Instant

class CredentialFlowService(
    private val userRepository: UserRepository,
    private val tenantRepository: TenantRepository,
    private val sessionRepository: SessionRepository,
    private val passwordHasher: PasswordHasher,
    private val auditLog: AuditLogPort,
    private val evTokenRepo: EmailVerificationTokenRepository,
    private val prTokenRepo: PasswordResetTokenRepository,
    private val emailPort: EmailPort,
    private val passwordPolicy: PasswordPolicyPort? = null,
    private val emailScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val applicationRepository: ApplicationRepository? = null,
    // Caps links sent per account, whatever address asks. Null: no cap, as in tests.
    private val magicLinkAccountLimiter: RateLimiterPort? = null,
    private val identifierResolver: UserIdentifierResolver = UserIdentifierResolver(userRepository),
) {
    private val log = LoggerFactory.getLogger(CredentialFlowService::class.java)

    private companion object {
        const val EMAIL_VERIFICATION_TTL_SECONDS = 24 * 3600L
        const val PASSWORD_RESET_TTL_SECONDS = 3600L
        const val INVITE_TTL_SECONDS = 72 * 3600L
        const val TEMP_PASSWORD_TTL_SECONDS = 24 * 3600L
    }

    fun initiateEmailVerification(
        userId: UserId,
        tenantId: TenantId,
        baseUrl: String,
    ): SelfServiceResult<Unit> {
        val tenant =
            tenantRepository.findById(tenantId)
                ?: return SelfServiceResult.Failure(SelfServiceError.NotFound("Workspace not found."))
        val user =
            userRepository.findById(userId, tenantId)
                ?: return SelfServiceResult.Failure(SelfServiceError.NotFound("User not found."))

        if (!tenant.isSmtpReady) {
            return SelfServiceResult.Failure(
                SelfServiceError.SmtpNotConfigured(
                    "Email delivery is not configured for this workspace.",
                ),
            )
        }

        if (user.emailVerified) {
            return SelfServiceResult.Success(Unit)
        }

        val (rawToken, tokenHash) = generateToken()

        evTokenRepo.deleteUnusedByUser(userId)
        evTokenRepo.create(
            EmailVerificationToken(
                userId = userId,
                tenantId = tenantId,
                tokenHash = tokenHash,
                expiresAt = Instant.now().plusSeconds(EMAIL_VERIFICATION_TTL_SECONDS),
            ),
        )

        val verifyUrl = "${tenant.publicPrefix(baseUrl)}/verify-email?token=$rawToken"
        emailScope.launch {
            try {
                emailPort.sendVerificationEmail(user.email, user.fullName, verifyUrl, tenant.displayName, tenant)
            } catch (e: Exception) {
                log.warn(
                    "Verification email delivery failed tenantId={} userId={}: {}",
                    tenantId.value,
                    userId.value,
                    e.message,
                    e,
                )
            }
        }

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = userId,
                clientId = null,
                eventType = AuditEventType.EMAIL_VERIFICATION_SENT,
                ipAddress = null,
                userAgent = null,
            ),
        )

        return SelfServiceResult.Success(Unit)
    }

    /** Confirms the address the link was sent to; the result is the user it belongs to. */
    fun confirmEmailVerification(rawToken: String): SelfServiceResult<UserId> {
        val hash = sha256Hex(rawToken)
        val token =
            evTokenRepo.findByTokenHash(hash)
                ?: return SelfServiceResult.Failure(SelfServiceError.TokenInvalid("Verification link is invalid."))

        if (!token.isValid) {
            val msg =
                if (token.isExpired) {
                    "Verification link has expired. Please request a new one."
                } else {
                    "Email address has already been verified."
                }
            return SelfServiceResult.Failure(SelfServiceError.TokenExpired(msg))
        }

        val user =
            userRepository.findById(token.userId, token.tenantId)
                ?: return SelfServiceResult.Failure(SelfServiceError.NotFound("User not found."))

        userRepository.update(user.copy(emailVerified = true))
        evTokenRepo.markUsed(token.id!!)

        auditLog.record(
            AuditEvent(
                tenantId = token.tenantId,
                userId = token.userId,
                clientId = null,
                eventType = AuditEventType.EMAIL_VERIFIED,
                ipAddress = null,
                userAgent = null,
            ),
        )

        return SelfServiceResult.Success(user.id!!)
    }

    fun initiateForgotPassword(
        email: String,
        tenantSlug: String,
        baseUrl: String,
        ipAddress: String?,
    ): SelfServiceResult<Unit> {
        val tenant =
            tenantRepository.findBySlug(tenantSlug)
                ?: return SelfServiceResult.Success(Unit)

        if (!tenant.isSmtpReady) return SelfServiceResult.Success(Unit)

        val user =
            userRepository.findByEmail(tenant.id, email.trim().lowercase())
                ?: return SelfServiceResult.Success(Unit)

        if (!user.enabled) return SelfServiceResult.Success(Unit)

        val (rawToken, tokenHash) = generateToken()

        prTokenRepo.deleteByUserAndPurpose(user.id!!, TokenPurpose.PASSWORD_RESET)
        prTokenRepo.create(
            PasswordResetToken(
                userId = user.id,
                tenantId = tenant.id,
                tokenHash = tokenHash,
                expiresAt = Instant.now().plusSeconds(PASSWORD_RESET_TTL_SECONDS),
                ipAddress = ipAddress,
            ),
        )

        val resetUrl = "${tenant.publicPrefix(baseUrl)}/reset-password?token=$rawToken"
        emailScope.launch {
            try {
                emailPort.sendPasswordResetEmail(user.email, user.fullName, resetUrl, tenant.displayName, tenant)
            } catch (e: Exception) {
                log.warn(
                    "Password reset email delivery failed tenantId={} userId={}: {}",
                    tenant.id.value,
                    user.id.value,
                    e.message,
                    e,
                )
            }
        }

        auditLog.record(
            AuditEvent(
                tenantId = tenant.id,
                userId = user.id,
                clientId = null,
                eventType = AuditEventType.PASSWORD_RESET_REQUESTED,
                ipAddress = ipAddress,
                userAgent = null,
            ),
        )

        return SelfServiceResult.Success(Unit)
    }

    /**
     * What a password-reset link is worth before anyone types a password: it reads the token and
     * changes nothing, so the page can say up front that a link expired or was used.
     */
    fun checkPasswordResetLink(rawToken: String): ResetLinkState {
        val token = prTokenRepo.findByTokenHash(sha256Hex(rawToken))
        return when {
            token == null || token.purpose != TokenPurpose.PASSWORD_RESET -> ResetLinkState.INVALID
            token.isValid -> ResetLinkState.USABLE
            token.isExpired -> ResetLinkState.EXPIRED
            else -> ResetLinkState.USED
        }
    }

    fun confirmPasswordReset(
        rawToken: String,
        newPassword: String,
    ): SelfServiceResult<Unit> {
        val hash = sha256Hex(rawToken)
        val token =
            prTokenRepo.findByTokenHash(hash)
                ?: return SelfServiceResult.Failure(SelfServiceError.TokenInvalid("Reset link is invalid."))

        if (token.purpose != TokenPurpose.PASSWORD_RESET) {
            return SelfServiceResult.Failure(SelfServiceError.TokenInvalid("Reset link is invalid."))
        }

        val tenant = tenantRepository.findById(token.tenantId)
        if (tenant != null && !tenant.securityConfig.passwordLoginEnabled) {
            return SelfServiceResult.Failure(SelfServiceError.PasswordLoginDisabled())
        }

        if (!token.isValid) {
            val msg =
                if (token.isExpired) {
                    "Reset link has expired. Please request a new one."
                } else {
                    "This reset link has already been used."
                }
            return SelfServiceResult.Failure(SelfServiceError.TokenExpired(msg))
        }

        if (newPassword.isBlank()) {
            return SelfServiceResult.Failure(SelfServiceError.Validation("Password cannot be empty."))
        }

        if (tenant != null) {
            validatePasswordPolicy(
                newPassword,
                tenant,
                passwordPolicy,
                token.userId,
                token.tenantId,
                checkHistory = true,
            )?.let { return SelfServiceResult.Failure(it) }
        }

        val now = Instant.now()
        val hashedPassword = passwordHasher.hash(newPassword)
        userRepository.updatePassword(token.userId, hashedPassword, now)
        userRepository.resetFailedLogins(token.userId)
        sessionRepository.revokeAllForUser(token.tenantId, token.userId, now)
        prTokenRepo.markUsed(token.id!!, now)
        settleAfterReset(token.userId, token.tenantId)

        if (tenant != null && tenant.isSmtpReady) {
            val resetUser = userRepository.findById(token.userId, token.tenantId)
            if (resetUser != null) {
                emailScope.launch {
                    try {
                        emailPort.sendPasswordChangedEmail(
                            resetUser.email,
                            resetUser.fullName,
                            tenant.displayName,
                            tenant,
                        )
                    } catch (e: Exception) {
                        log.warn(
                            "Password changed email failed tenantId={} userId={}: {}",
                            token.tenantId.value,
                            token.userId.value,
                            e.message,
                        )
                    }
                }
            }
        }

        if (tenant != null && passwordPolicy != null && tenant.passwordPolicyHistoryCount > 0) {
            passwordPolicy.recordPasswordHistory(token.userId, token.tenantId, hashedPassword)
        }

        auditLog.record(
            AuditEvent(
                tenantId = token.tenantId,
                userId = token.userId,
                clientId = null,
                eventType = AuditEventType.PASSWORD_RESET_COMPLETED,
                ipAddress = null,
                userAgent = null,
            ),
        )

        return SelfServiceResult.Success(Unit)
    }

    fun sendAccountLockedNotification(
        user: User,
        tenant: Tenant,
        baseUrl: String,
    ) {
        if (!tenant.isSmtpReady) return

        val (rawToken, tokenHash) = generateToken()
        prTokenRepo.deleteByUserAndPurpose(user.id!!, TokenPurpose.PASSWORD_RESET)
        prTokenRepo.create(
            PasswordResetToken(
                userId = user.id,
                tenantId = tenant.id,
                tokenHash = tokenHash,
                expiresAt = Instant.now().plusSeconds(PASSWORD_RESET_TTL_SECONDS),
                ipAddress = null,
            ),
        )

        val resetUrl = "${tenant.publicPrefix(baseUrl)}/reset-password?token=$rawToken"
        val duration = formatLockoutDuration(tenant.securityConfig.lockoutDurationMinutes)

        emailScope.launch {
            try {
                emailPort.sendAccountLockedEmail(
                    user.email,
                    user.fullName,
                    resetUrl,
                    tenant.displayName,
                    duration,
                    tenant,
                )
            } catch (e: Exception) {
                log.warn(
                    "Account locked email failed tenantId={} userId={}: {}",
                    tenant.id.value,
                    user.id.value,
                    e.message,
                )
            }
        }
    }

    fun initiateInvite(
        user: User,
        tenant: Tenant,
        baseUrl: String,
        applicationId: ApplicationId? = null,
    ): SelfServiceResult<Unit> {
        if (!tenant.isSmtpReady) {
            return SelfServiceResult.Failure(
                SelfServiceError.SmtpNotConfigured("Email delivery is not configured for this workspace."),
            )
        }

        val (rawToken, tokenHash) = generateToken()

        // A resend that names no application keeps the one the replaced invite carried, even an expired one.
        val inviteAppId =
            applicationId
                ?: prTokenRepo.findLatestByUserAndPurpose(user.id!!, tenant.id, TokenPurpose.INVITE)?.applicationId
        prTokenRepo.deleteByUserAndPurpose(user.id!!, TokenPurpose.INVITE)
        prTokenRepo.create(
            PasswordResetToken(
                userId = user.id,
                tenantId = tenant.id,
                tokenHash = tokenHash,
                expiresAt = Instant.now().plusSeconds(INVITE_TTL_SECONDS),
                purpose = TokenPurpose.INVITE,
                applicationId = inviteAppId,
            ),
        )

        val inviteUrl = "${tenant.publicPrefix(baseUrl)}/accept-invite?token=$rawToken"
        emailScope.launch {
            try {
                emailPort.sendInviteEmail(
                    to = user.email,
                    toName = user.fullName,
                    inviteUrl = inviteUrl,
                    workspaceName = tenant.displayName,
                    tenant = tenant,
                )
            } catch (e: Exception) {
                log.warn(
                    "Invite email delivery failed tenantId={} userId={}: {}",
                    tenant.id.value,
                    user.id.value,
                    e.message,
                )
            }
        }

        return SelfServiceResult.Success(Unit)
    }

    /**
     * A reset link reaches only the user's mailbox, so completing one proves what accepting an
     * invite proves: the email is verified, and the password is one the user chose. Without this an
     * invited user who reset instead of accepting kept SET_PASSWORD and could never sign in.
     */
    private fun settleAfterReset(
        userId: UserId,
        tenantId: TenantId,
    ) {
        val user = userRepository.findById(userId, tenantId) ?: return
        val settled = user.requiredActions - RequiredAction.SET_PASSWORD - RequiredAction.CHANGE_PASSWORD
        if (!user.emailVerified || settled != user.requiredActions) {
            userRepository.update(user.copy(emailVerified = true, requiredActions = settled))
        }
        prTokenRepo.deleteByUserAndPurpose(userId, TokenPurpose.INVITE)
    }

    /**
     * True when [rawToken] is a live invite to [tenantId] whose account has no name yet, so the
     * page asks for one. Admins may invite by address alone.
     */
    fun inviteNeedsName(
        rawToken: String,
        tenantId: TenantId,
    ): Boolean {
        val token = prTokenRepo.findByTokenHash(sha256Hex(rawToken)) ?: return false
        if (token.purpose != TokenPurpose.INVITE || inviteRefusal(token, tenantId) != null) return false
        return userRepository.findById(token.userId, token.tenantId)?.fullName?.isBlank() == true
    }

    /**
     * Accepting an invite also signs the user in, so a success records LOGIN_SUCCESS too. [name] is
     * read only when the account has none, and is then required.
     */
    fun confirmAcceptInvite(
        rawToken: String,
        newPassword: String,
        ipAddress: String? = null,
        userAgent: String? = null,
        // The workspace whose page the invite was posted to; an invite from another one is refused.
        tenantId: TenantId? = null,
        name: InviteeName = InviteeName(),
    ): SelfServiceResult<AcceptedInvite> {
        val hash = sha256Hex(rawToken)
        val token =
            prTokenRepo.findByTokenHash(hash)
                ?: return SelfServiceResult.Failure(SelfServiceError.TokenInvalid("Invite link is invalid."))

        if (token.purpose != TokenPurpose.INVITE) {
            return SelfServiceResult.Failure(SelfServiceError.TokenInvalid("Invite link is invalid."))
        }

        val tenant = tenantRepository.findById(token.tenantId)
        if (tenant?.securityConfig?.passwordLoginEnabled == false) {
            return SelfServiceResult.Failure(SelfServiceError.PasswordLoginDisabled())
        }

        inviteRefusal(token, tenantId)?.let { return SelfServiceResult.Failure(it) }

        val invitee =
            userRepository.findById(token.userId, token.tenantId)
                ?: return SelfServiceResult.Failure(SelfServiceError.NotFound("User not found."))
        val chosenName =
            if (invitee.fullName.isBlank()) {
                PersonName.from(
                    tenant?.nameFormat ?: NameFormat.FULL_NAME,
                    name.fullName,
                    name.givenName,
                    name.familyName,
                ) ?: return SelfServiceResult.Failure(SelfServiceError.Validation("Your name is required."))
            } else {
                null
            }

        invitePasswordRefusal(newPassword, tenant)?.let { return SelfServiceResult.Failure(it) }

        val now = Instant.now()
        val hashedPassword = passwordHasher.hash(newPassword)

        userRepository.updatePassword(token.userId, hashedPassword, now)

        val freshUser =
            userRepository.findById(token.userId, token.tenantId)
                ?: return SelfServiceResult.Failure(SelfServiceError.NotFound("User not found."))
        userRepository.update(
            freshUser.copy(
                emailVerified = true,
                requiredActions =
                    freshUser.requiredActions - RequiredAction.SET_PASSWORD - RequiredAction.CHANGE_PASSWORD,
                fullName = chosenName?.fullName ?: freshUser.fullName,
                givenName = chosenName?.givenName ?: freshUser.givenName,
                familyName = chosenName?.familyName ?: freshUser.familyName,
            ),
        )

        prTokenRepo.markUsed(token.id!!, now)

        if ((tenant?.passwordPolicyHistoryCount ?: 0) > 0) {
            passwordPolicy?.recordPasswordHistory(token.userId, token.tenantId, hashedPassword)
        }

        val application = inviteApplication(token)

        recordInviteAccepted(token, application, ipAddress, userAgent)
        return SelfServiceResult.Success(
            AcceptedInvite(userRepository.findById(token.userId, token.tenantId)!!, application),
        )
    }

    /** The application the invite named, if it is still enabled and in the invite's workspace. */
    private fun inviteApplication(token: PasswordResetToken): Application? =
        token.applicationId
            ?.let { applicationRepository?.findById(it) }
            ?.takeIf { it.tenantId == token.tenantId && it.enabled }

    private fun invitePasswordRefusal(
        newPassword: String,
        tenant: Tenant?,
    ): SelfServiceError? =
        if (newPassword.isBlank()) {
            SelfServiceError.Validation("Password cannot be empty.")
        } else {
            tenant?.let { validatePasswordPolicy(newPassword, it, passwordPolicy) }
        }

    /** Accepting signs the invitee in, so it is recorded as both an acceptance and a sign-in. */
    private fun recordInviteAccepted(
        token: PasswordResetToken,
        application: Application?,
        ipAddress: String?,
        userAgent: String?,
    ) {
        auditLog.record(
            AuditEvent(
                tenantId = token.tenantId,
                userId = token.userId,
                clientId = null,
                eventType = AuditEventType.USER_INVITE_ACCEPTED,
                ipAddress = ipAddress,
                userAgent = userAgent,
            ),
        )
        auditLog.record(
            AuditEvent(
                tenantId = token.tenantId,
                userId = token.userId,
                clientId = application?.id,
                eventType = AuditEventType.LOGIN_SUCCESS,
                ipAddress = ipAddress,
                userAgent = userAgent,
                details = mapOf("method" to "invite"),
            ),
        )
        userRepository.recordSignIn(token.userId, Instant.now())
    }

    private fun inviteRefusal(
        token: PasswordResetToken,
        tenantId: TenantId?,
    ): SelfServiceError? {
        if (tenantId != null &&
            token.tenantId != tenantId
        ) {
            return SelfServiceError.TokenInvalid("Invite link is invalid.")
        }
        if (!token.isValid) {
            val msg =
                if (token.isExpired) {
                    "This invite link has expired. Please contact your administrator for a new invite."
                } else {
                    "This invite link has already been used."
                }
            return SelfServiceError.TokenExpired(msg)
        }
        val invitee =
            userRepository.findById(token.userId, token.tenantId)
                ?: return SelfServiceError.NotFound("User not found.")
        return if (!invitee.enabled || invitee.isLocked) SelfServiceError.AccountUnavailable() else null
    }

    fun initiateForcedPasswordChange(user: User): SelfServiceResult<String> {
        val userId = user.id ?: return SelfServiceResult.Failure(SelfServiceError.NotFound("User not found."))
        val (rawToken, tokenHash) = generateToken()

        prTokenRepo.deleteByUserAndPurpose(userId, TokenPurpose.TEMP_PASSWORD)
        prTokenRepo.create(
            PasswordResetToken(
                userId = userId,
                tenantId = user.tenantId,
                tokenHash = tokenHash,
                expiresAt = Instant.now().plusSeconds(TEMP_PASSWORD_TTL_SECONDS),
                purpose = TokenPurpose.TEMP_PASSWORD,
            ),
        )

        val fresh =
            userRepository.findById(userId, user.tenantId)
                ?: return SelfServiceResult.Failure(SelfServiceError.NotFound("User not found."))
        userRepository.update(
            fresh.copy(requiredActions = fresh.requiredActions + RequiredAction.CHANGE_PASSWORD),
        )
        return SelfServiceResult.Success(rawToken)
    }

    fun confirmForcedPasswordChange(
        rawToken: String,
        newPassword: String,
    ): SelfServiceResult<Unit> {
        val hash = sha256Hex(rawToken)
        val token =
            prTokenRepo.findByTokenHash(hash)
                ?: return SelfServiceResult.Failure(SelfServiceError.TokenInvalid("Change-password link is invalid."))

        if (token.purpose != TokenPurpose.TEMP_PASSWORD) {
            return SelfServiceResult.Failure(SelfServiceError.TokenInvalid("Change-password link is invalid."))
        }

        val tenant = tenantRepository.findById(token.tenantId)
        if (tenant != null && !tenant.securityConfig.passwordLoginEnabled) {
            return SelfServiceResult.Failure(SelfServiceError.PasswordLoginDisabled())
        }

        if (!token.isValid) {
            val msg =
                if (token.isExpired) {
                    "Change-password link has expired. Ask your administrator to issue a new one."
                } else {
                    "This change-password link has already been used."
                }
            return SelfServiceResult.Failure(SelfServiceError.TokenExpired(msg))
        }

        if (newPassword.isBlank()) {
            return SelfServiceResult.Failure(SelfServiceError.Validation("Password cannot be empty."))
        }

        if (tenant != null) {
            validatePasswordPolicy(
                newPassword,
                tenant,
                passwordPolicy,
                token.userId,
                token.tenantId,
                checkHistory = true,
            )?.let { return SelfServiceResult.Failure(it) }
        }

        val now = Instant.now()
        val hashedPassword = passwordHasher.hash(newPassword)
        userRepository.updatePassword(token.userId, hashedPassword, now)
        userRepository.resetFailedLogins(token.userId)
        sessionRepository.revokeAllForUser(token.tenantId, token.userId, now)
        prTokenRepo.markUsed(token.id!!, now)

        val freshUser =
            userRepository.findById(token.userId, token.tenantId)
                ?: return SelfServiceResult.Failure(SelfServiceError.NotFound("User not found."))
        userRepository.update(
            freshUser.copy(requiredActions = freshUser.requiredActions - RequiredAction.CHANGE_PASSWORD),
        )

        if (tenant != null && passwordPolicy != null && tenant.passwordPolicyHistoryCount > 0) {
            passwordPolicy.recordPasswordHistory(token.userId, token.tenantId, hashedPassword)
        }

        auditLog.record(
            AuditEvent(
                tenantId = token.tenantId,
                userId = token.userId,
                clientId = null,
                eventType = AuditEventType.PASSWORD_RESET_COMPLETED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("method" to "forced_change"),
            ),
        )

        return SelfServiceResult.Success(Unit)
    }

    fun initiateMagicLink(
        email: String,
        tenantSlug: String,
        baseUrl: String,
        ipAddress: String?,
    ): SelfServiceResult<Unit> {
        val tenant = tenantRepository.findBySlug(tenantSlug) ?: return SelfServiceResult.Success(Unit)
        val user = userRepository.findByEmail(tenant.id, email.trim().lowercase())
        return sendMagicLink(tenant, user, baseUrl, ipAddress)
    }

    /**
     * Sends a sign-in link to the account [identifier] names, matched by the workspace's sign-in
     * identifier rules as password sign-in matches it. The answer never says whether one matched.
     */
    fun initiateMagicLinkForIdentifier(
        identifier: String,
        tenantSlug: String,
        baseUrl: String,
        ipAddress: String?,
    ): SelfServiceResult<Unit> {
        val tenant = tenantRepository.findBySlug(tenantSlug) ?: return SelfServiceResult.Success(Unit)
        val mode = tenant.securityConfig.loginIdentifierMode
        val user = (identifierResolver.resolve(tenant.id, mode, identifier) as? IdentifierResolution.Found)?.user
        return sendMagicLink(tenant, user, baseUrl, ipAddress)
    }

    private fun sendMagicLink(
        tenant: Tenant,
        user: User?,
        baseUrl: String,
        ipAddress: String?,
    ): SelfServiceResult<Unit> {
        if (!tenant.securityConfig.magicLinkEnabled) return SelfServiceResult.Success(Unit)
        if (!tenant.isSmtpReady) return SelfServiceResult.Success(Unit)
        if (user == null || !user.enabled) return SelfServiceResult.Success(Unit)
        if (magicLinkAccountLimiter?.isAllowed("magic-link:${tenant.id.value}:user:${user.id!!.value}") == false) {
            log.info("Magic link throttled: tenant={} userId={}", tenant.slug, user.id.value)
            return SelfServiceResult.Success(Unit)
        }

        val (rawToken, tokenHash) = generateToken()

        val ttlMinutes = tenant.securityConfig.magicLinkTtlMinutes
        prTokenRepo.deleteByUserAndPurpose(user.id!!, TokenPurpose.MAGIC_LINK)
        prTokenRepo.create(
            PasswordResetToken(
                userId = user.id,
                tenantId = tenant.id,
                tokenHash = tokenHash,
                expiresAt = Instant.now().plusSeconds(ttlMinutes * 60L),
                purpose = TokenPurpose.MAGIC_LINK,
                ipAddress = ipAddress,
            ),
        )

        val magicLinkUrl = "${tenant.publicPrefix(baseUrl)}/magic-link/consume?token=$rawToken"
        emailScope.launch {
            try {
                emailPort.sendMagicLinkEmail(user.email, user.fullName, magicLinkUrl, tenant.displayName, tenant)
            } catch (e: Exception) {
                log.warn(
                    "Magic link email delivery failed tenantId={} userId={}: {}",
                    tenant.id.value,
                    user.id.value,
                    e.message,
                    e,
                )
            }
        }

        auditLog.record(
            AuditEvent(
                tenantId = tenant.id,
                userId = user.id,
                clientId = null,
                eventType = AuditEventType.MAGIC_LINK_REQUESTED,
                ipAddress = ipAddress,
                userAgent = null,
                details = mapOf("ttl_minutes" to ttlMinutes.toString()),
            ),
        )

        return SelfServiceResult.Success(Unit)
    }

    /**
     * Consumes a magic-link token presented at [tenantId] — the tenant the consume URL names.
     *
     * The token hash is global, so a link minted at one tenant resolves at another's URL. The
     * tenant guard runs before the token is marked used, so a consume aimed at the wrong tenant
     * leaves the token alive for its owner; the same refusal message as an unknown token keeps it
     * from telling the caller which tenant the token belongs to.
     */
    fun consumeMagicLink(
        rawToken: String,
        tenantId: TenantId,
    ): SelfServiceResult<User> {
        val hash = sha256Hex(rawToken)
        val token =
            prTokenRepo.findByTokenHash(hash)
                ?: return SelfServiceResult.Failure(SelfServiceError.TokenInvalid("Sign-in link is invalid."))

        if (token.purpose != TokenPurpose.MAGIC_LINK || token.tenantId != tenantId) {
            return SelfServiceResult.Failure(SelfServiceError.TokenInvalid("Sign-in link is invalid."))
        }

        if (!token.isValid) {
            val msg =
                if (token.isExpired) {
                    "Sign-in link has expired. Request a new one."
                } else {
                    "This sign-in link has already been used."
                }
            return SelfServiceResult.Failure(SelfServiceError.TokenExpired(msg))
        }

        val user =
            userRepository.findById(token.userId, token.tenantId)
                ?: return SelfServiceResult.Failure(SelfServiceError.NotFound("User not found."))

        if (!user.enabled) {
            return SelfServiceResult.Failure(SelfServiceError.TokenInvalid("Sign-in link is invalid."))
        }

        if (RequiredAction.CHANGE_PASSWORD in user.requiredActions) {
            return SelfServiceResult.Failure(
                SelfServiceError.Unauthorized("A password change is required before you can sign in."),
            )
        }

        userRepository.update(
            user.copy(
                emailVerified = true,
                requiredActions = user.requiredActions - RequiredAction.SET_PASSWORD,
            ),
        )

        prTokenRepo.markUsed(token.id!!, Instant.now())

        auditLog.record(
            AuditEvent(
                tenantId = token.tenantId,
                userId = token.userId,
                clientId = null,
                eventType = AuditEventType.MAGIC_LINK_CONSUMED,
                ipAddress = null,
                userAgent = null,
            ),
        )

        return SelfServiceResult.Success(userRepository.findById(token.userId, token.tenantId)!!)
    }

    private fun generateToken(): Pair<String, String> {
        val token = SecureTokens.randomBase64Url(32)
        return token to sha256Hex(token)
    }

    private fun formatLockoutDuration(minutes: Int): String =
        when {
            minutes < 60 -> "$minutes minute${if (minutes == 1) "" else "s"}"
            minutes % 60 == 0 -> "${minutes / 60} hour${if (minutes / 60 == 1) "" else "s"}"
            else -> "$minutes minutes"
        }
}

/** What an invite form submitted for the name; blank fields are read as missing. */
data class InviteeName(
    val fullName: String? = null,
    val givenName: String? = null,
    val familyName: String? = null,
)
