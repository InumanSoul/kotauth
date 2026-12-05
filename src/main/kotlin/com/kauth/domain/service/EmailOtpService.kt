package com.kauth.domain.service

import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.AuthMethods
import com.kauth.domain.model.AuthorizationCode
import com.kauth.domain.model.EmailOtpChallenge
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.RequiredAction
import com.kauth.domain.model.ResourceServer
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.AuditLogPort
import com.kauth.domain.port.AuthorizationCodeRepository
import com.kauth.domain.port.EmailOtpChallengeRepository
import com.kauth.domain.port.EmailOtpLockoutRepository
import com.kauth.domain.port.EmailPort
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.port.ResourceServerRepository
import com.kauth.domain.port.RoleRepository
import com.kauth.domain.port.TenantRepository
import com.kauth.domain.port.UserRepository
import com.kauth.domain.util.sha256Hex
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Instant
import java.util.Base64
import java.util.UUID

/**
 * Email-OTP passwordless primitive. Owned by Phase 2 of v1.12.0.
 *
 * `sendOtp` is find-or-create-and-send (the creation half is gated by
 * [com.kauth.domain.model.SecurityConfig.emailOtpSignupEnabled]; the response
 * shape is uniform regardless). `verifyOtp` mints a single-use OAuth
 * authorization code that the caller exchanges at the standard `/token`
 * endpoint — the BFF never sees the user id, only the opaque challenge handle
 * and the code.
 *
 * Constant-time padding is a route-layer concern (the route wraps the call with `delay()`). The
 * code is mailed on [emailScope], off the request path, so the padding covers every branch: a
 * synchronous SMTP round-trip outlasts it and would tell a known address from an unknown one.
 *
 * Whatever was asked for, a send stores a challenge: a decoy (no user) when nothing will be sent,
 * so verification can't tell an unknown or throttled request from a real one. Failed codes lock
 * out the IP address they came from, not the account (ADR-30).
 */
class EmailOtpService(
    private val tenantRepository: TenantRepository,
    private val userRepository: UserRepository,
    private val challengeRepository: EmailOtpChallengeRepository,
    private val lockoutRepository: EmailOtpLockoutRepository,
    private val applicationRepository: ApplicationRepository,
    private val authorizationCodeRepository: AuthorizationCodeRepository,
    private val emailPort: EmailPort,
    private val auditLog: AuditLogPort,
    private val resourceServerRepository: ResourceServerRepository,
    private val roleRepository: RoleRepository? = null,
    private val clock: Clock = Clock.systemUTC(),
    private val usernameGenerator: UsernameGenerator = UsernameGenerator(userRepository),
    private val emailScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    // Caps codes sent per account (or per unknown identifier). Null: no cap, as in tests.
    private val accountSendLimiter: RateLimiterPort? = null,
    private val identifierResolver: UserIdentifierResolver = UserIdentifierResolver(userRepository),
) {
    private val log = LoggerFactory.getLogger(EmailOtpService::class.java)

    companion object {
        private const val RETENTION_SECONDS = 24 * 3600L
        const val OTP_TTL_MINUTES: Long = 10
        const val MAX_ATTEMPTS_PER_CHALLENGE: Int = 5
        const val AUTH_CODE_TTL_SECONDS: Long = 60

        /** The scope a code carries when the client sent none: what every code carried before #160. */
        const val DEFAULT_SCOPE = "openid email profile"

        /** How long after the email code is verified the second factor may still complete. */
        const val VERIFIED_CHALLENGE_TTL_SECONDS: Long = 300
        private val SECURE_RANDOM = SecureRandom()
    }

    /**
     * Sends a code to [email], creating the account first when the workspace allows email-code
     * sign-up. [replacing] is the challenge the asking browser held before, which this one supersedes.
     */
    @Suppress("LongParameterList")
    fun sendOtp(
        tenantSlug: String,
        email: String,
        originatingClientId: String? = null,
        resources: List<String> = emptyList(),
        ipAddress: String? = null,
        scope: String? = null,
        replacing: String? = null,
    ): OtpSendResult {
        val tenant =
            tenantRepository.findBySlug(tenantSlug)
                ?: return OtpSendResult.Failure(OtpError.TenantNotFound)
        val request = SendRequest(originatingClientId, resources, ipAddress, scope, replacing, lockoutKeyFor(email))
        val normalizedEmail = email.trim().lowercase()
        val user = userRepository.findByEmail(tenant.id, normalizedEmail) ?: signUp(tenant, normalizedEmail)
        return if (user == null) decoy(tenant, request) else send(tenant, user, request)
    }

    /**
     * Sends a code to the account [identifier] names, matched by the workspace's sign-in identifier
     * rules exactly as password sign-in matches it. The code goes to the account's address, which
     * is never returned. An identifier that names no account, or a disabled one, gets a decoy and
     * nothing is sent; an unmatched email address may still start a sign-up where the workspace
     * allows it, as [sendOtp] does.
     */
    @Suppress("LongParameterList")
    fun sendOtpForIdentifier(
        tenantSlug: String,
        identifier: String,
        originatingClientId: String? = null,
        resources: List<String> = emptyList(),
        ipAddress: String? = null,
        scope: String? = null,
        replacing: String? = null,
    ): OtpSendResult {
        val tenant =
            tenantRepository.findBySlug(tenantSlug)
                ?: return OtpSendResult.Failure(OtpError.TenantNotFound)
        val request =
            SendRequest(originatingClientId, resources, ipAddress, scope, replacing, lockoutKeyFor(identifier))
        val mode = tenant.securityConfig.loginIdentifierMode
        val user =
            when (val resolution = identifierResolver.resolve(tenant.id, mode, identifier)) {
                is IdentifierResolution.Found -> resolution.user.takeIf { it.enabled }
                IdentifierResolution.Ambiguous -> null
                // Only an address can open an account; a username that matches nothing never does.
                IdentifierResolution.NotFound ->
                    identifier
                        .trim()
                        .lowercase()
                        .takeIf { mode != LoginIdentifierMode.USERNAME && it.contains('@') }
                        ?.let { signUp(tenant, it) }
            }
        return if (user == null) decoy(tenant, request) else send(tenant, user, request)
    }

    /** What a send was asked with, beyond who for. */
    private data class SendRequest(
        val originatingClientId: String?,
        val resources: List<String>,
        val ipAddress: String?,
        val scope: String?,
        val replacing: String?,
        val lockoutKey: String,
    )

    /** The account email-code sign-up opens for [normalizedEmail], or null where it opens none. */
    private fun signUp(
        tenant: Tenant,
        normalizedEmail: String,
    ): User? {
        // Signup disabled, or this exact address is already someone ELSE's username (a
        // cross-namespace collision `IdentifierCollisionCheck` guards elsewhere). Either way the
        // caller answers with a decoy, so this stays a non-oracle for both cases alike.
        if (!tenant.securityConfig.emailOtpSignupEnabled) return null
        if (userRepository.existsByUsername(tenant.id, normalizedEmail)) {
            log.info("OTP sign-up skipped: tenant={} reason=address_is_another_username", tenant.slug)
            return null
        }
        return userRepository.save(
            User(
                tenantId = tenant.id,
                username = usernameFor(tenant.id),
                email = normalizedEmail,
                fullName = normalizedEmail.substringBefore("@"),
                passwordHash = User.SENTINEL_PASSWORD_HASH,
                emailVerified = false,
                requiredActions = emptySet<RequiredAction>(),
            ),
        )
    }

    private fun send(
        tenant: Tenant,
        user: User,
        request: SendRequest,
    ): OtpSendResult {
        // Over the account's cap the request is answered exactly like one for no account.
        val userId = requireNotNull(user.id)
        if (accountSendLimiter?.isAllowed("otp-send:${tenant.id.value}:user:${userId.value}") == false) {
            log.info("OTP send throttled: tenant={} userId={}", tenant.slug, userId.value)
            return decoy(tenant, request)
        }
        val rawCode = generateSixDigitCode()
        val challenge = store(tenant, userId, sha256Hex(rawCode), request)

        emailScope.launch {
            val deliveryFailure =
                runCatching {
                    emailPort.sendEmailOtpEmail(
                        to = user.email,
                        toName = user.fullName,
                        code = rawCode,
                        expiresInMinutes = OTP_TTL_MINUTES,
                        workspaceName = tenant.emailBranding?.brandName ?: tenant.displayName,
                        tenant = tenant,
                    )
                }.exceptionOrNull()
            if (deliveryFailure != null) {
                log.warn(
                    "OTP email delivery failed: tenantId={} userId={} reason={}",
                    tenant.id.value,
                    userId.value,
                    deliveryFailure.message,
                )
            }
        }

        auditLog.record(
            AuditEvent(
                tenantId = tenant.id,
                userId = userId,
                clientId = null,
                eventType = AuditEventType.EMAIL_OTP_SENT,
                ipAddress = request.ipAddress,
                userAgent = null,
                details =
                    mapOf(
                        "resend_count" to challenge.resendCount.toString(),
                        "originating_client_id" to (request.originatingClientId ?: ""),
                        "resources" to Json.encodeToString(challenge.resources),
                    ),
            ),
        )

        return OtpSendResult.Success(challenge.challengeId, challenge.expiresAt)
    }

    /** A challenge no code can satisfy, for a send that mails nothing. Its count still applies. */
    private fun decoy(
        tenant: Tenant,
        request: SendRequest,
    ): OtpSendResult {
        val challenge = store(tenant, null, sha256Hex(generateChallengeHandle()), request)
        return OtpSendResult.Success(challenge.challengeId, challenge.expiresAt)
    }

    private fun store(
        tenant: Tenant,
        userId: UserId?,
        codeHash: String,
        request: SendRequest,
    ): EmailOtpChallenge {
        // Only the asking browser's previous code is superseded; a code another browser holds,
        // perhaps the account owner's, keeps working.
        val replaced = request.replacing?.let { challengeRepository.deleteActive(it) } ?: 0
        val now = clock.instant()
        return challengeRepository.create(
            EmailOtpChallenge(
                userId = userId,
                tenantId = tenant.id,
                challengeId = generateChallengeHandle(),
                codeHash = codeHash,
                originatingClientId = request.originatingClientId,
                resources = request.resources.normalizedResources(),
                scope = request.scope?.normalizedScope(),
                resendCount = if (replaced > 0) 1 else 0,
                expiresAt = now.plusSeconds(OTP_TTL_MINUTES * 60),
                createdAt = now,
                lockoutKey = request.lockoutKey,
            ),
        )
    }

    /**
     * Deletes challenges, decoys included, and lockout counts a day past their use. The day's margin
     * keeps a verified challenge for a sign-in still waiting on its second factor.
     */
    fun purgeExpired(): Int {
        val before = clock.instant().minusSeconds(RETENTION_SECONDS)
        return challengeRepository.deleteExpired(before) + lockoutRepository.purgeStale(before)
    }

    fun verifyOtp(
        tenantSlug: String,
        challengeId: String,
        code: String,
        ipAddress: String? = null,
    ): OtpVerifyResult {
        val tenant =
            tenantRepository.findBySlug(tenantSlug)
                ?: return OtpVerifyResult.Failure(OtpError.TenantNotFound)

        val challenge = challengeRepository.findByChallengeId(challengeId)
        if (challenge == null || challenge.tenantId != tenant.id) {
            return reject(tenant.id, null, null, OtpError.InvalidOtp, ipAddress)
        }

        // Every step from here runs alike for a decoy and a real challenge.
        val address = ipAddress.orEmpty()
        val now = clock.instant()
        val lockedUntil = lockoutRepository.lockedUntil(tenant.id, challenge.lockoutKey, address)
        if (lockedUntil != null && lockedUntil.isAfter(now)) {
            return reject(tenant.id, challenge.userId, null, OtpError.TooManyAttempts, ipAddress)
        }

        if (challenge.isConsumed || challenge.attemptCount >= MAX_ATTEMPTS_PER_CHALLENGE) {
            return reject(tenant.id, challenge.userId, null, OtpError.TooManyAttempts, ipAddress)
        }

        if (now.isAfter(challenge.expiresAt)) {
            return reject(tenant.id, challenge.userId, null, OtpError.ChallengeExpired, ipAddress)
        }

        val attempts = challengeRepository.incrementAttempts(challenge.id!!)
        val expectedDigest = challenge.codeHash.toByteArray(Charsets.UTF_8)
        val providedDigest = sha256Hex(code.trim()).toByteArray(Charsets.UTF_8)
        val user = challenge.userId?.let { userRepository.findById(it, tenant.id) }

        if (user == null || !MessageDigest.isEqual(expectedDigest, providedDigest)) {
            return if (attempts >= MAX_ATTEMPTS_PER_CHALLENGE) {
                recordFailedChallenge(tenant, challenge, address, ipAddress)
                reject(tenant.id, challenge.userId, null, OtpError.TooManyAttempts, ipAddress)
            } else {
                reject(tenant.id, challenge.userId, null, OtpError.InvalidOtp, ipAddress)
            }
        }

        challengeRepository.markConsumed(challenge.id, now)
        if (!user.emailVerified) {
            userRepository.update(user.copy(emailVerified = true))
        }
        lockoutRepository.clear(tenant.id, challenge.lockoutKey, address)

        applyClientDefaultRolesGrant(
            tenant.id,
            user.id!!,
            challenge.originatingClientId,
            applicationRepository,
            roleRepository,
        )

        val originatingClient =
            challenge.originatingClientId?.let { applicationRepository.findByClientId(tenant.id, it) }
        auditLog.record(
            AuditEvent(
                tenantId = tenant.id,
                userId = user.id,
                clientId = originatingClient?.id,
                eventType = AuditEventType.EMAIL_OTP_VERIFIED,
                ipAddress = ipAddress,
                userAgent = null,
                details = mapOf("challenge_id" to challenge.challengeId),
            ),
        )

        return OtpVerifyResult.Success(user.id, challenge.challengeId, challenge.originatingClientId)
    }

    /**
     * Issues the authorization code for a challenge whose email code was already verified, once
     * the caller has settled the second factor. Verifying the code and issuing the authorization
     * code are separate steps so that nothing a client can redeem exists before MFA passes.
     * [withSecondFactor] adds the second factor the caller verified to the email code's `amr`. The
     * challenge is spent by the code, so it is exchanged at most once.
     */
    fun issueAuthorizationCode(
        tenantSlug: String,
        challengeId: String,
        userId: UserId,
        withSecondFactor: (firstFactor: List<String>) -> List<String> = { it },
    ): OtpCodeResult {
        val tenant = tenantRepository.findBySlug(tenantSlug)
        val challenge = challengeRepository.findByChallengeId(challengeId)
        val refused = exchangeRefusal(tenant, challenge, userId, clock.instant())
        if (tenant == null || challenge == null || refused != null) {
            return OtpCodeResult.Failure(refused ?: OtpError.InvalidOtp)
        }
        return issueAuthorizationCodeFor(tenant, userId, challenge, withSecondFactor)
    }

    /**
     * Why [issueAuthorizationCode] would refuse this sign-in now, or null when it can still be
     * exchanged. Read-only, so callers can refuse a spent or expired sign-in before a second factor.
     */
    fun exchangeable(
        tenantSlug: String,
        challengeId: String,
        userId: UserId,
    ): OtpError? =
        exchangeRefusal(
            tenantRepository.findBySlug(tenantSlug),
            challengeRepository.findByChallengeId(challengeId),
            userId,
            clock.instant(),
        )

    /**
     * A challenge spent on wrong codes counts against the IP address that spent it, for whoever the
     * code was asked for. At the workspace's threshold that address is refused for the lockout
     * duration; the account itself, and every other address, carry on.
     */
    private fun recordFailedChallenge(
        tenant: Tenant,
        challenge: EmailOtpChallenge,
        address: String,
        ipAddress: String?,
    ) {
        val threshold = tenant.securityConfig.emailOtpLockoutThreshold
        if (threshold <= 0) return
        val lockMinutes = tenant.securityConfig.lockoutDurationMinutes.coerceAtLeast(1)
        val locked =
            lockoutRepository.recordFailedChallenge(
                tenantId = tenant.id,
                lockoutKey = challenge.lockoutKey,
                ipAddress = address,
                threshold = threshold,
                lockUntil = clock.instant().plusSeconds(lockMinutes * 60L),
            )
        if (!locked) return
        auditLog.record(
            AuditEvent(
                tenantId = tenant.id,
                userId = challenge.userId,
                clientId = null,
                eventType = AuditEventType.EMAIL_OTP_LOCKOUT,
                ipAddress = ipAddress,
                userAgent = null,
                details =
                    mapOf(
                        "reason" to "verify_otp_abuse",
                        "scope" to "ip_address",
                        "threshold" to threshold.toString(),
                        "lockout_minutes" to lockMinutes.toString(),
                    ),
            ),
        )
    }

    // Back-channel issuance — PKCE not required (ADR-15). The scope is narrowed exactly as the token
    // endpoint narrows it (ADR-23), so a code is never issued for a scope its exchange would refuse.
    private fun issueAuthorizationCodeFor(
        tenant: Tenant,
        userId: UserId,
        challenge: EmailOtpChallenge,
        withSecondFactor: (List<String>) -> List<String>,
    ): OtpCodeResult {
        val invalidClient = OtpCodeResult.Failure(OtpError.InvalidClient)
        val clientIdString = challenge.originatingClientId
        if (clientIdString.isNullOrBlank()) return invalidClient
        val client = applicationRepository.findByClientId(tenant.id, clientIdString) ?: return invalidClient
        if (!client.enabled) return invalidClient
        val redirectUri = client.redirectUris.firstOrNull() ?: return invalidClient
        val resources = challengeResourcesFor(tenant, client.id, challenge.resources) ?: return invalidClient
        val requestedScopes = (challenge.scope ?: DEFAULT_SCOPE).split(' ').filter { it.isNotBlank() }
        val narrowing =
            ScopeNarrower.narrow(
                requestedScopes,
                resources,
                resourceServerRepository.findAllowedScopes(client.id),
            )
        if (narrowing is OAuthService.ScopeNarrowing.InvalidScope) {
            return OtpCodeResult.Failure(OtpError.InvalidScope)
        }
        if (challengeRepository.deleteVerified(challenge.challengeId) != 1) {
            return OtpCodeResult.Failure(OtpError.InvalidOtp)
        }

        val now = clock.instant()
        val authCode =
            authorizationCodeRepository.save(
                AuthorizationCode(
                    code = generateAuthCode(),
                    tenantId = tenant.id,
                    clientId = client.id,
                    userId = userId,
                    redirectUri = redirectUri,
                    scopes = requestedScopes.joinToString(" "),
                    expiresAt = now.plusSeconds(AUTH_CODE_TTL_SECONDS),
                    createdAt = now,
                    authTime = now,
                    resources = resources.map { it.identifier },
                    amr = withSecondFactor(listOf(AuthMethods.ONE_TIME_CODE)),
                ),
            )
        userRepository.recordSignIn(userId, now)
        return OtpCodeResult.Success(authCode.code, authCode.expiresAt, authCode.redirectUri)
    }

    private fun challengeResourcesFor(
        tenant: Tenant,
        clientPk: ApplicationId,
        requestedResources: List<String>,
    ): List<ResourceServer>? {
        val challengeResources = requestedResources.normalizedResources()
        if (challengeResources.isEmpty()) return emptyList()
        val authorized = resourceServerRepository.listAuthorizedFor(clientPk).map { it.identifier }.toSet()
        val resourcesByIdentifier =
            resourceServerRepository
                .findByIdentifiers(tenant.id, challengeResources.toSet())
                .associateBy { it.identifier }
        return challengeResources.map { identifier ->
            resourcesByIdentifier[identifier]?.takeIf { it.enabled && identifier in authorized } ?: return null
        }
    }

    private fun List<String>.normalizedResources(): List<String> =
        map { it.trim() }.filter { it.isNotBlank() }.distinct()

    private fun String.normalizedScope(): String? =
        split(' ')
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(" ")
            .ifBlank { null }

    private fun reject(
        tenantId: TenantId,
        userId: UserId?,
        clientId: com.kauth.domain.model.ApplicationId?,
        error: OtpError,
        ipAddress: String?,
    ): OtpVerifyResult.Failure {
        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = userId,
                clientId = clientId,
                eventType = AuditEventType.EMAIL_OTP_REJECTED,
                ipAddress = ipAddress,
                userAgent = null,
                details = mapOf("reason" to error.code),
            ),
        )
        return OtpVerifyResult.Failure(error)
    }

    /** Who a code was asked for, as stored: a hash, so an unknown identifier is never kept in clear. */
    private fun lockoutKeyFor(typed: String): String = sha256Hex(typed.trim().lowercase())

    private fun generateSixDigitCode(): String = "%06d".format(SECURE_RANDOM.nextInt(1_000_000))

    /** Never the address: the username goes out as `preferred_username` to every application. */
    private fun usernameFor(tenantId: TenantId): String = usernameGenerator.opaque(tenantId)

    private fun generateChallengeHandle(): String {
        val bytes = ByteArray(32)
        SECURE_RANDOM.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun generateAuthCode(): String = "${UUID.randomUUID()}${UUID.randomUUID()}".replace("-", "")
}

sealed class OtpSendResult {
    data class Success(
        val challengeId: String,
        val expiresAt: Instant,
    ) : OtpSendResult()

    data class Failure(
        val error: OtpError,
    ) : OtpSendResult()
}

sealed class OtpVerifyResult {
    data class Success(
        val userId: UserId,
        val challengeId: String,
        val originatingClientId: String?,
    ) : OtpVerifyResult()

    data class Failure(
        val error: OtpError,
    ) : OtpVerifyResult()
}

sealed class OtpCodeResult {
    data class Success(
        val authorizationCode: String,
        val codeExpiresAt: Instant,
        val redirectUri: String,
    ) : OtpCodeResult()

    data class Failure(
        val error: OtpError,
    ) : OtpCodeResult()
}

enum class OtpError(
    val code: String,
) {
    TenantNotFound("tenant_not_found"),
    InvalidOtp("invalid_otp"),
    ChallengeExpired("challenge_expired"),
    TooManyAttempts("too_many_attempts"),
    InvalidClient("invalid_client"),
    InvalidScope("invalid_scope"),
}

/** Why a verified email challenge can't be exchanged for [userId] at [now], or null when it can. */
private fun exchangeRefusal(
    tenant: Tenant?,
    challenge: EmailOtpChallenge?,
    userId: UserId,
    now: Instant,
): OtpError? {
    if (tenant == null) return OtpError.TenantNotFound
    val verifiedAt =
        challenge?.takeIf { it.tenantId == tenant.id && it.userId == userId }?.consumedAt
            ?: return OtpError.InvalidOtp
    return OtpError.ChallengeExpired.takeIf {
        now.isAfter(verifiedAt.plusSeconds(EmailOtpService.VERIFIED_CHALLENGE_TTL_SECONDS))
    }
}
