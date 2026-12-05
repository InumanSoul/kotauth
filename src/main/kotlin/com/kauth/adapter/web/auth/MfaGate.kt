package com.kauth.adapter.web.auth

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AuthMethods
import com.kauth.domain.model.SecondFactor
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.port.RoleRepository
import com.kauth.domain.service.EmailConfirmationService
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.OAuthService
import com.kauth.infrastructure.EncryptionService
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respondRedirect
import java.time.Instant

internal const val MFA_PENDING_COOKIE = "KOTAUTH_MFA_PENDING"
internal const val MFA_PENDING_TTL_SECONDS = 300L

// The pending MFA challenge: `userId|slug|timestampMillis|firstFactorAmr` (amr comma-separated).
private const val MFA_PENDING_FIELD_COUNT = 4
private const val MFA_PENDING_SLUG = 1
private const val MFA_PENDING_ISSUED_AT = 2
private const val MFA_PENDING_FIRST_FACTOR = 3

internal enum class MfaStep { PROCEED, CHALLENGE, ENROLLMENT_REQUIRED }

/**
 * Decides what a sign-in owes the second factor once its first factor has passed. Every sign-in
 * path that ends in an authorization code goes through here, so a method the user did not pick
 * can never be a way around the one they enrolled.
 */
internal class MfaGate(
    private val mfaService: MfaService?,
    private val roleRepository: RoleRepository?,
    private val emailConfirmation: EmailConfirmationService? = null,
    /** Whether this caller can ask for a passkey as the second factor; the headless API cannot. */
    private val passkeyStepAvailable: Boolean = false,
) {
    /** The user whose sign-in waits for their email to be confirmed, or null to go on. */
    fun heldForEmail(
        userId: UserId,
        tenant: Tenant,
        firstFactor: List<String>,
    ): User? = emailConfirmation?.holdFor(userId, tenant, firstFactor)

    /** An SSO session may skip the sign-in page only for a user whose email needs nothing more. */
    fun emailConfirmed(
        userId: UserId,
        tenant: Tenant,
    ): Boolean = emailConfirmation?.hasConfirmed(userId, tenant) != false

    /**
     * [multiFactorRequested] is a client asking for a multi-factor sign-in through `acr_values`.
     * An authenticator app is always challenged. A passkey alone is asked for only when this
     * sign-in requires a second factor: it satisfies the requirement, it doesn't create one (ADR-34).
     */
    fun stepFor(
        userId: UserId,
        tenant: Tenant,
        clientId: String?,
        multiFactorRequested: Boolean = false,
    ): MfaStep {
        val service = mfaService ?: return MfaStep.PROCEED
        val factor = secondFactorFor(userId, tenant)
        if (factor.acceptsCode) return MfaStep.CHALLENGE
        val required = multiFactorRequested || policyRequires(service, userId, tenant)
        return when {
            !required -> MfaStep.PROCEED
            factor.acceptsPasskey -> MfaStep.CHALLENGE
            else -> MfaStep.ENROLLMENT_REQUIRED
        }
    }

    private fun policyRequires(
        service: MfaService,
        userId: UserId,
        tenant: Tenant,
    ): Boolean {
        val policy = tenant.mfaPolicy
        if (policy == "optional") return false
        val roles =
            if (policy == "required_admins") {
                roleRepository?.resolveEffectiveRoles(userId, tenant.id).orEmpty()
            } else {
                emptyList()
            }
        return service.isMfaRequired(policy, roles)
    }

    /** The second factors [userId] can answer this caller's challenge with. */
    fun secondFactorFor(
        userId: UserId,
        tenant: Tenant,
    ): SecondFactor {
        val factor = mfaService?.secondFactorFor(userId, tenant) ?: return SecondFactor.NONE
        return if (passkeyStepAvailable) factor else factor.withoutPasskey()
    }
}

/**
 * Finishes a sign-in whose first factor has passed: challenges the second factor when the user
 * has one, sends them to set one up when the workspace requires one they lack, and otherwise
 * issues the authorization code. Returns the URL to send the browser to, or null once
 * [renderError] has responded.
 *
 * [firstFactor] is the `amr` of what the user just proved. One that is already multi-factor, such
 * as a passkey with user verification, owes nothing more.
 */
internal suspend fun ApplicationCall.signInRedirectUrl(
    gate: MfaGate,
    slug: String,
    userId: UserId,
    tenant: Tenant,
    oauthParams: AuthView.OAuthParams,
    ipAddress: String?,
    ssoTtlSeconds: Long,
    secure: Boolean,
    oauthService: OAuthService,
    encryptionService: EncryptionService,
    renderError: suspend (message: String) -> Unit,
    firstFactor: List<String>,
): String? {
    // Refuse a user of another workspace before anything else, so not even the challenge starts.
    if (!oauthService.userCanSignIn(userId, tenant.id)) {
        renderError(EnglishStrings.SIGN_IN_WRONG_WORKSPACE)
        return null
    }
    // A workspace that requires a confirmed email issues nothing until the person has confirmed it.
    gate.heldForEmail(userId, tenant, firstFactor)?.let { user ->
        return holdForEmailConfirmation(
            slug,
            ConfirmPending(userId, user.email, ConfirmOrigin.SIGN_IN, firstFactor, oauthParams),
            encryptionService,
            secure,
        )
    }
    if (!AuthMethods.isMultiFactor(firstFactor)) {
        when (gate.stepFor(userId, tenant, oauthParams.clientId, oauthParams.requiresMultiFactor)) {
            MfaStep.ENROLLMENT_REQUIRED ->
                return startMfaEnrollment(slug, userId, firstFactor, oauthParams, encryptionService, secure)
            MfaStep.CHALLENGE ->
                return startMfaChallenge(slug, userId, firstFactor, oauthParams, encryptionService, secure)
            MfaStep.PROCEED -> Unit
        }
    }
    return buildAuthorizationCodeRedirectUrl(
        slug = slug,
        userId = userId,
        tenantId = tenant.id,
        oauthParams = oauthParams,
        ipAddress = ipAddress,
        authTime = Instant.now(),
        amr = firstFactor,
        ssoTtlSeconds = ssoTtlSeconds,
        secure = secure,
        oauthService = oauthService,
        encryptionService = encryptionService,
        renderError = renderError,
    )
}

/** [signInRedirectUrl] for callers that answer with a redirect. */
internal suspend fun ApplicationCall.finishSignIn(
    gate: MfaGate,
    slug: String,
    userId: UserId,
    tenant: Tenant,
    oauthParams: AuthView.OAuthParams,
    ipAddress: String?,
    ssoTtlSeconds: Long,
    secure: Boolean,
    oauthService: OAuthService,
    encryptionService: EncryptionService,
    renderError: suspend (message: String) -> Unit,
    firstFactor: List<String>,
) {
    val url =
        signInRedirectUrl(
            gate = gate,
            slug = slug,
            userId = userId,
            tenant = tenant,
            oauthParams = oauthParams,
            ipAddress = ipAddress,
            ssoTtlSeconds = ssoTtlSeconds,
            secure = secure,
            oauthService = oauthService,
            encryptionService = encryptionService,
            renderError = renderError,
            firstFactor = firstFactor,
        ) ?: return
    respondRedirect(url)
}

private fun ApplicationCall.startMfaChallenge(
    slug: String,
    userId: UserId,
    firstFactor: List<String>,
    oauthParams: AuthView.OAuthParams,
    encryptionService: EncryptionService,
    secure: Boolean,
): String {
    response.cookies.append(
        name = MFA_PENDING_COOKIE,
        value =
            encryptionService.signCookie(
                "${userId.value}|$slug|${System.currentTimeMillis()}|${firstFactor.joinToString(",")}",
            ),
        maxAge = MFA_PENDING_TTL_SECONDS,
        httpOnly = true,
        secure = secure,
        path = "/t/$slug",
    )
    // The challenge page reads the OAuth request back from this cookie. Social sign-in carries it
    // through the provider round trip in its own state, so it is written fresh here for every path.
    setAuthContextCookie(oauthParams, slug, encryptionService, secure)
    return "/t/$slug/mfa-challenge"
}

/** A sign-in whose first factor has passed and that waits on its second, read from [MFA_PENDING_COOKIE]. */
internal data class MfaPending(
    val userId: UserId,
    val issuedAtMillis: Long,
    val firstFactor: List<String>,
) {
    fun isExpired(nowMillis: Long = System.currentTimeMillis()): Boolean =
        nowMillis - issuedAtMillis > MFA_PENDING_TTL_SECONDS * 1000

    /** Ties a passkey challenge to this one pending sign-in: the moment it was issued. */
    val binding: String get() = issuedAtMillis.toString()
}

/**
 * The pending sign-in of this workspace, or null when the cookie is missing, unsigned, malformed
 * or minted for another workspace. The signature proves only that we minted it; comparing the
 * slug is what makes it this workspace's.
 */
internal fun ApplicationCall.mfaPending(
    encryptionService: EncryptionService,
    slug: String,
): MfaPending? {
    val raw = request.cookies[MFA_PENDING_COOKIE]?.takeIf { it.isNotBlank() } ?: return null
    val parts = encryptionService.verifyCookie(raw)?.split("|") ?: return null
    if (parts.size != MFA_PENDING_FIELD_COUNT || parts[MFA_PENDING_SLUG] != slug) return null
    return MfaPending(
        userId = UserId(parts[0].toIntOrNull() ?: return null),
        issuedAtMillis = parts[MFA_PENDING_ISSUED_AT].toLongOrNull() ?: return null,
        firstFactor = parts[MFA_PENDING_FIRST_FACTOR].split(",").filter { it.isNotBlank() },
    )
}

internal fun ApplicationCall.clearMfaPending(
    slug: String,
    secure: Boolean,
) {
    response.cookies.append(
        name = MFA_PENDING_COOKIE,
        value = "",
        maxAge = 0L,
        path = "/t/$slug",
        httpOnly = true,
        secure = secure,
    )
}
