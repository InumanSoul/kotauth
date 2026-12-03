package com.kauth.domain.service

import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.SignUpNotice
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.port.AuditLogPort
import com.kauth.domain.port.EmailPort
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.port.UserRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.time.Instant

/**
 * Holds a sign-in until the person has confirmed their email, in a workspace that requires it,
 * and keeps sign-up from saying whether an account exists.
 *
 * A workspace requires confirmation when it asks for email verification and can send email; a
 * workspace without SMTP can't send the link, so it holds nobody. A sign-in whose first factor
 * was a code or link sent to the address (magic link, email code) proves the address and
 * confirms it on the spot.
 *
 * Every email sent here is rate limited by recipient, so neither a held sign-in nor a sign-up
 * with someone else's address can be used to flood an inbox.
 */
class EmailConfirmationService(
    private val userRepository: UserRepository,
    private val credentialFlowService: CredentialFlowService,
    private val emailPort: EmailPort,
    private val auditLog: AuditLogPort,
    private val linkLimiter: RateLimiterPort,
    private val noticeLimiter: RateLimiterPort,
    private val baseUrl: String,
    private val emailScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val log = LoggerFactory.getLogger(EmailConfirmationService::class.java)

    fun isRequired(tenant: Tenant): Boolean = tenant.emailVerificationRequired && tenant.isSmtpReady

    /**
     * Whether a sign-in held at [heldAt] may still be finished by the confirmation link: not if
     * the account was disabled or locked since, or its password changed (as after a reset).
     */
    fun mayResume(
        userId: UserId,
        tenant: Tenant,
        heldAt: Instant,
    ): Boolean {
        val user = userRepository.findById(userId, tenant.id) ?: return false
        val changedSince = user.lastPasswordChangeAt?.isAfter(heldAt) == true
        return user.enabled && !user.isLocked && !changedSince
    }

    /** True when [userId] may sign in to [tenant] as far as their email is concerned. */
    fun hasConfirmed(
        userId: UserId,
        tenant: Tenant,
    ): Boolean = !isRequired(tenant) || userRepository.findById(userId, tenant.id)?.emailVerified != false

    /**
     * The user whose sign-in must wait for their email, with a confirmation link on its way, or
     * null when the sign-in may go on. [firstFactor] is the `amr` of what was just proved.
     */
    fun holdFor(
        userId: UserId,
        tenant: Tenant,
        firstFactor: List<String>,
    ): User? {
        if (!isRequired(tenant)) return null
        val user = userRepository.findById(userId, tenant.id) ?: return null
        // A magic link or email code confirms the address where it is used (CredentialFlowService,
        // EmailOtpService). A factor carried here, as by a reused SSO session, proves no address.
        if (user.emailVerified) return null
        auditLog.record(
            AuditEvent(
                tenantId = tenant.id,
                userId = user.id,
                clientId = null,
                eventType = AuditEventType.LOGIN_REJECTED_POLICY,
                ipAddress = null,
                userAgent = null,
                details = mapOf("reason" to "email_unconfirmed"),
            ),
        )
        sendLink(user, tenant)
        return user
    }

    /** Sends [userId] another confirmation link, unless one went out too recently. Says nothing either way. */
    fun resend(
        userId: UserId,
        tenant: Tenant,
    ) {
        val user = userRepository.findById(userId, tenant.id) ?: return
        if (!user.emailVerified) sendLink(user, tenant)
    }

    /**
     * Someone tried to sign up with [email], or with a username, that belongs to an account
     * already, and nothing was created. The owner of [email], if it has one, hears that someone
     * tried; otherwise the username was the problem, and [email] hears that it must pick another.
     */
    fun noticeTakenSignUp(
        tenant: Tenant,
        email: String,
    ) {
        if (!tenant.isSmtpReady) return
        val address = email.trim().lowercase()
        if (!noticeLimiter.isAllowed("signup-notice:${tenant.id.value}:$address")) return
        val owner = userRepository.findByEmail(tenant.id, address)
        val prefix = tenant.publicPrefix(baseUrl)
        auditLog.record(
            AuditEvent(
                tenantId = tenant.id,
                userId = owner?.id,
                clientId = null,
                eventType = AuditEventType.REGISTER_FAILED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("reason" to if (owner != null) "email_taken" else "username_taken"),
            ),
        )
        emailScope.launch {
            try {
                if (owner != null) {
                    val notice = SignUpNotice.ExistingAccount("$prefix/account/login", "$prefix/forgot-password")
                    emailPort.sendSignUpNotice(owner.email, owner.fullName, notice, tenant.displayName, tenant)
                } else {
                    val notice = SignUpNotice.UsernameTaken("$prefix/register")
                    emailPort.sendSignUpNotice(address, "", notice, tenant.displayName, tenant)
                }
            } catch (e: Exception) {
                log.warn("Sign-up notice delivery failed tenantId={}: {}", tenant.id.value, e.message)
            }
        }
    }

    private fun sendLink(
        user: User,
        tenant: Tenant,
    ) {
        if (!linkLimiter.isAllowed("confirm-email:${tenant.id.value}:${user.id!!.value}")) return
        credentialFlowService.initiateEmailVerification(user.id, tenant.id, baseUrl)
    }
}
