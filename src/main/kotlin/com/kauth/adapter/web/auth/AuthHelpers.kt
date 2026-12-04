package com.kauth.adapter.web.auth

import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.ViewContext
import com.kauth.domain.model.AuthMethods
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.UserId
import com.kauth.domain.service.AuthError
import com.kauth.domain.service.OAuthError
import com.kauth.domain.service.OAuthResult
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.SocialLoginError
import com.kauth.domain.service.SocialLoginNeedsRegistration
import com.kauth.infrastructure.EncryptionService
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.util.AttributeKey
import java.time.Instant

data class AuthTenantContext(
    val slug: String,
    val tenant: Tenant?,
    val theme: TenantTheme,
    val workspaceName: String,
    val viewContext: ViewContext,
)

internal val AuthTenantAttr = AttributeKey<AuthTenantContext>("AuthTenantContext")

internal suspend fun oauthError(
    call: ApplicationCall,
    error: String,
    description: String,
    status: HttpStatusCode = HttpStatusCode.BadRequest,
) {
    call.respond(
        status,
        mapOf(
            "error" to error,
            "error_description" to description,
        ),
    )
}

internal fun extractBearerToken(call: ApplicationCall): String? {
    val auth = call.request.headers["Authorization"] ?: return null
    if (!auth.startsWith("Bearer ", ignoreCase = true)) return null
    return auth.removePrefix("Bearer ").removePrefix("bearer ").trim()
}

internal fun extractClientCredentials(
    call: ApplicationCall,
    params: Parameters,
): Pair<String?, String?> {
    val auth = call.request.headers["Authorization"]
    if (auth != null && auth.startsWith("Basic ", ignoreCase = true)) {
        val decoded =
            java.util.Base64
                .getDecoder()
                .decode(auth.removePrefix("Basic ").trim())
                .toString(Charsets.UTF_8)
        val sep = decoded.indexOf(':')
        if (sep > 0) {
            return decoded.substring(0, sep) to decoded.substring(sep + 1)
        }
    }
    return params["client_id"] to params["client_secret"]
}

internal fun Parameters.toOAuthParams() =
    AuthView.OAuthParams(
        responseType = this["response_type"],
        clientId = this["oauth_client_id"] ?: this["client_id"],
        redirectUri = this["redirect_uri"],
        scope = this["scope"],
        state = this["state"],
        codeChallenge = this["code_challenge"],
        codeChallengeMethod = this["code_challenge_method"],
        nonce = this["nonce"],
        resources = getAll("resource").orEmpty().map { it.trim() }.filter { it.isNotBlank() },
        acrValues = this["acr_values"]?.takeIf { it.isNotBlank() },
        forceConsent = this["prompt"] == "consent",
    )

// -- Server-side OAuth context cookie ------------------------------------------

private const val AUTH_CONTEXT_COOKIE = "KOTAUTH_AUTH_CONTEXT"

// Auth-context cookie field indices — must stay in sync with setAuthContextCookie.
private const val AUTH_CTX_RESPONSE_TYPE = 0
private const val AUTH_CTX_CLIENT_ID = 1
private const val AUTH_CTX_REDIRECT_URI = 2
private const val AUTH_CTX_SCOPE = 3
private const val AUTH_CTX_STATE = 4
private const val AUTH_CTX_CODE_CHALLENGE = 5
private const val AUTH_CTX_CODE_CHALLENGE_METHOD = 6
private const val AUTH_CTX_NONCE = 7
private const val AUTH_CTX_TIMESTAMP = 8
private const val AUTH_CTX_OTP_CHALLENGE_ID = 9
private const val AUTH_CTX_OTP_EMAIL = 10
private const val AUTH_CTX_RESOURCES = 11
private const val AUTH_CTX_ACR_VALUES = 12
private const val AUTH_CTX_FORCE_CONSENT = 13
private const val AUTH_CTX_LOGIN_IDENTIFIER = 14
private const val AUTH_CTX_OTP_BY_IDENTIFIER = 15

private const val AUTH_CTX_MIN_FIELDS = AUTH_CTX_TIMESTAMP + 1 // base OAuth params
private const val AUTH_CTX_MIN_OTP_FIELDS = AUTH_CTX_OTP_EMAIL + 1 // OTP context required

/**
 * Stores OAuth params in a signed cookie scoped to `/t/{slug}`.
 * Replaces hidden form fields — survives page refreshes, URL changes, and incognito mode.
 */
internal fun ApplicationCall.setAuthContextCookie(
    params: AuthView.OAuthParams,
    slug: String,
    encryptionService: EncryptionService,
    secure: Boolean = false,
    otpChallengeId: String? = null,
    otpEmail: String? = null,
    otpByIdentifier: Boolean = false,
) {
    val payload =
        listOf(
            params.responseType ?: "",
            params.clientId ?: "",
            params.redirectUri ?: "",
            params.scope ?: "",
            params.state ?: "",
            params.codeChallenge ?: "",
            params.codeChallengeMethod ?: "",
            params.nonce ?: "",
            System.currentTimeMillis().toString(),
            otpChallengeId ?: "",
            otpEmail?.let(::encodeCookieField).orEmpty(),
            params.resources.joinToString(","),
            params.acrValues.orEmpty(),
            if (params.forceConsent) "1" else "",
            params.loginIdentifier?.let(::encodeCookieField).orEmpty(),
            if (otpByIdentifier) "1" else "",
        ).joinToString("|")
    response.cookies.append(
        name = AUTH_CONTEXT_COOKIE,
        value = encryptionService.signCookie(payload),
        maxAge = 300L,
        httpOnly = true,
        secure = secure,
        path = "/t/$slug",
        // Lax: sent when another site links here, never on its form posts (login CSRF).
        extensions = mapOf("SameSite" to "Lax"),
    )
}

/** Reads and validates the OAuth context cookie. Returns null if missing, expired, or tampered. */
internal fun ApplicationCall.getAuthContext(encryptionService: EncryptionService): AuthView.OAuthParams? {
    val raw = request.cookies[AUTH_CONTEXT_COOKIE] ?: return null
    val payload = encryptionService.verifyCookie(raw) ?: return null
    val parts = payload.split("|")
    if (parts.size < AUTH_CTX_MIN_FIELDS) return null
    val timestamp = parts[AUTH_CTX_TIMESTAMP].toLongOrNull() ?: return null
    if (System.currentTimeMillis() - timestamp > 300_000) return null
    val resources =
        if (parts.size > AUTH_CTX_RESOURCES && parts[AUTH_CTX_RESOURCES].isNotBlank()) {
            parts[AUTH_CTX_RESOURCES].split(",").filter { it.isNotBlank() }
        } else {
            emptyList()
        }
    val params =
        AuthView.OAuthParams(
            responseType = parts[AUTH_CTX_RESPONSE_TYPE].ifBlank { null },
            clientId = parts[AUTH_CTX_CLIENT_ID].ifBlank { null },
            redirectUri = parts[AUTH_CTX_REDIRECT_URI].ifBlank { null },
            scope = parts[AUTH_CTX_SCOPE].ifBlank { null },
            state = parts[AUTH_CTX_STATE].ifBlank { null },
            codeChallenge = parts[AUTH_CTX_CODE_CHALLENGE].ifBlank { null },
            codeChallengeMethod = parts[AUTH_CTX_CODE_CHALLENGE_METHOD].ifBlank { null },
            nonce = parts[AUTH_CTX_NONCE].ifBlank { null },
            resources = resources,
            acrValues = parts.getOrNull(AUTH_CTX_ACR_VALUES)?.ifBlank { null },
            forceConsent = parts.getOrNull(AUTH_CTX_FORCE_CONSENT) == "1",
            loginIdentifier = parts.getOrNull(AUTH_CTX_LOGIN_IDENTIFIER)?.let(::decodeCookieField),
        )
    return if (params.isOAuthFlow) params else null
}

// An identifier may hold the `|` the payload is split on, so it is carried base64url-encoded.
private fun encodeCookieField(value: String): String =
    java.util.Base64
        .getUrlEncoder()
        .withoutPadding()
        .encodeToString(value.toByteArray(Charsets.UTF_8))

private fun decodeCookieField(value: String): String? =
    value.takeIf { it.isNotEmpty() }?.let {
        runCatching {
            String(
                java.util.Base64
                    .getUrlDecoder()
                    .decode(it),
                Charsets.UTF_8,
            )
        }.getOrNull()
    }

/** The pending email code: its challenge, and what was typed to ask for it (an address or an identifier). */
data class OtpFlowContext(
    val challengeId: String,
    val email: String,
    val byIdentifier: Boolean = false,
)

/** Reads the OTP challenge ID + email carried alongside OAuth params in the auth-context cookie. */
internal fun ApplicationCall.getOtpFlowContext(encryptionService: EncryptionService): OtpFlowContext? {
    val raw = request.cookies[AUTH_CONTEXT_COOKIE] ?: return null
    val payload = encryptionService.verifyCookie(raw) ?: return null
    val parts = payload.split("|")
    if (parts.size < AUTH_CTX_MIN_OTP_FIELDS) return null
    val timestamp = parts[AUTH_CTX_TIMESTAMP].toLongOrNull() ?: return null
    if (System.currentTimeMillis() - timestamp > 300_000) return null
    val challengeId = parts[AUTH_CTX_OTP_CHALLENGE_ID].ifBlank { null } ?: return null
    val email = decodeCookieField(parts[AUTH_CTX_OTP_EMAIL]) ?: return null
    return OtpFlowContext(challengeId, email, parts.getOrNull(AUTH_CTX_OTP_BY_IDENTIFIER) == "1")
}

/**
 * Writes the open OAuth flow back with a fresh timestamp, so a page that takes a while to fill in
 * (sign-up, the sign-in after it) does not outlive the flow. Does nothing outside a flow.
 */
internal fun ApplicationCall.renewAuthContextCookie(
    slug: String,
    encryptionService: EncryptionService,
    secure: Boolean,
) {
    val params = getAuthContext(encryptionService) ?: return
    setAuthContextCookie(params, slug, encryptionService, secure)
}

/** Clears the auth context cookie after successful code issuance. */
internal fun ApplicationCall.clearAuthContextCookie(slug: String) {
    response.cookies.append(
        name = AUTH_CONTEXT_COOKIE,
        value = "",
        maxAge = 0L,
        httpOnly = true,
        path = "/t/$slug",
    )
}

// -- SSO session cookie (OIDC silent auth) -------------------------------------

private const val SSO_COOKIE = "KOTAUTH_SSO"

// v2 replaced v1's MFA flag (`1`/`0`) with the sign-in's `amr`, comma-separated. v1 cookies still parse.
private const val SSO_COOKIE_VERSION = "v2"
private const val SSO_COOKIE_VERSION_1 = "v1"

/**
 * Witness of a successful interactive authentication, scoped to `/t/{slug}`.
 *
 * Read by GET /authorize when honoring `prompt=none` to issue an authorization
 * code without re-prompting the user (OIDC Core §3.1.2.1). The `authTime` value
 * is the moment the user proved possession of their credentials — for MFA
 * flows it is the MFA completion time (Keycloak convention), not the
 * first-factor time. It surfaces as the `auth_time` claim in subsequent ID
 * tokens, and is the value `max_age` is checked against.
 */
internal data class SsoCookieData(
    val userId: Int,
    val tenantId: Int,
    val authTime: Instant,
    val amr: List<String>,
    val expiresAt: Instant,
) {
    val mfaCompleted: Boolean get() = AuthMethods.isMultiFactor(amr)
}

internal fun ApplicationCall.setSsoCookie(
    data: SsoCookieData,
    slug: String,
    encryptionService: EncryptionService,
    secure: Boolean = false,
) {
    val payload =
        listOf(
            SSO_COOKIE_VERSION,
            data.userId.toString(),
            data.tenantId.toString(),
            data.authTime.epochSecond.toString(),
            data.amr.joinToString(","),
            data.expiresAt.epochSecond.toString(),
        ).joinToString("|")
    val maxAge = (data.expiresAt.epochSecond - Instant.now().epochSecond).coerceAtLeast(0L)
    response.cookies.append(
        name = SSO_COOKIE,
        value = encryptionService.signCookie(payload),
        maxAge = maxAge,
        httpOnly = true,
        secure = secure,
        path = "/t/$slug",
        extensions = mapOf("SameSite" to "Lax"),
    )
}

internal fun ApplicationCall.getSsoCookie(encryptionService: EncryptionService): SsoCookieData? {
    val raw = request.cookies[SSO_COOKIE] ?: return null
    val payload = encryptionService.verifyCookie(raw) ?: return null
    val parts = payload.split("|")
    if (parts.size != 6) return null
    val userId = parts[1].toIntOrNull() ?: return null
    val tenantId = parts[2].toIntOrNull() ?: return null
    val authTime = parts[3].toLongOrNull()?.let(Instant::ofEpochSecond) ?: return null
    val amr =
        when (parts[0]) {
            SSO_COOKIE_VERSION -> parts[4].split(",").filter { it.isNotBlank() }
            // A v1 cookie knew only whether MFA was done, not which methods.
            SSO_COOKIE_VERSION_1 ->
                when (parts[4]) {
                    "0" -> emptyList()
                    "1" -> listOf(AuthMethods.MULTI_FACTOR)
                    else -> return null
                }
            else -> return null
        }
    val expiresAt = parts[5].toLongOrNull()?.let(Instant::ofEpochSecond) ?: return null
    if (Instant.now().isAfter(expiresAt)) return null
    return SsoCookieData(userId, tenantId, authTime, amr, expiresAt)
}

internal fun ApplicationCall.clearSsoCookie(slug: String) {
    response.cookies.append(
        name = SSO_COOKIE,
        value = "",
        maxAge = 0L,
        httpOnly = true,
        path = "/t/$slug",
    )
}

internal fun parseQueryStringToOAuthParams(qs: String): AuthView.OAuthParams {
    if (qs.isBlank()) return AuthView.OAuthParams()
    val normalized = if (qs.startsWith("?")) qs.substring(1) else qs
    if (normalized.isBlank()) return AuthView.OAuthParams()
    val pairs =
        normalized
            .split("&")
            .mapNotNull {
                val idx = it.indexOf('=')
                if (idx < 0) {
                    null
                } else {
                    val k = java.net.URLDecoder.decode(it.substring(0, idx), "UTF-8")
                    val v = java.net.URLDecoder.decode(it.substring(idx + 1), "UTF-8")
                    k to v
                }
            }
    val map = pairs.toMap()
    return AuthView.OAuthParams(
        responseType = map["response_type"],
        clientId = map["oauth_client_id"] ?: map["client_id"],
        redirectUri = map["redirect_uri"],
        scope = map["scope"],
        state = map["state"],
        codeChallenge = map["code_challenge"],
        codeChallengeMethod = map["code_challenge_method"],
        nonce = map["nonce"],
        resources = pairs.filter { it.first == "resource" && it.second.isNotBlank() }.map { it.second },
        acrValues = map["acr_values"]?.takeIf { it.isNotBlank() },
        forceConsent = map["prompt"] == "consent",
    )
}

internal fun encodeParam(value: String): String = java.net.URLEncoder.encode(value, "UTF-8")

// -- Error message mappers ------------------------------------------------

internal fun OAuthError.toErrorCode(): String =
    when (this) {
        is OAuthError.TenantNotFound -> "invalid_request"
        is OAuthError.InvalidClient -> "invalid_client"
        is OAuthError.UnauthorizedClient -> "unauthorized_client"
        is OAuthError.InvalidGrant -> "invalid_grant"
        is OAuthError.InvalidRequest -> "invalid_request"
        is OAuthError.InvalidRedirectUri -> "invalid_request"
        is OAuthError.PkceRequired -> "invalid_request"
        is OAuthError.UnsupportedGrantType -> "unsupported_grant_type"
        is OAuthError.InvalidTarget -> "invalid_target"
        is OAuthError.InvalidScope -> "invalid_scope"
        is OAuthError.ConsentRequired -> "consent_required"
        is OAuthError.UserInactive -> "access_denied"
    }

internal fun OAuthError.toDescription(): String =
    when (this) {
        is OAuthError.TenantNotFound -> "Tenant not found"
        is OAuthError.InvalidClient -> this.reason
        is OAuthError.UnauthorizedClient -> this.reason
        is OAuthError.InvalidGrant -> this.reason
        is OAuthError.InvalidRequest -> this.reason
        is OAuthError.InvalidRedirectUri -> "Invalid redirect_uri: ${this.uri}"
        is OAuthError.PkceRequired -> "PKCE is required for public clients"
        is OAuthError.UnsupportedGrantType -> "Unsupported grant type"
        is OAuthError.InvalidTarget -> this.reason
        is OAuthError.InvalidScope -> "scopes ${this.rejected} are not declared by the targeted APIs"
        is OAuthError.ConsentRequired -> "The user has not approved this application"
        is OAuthError.UserInactive -> "The user cannot sign in"
    }

internal fun AuthError.toMessage(): String =
    when (this) {
        is AuthError.InvalidCredentials -> EnglishStrings.LOGIN_INVALID_CREDENTIALS
        is AuthError.TenantNotFound -> "Tenant not found."
        is AuthError.RegistrationDisabled -> "Registration is not enabled for this tenant."
        is AuthError.UserAlreadyExists -> "That username is already taken."
        is AuthError.EmailAlreadyExists -> "An account with that email already exists."
        is AuthError.WeakPassword -> "Password must be at least $minLength characters."
        is AuthError.ValidationError -> this.message
        is AuthError.IdentifierCollision -> this.message
        // Collapsed to the generic message — these states would otherwise let an attacker
        // enumerate accounts (lockout, pending invite, expired/forced-change flags).
        is AuthError.PasswordExpired -> EnglishStrings.LOGIN_INVALID_CREDENTIALS
        is AuthError.AccountLocked -> EnglishStrings.LOGIN_INVALID_CREDENTIALS
        is AuthError.PendingSetup -> EnglishStrings.LOGIN_INVALID_CREDENTIALS
        is AuthError.PasswordChangeRequired -> EnglishStrings.LOGIN_INVALID_CREDENTIALS
        is AuthError.PasswordLoginDisabled ->
            "Password sign-in is disabled for this workspace. " +
                "Use the email link option or sign in with a configured social provider."
    }

internal fun SocialLoginError.toMessage(): String =
    @Suppress("ktlint:standard:max-line-length")
    when (this) {
        is SocialLoginError.TenantNotFound -> "Tenant not found."
        is SocialLoginError.ProviderNotConfigured ->
            "Social login with this provider is not configured for this tenant."
        is SocialLoginError.EmailNotProvided ->
            "Your social account did not provide an email address. Please use username/password login or grant email access."
        is SocialLoginError.UserDisabled -> "Your account has been disabled."
        is SocialLoginError.AccountCreationFailed -> "Failed to create an account. Please try again or contact support."
        is SocialLoginError.RegistrationDisabled -> "Account registration is not enabled for this workspace."
        is SocialLoginError.UsernameConflict -> "That username is already taken. Please choose a different one."
        is SocialLoginError.LinkRequiresEmailVerification ->
            "This email is already in use. Verify it with your social provider, then sign in again."
        is SocialLoginError.InvalidUsername -> this.reason
        is SocialLoginError.InvalidName -> this.reason
        is SocialLoginError.ProviderError ->
            "An error occurred communicating with the identity provider. Please try again."
        is SocialLoginError.InternalError -> "An internal error occurred. Please try again."
    }

// -- Social pending registration cookie -----------------------------------

internal data class SocialPendingData(
    val provider: com.kauth.domain.model.ProviderKey,
    val slug: String,
    val providerUserId: String,
    val email: String,
    val name: String?,
    val avatarUrl: String?,
    val emailVerified: Boolean,
    val oauthParamsRaw: String,
    val csrfNonce: String,
)

/** The field count of the pending payload; a payload of any other shape is not this format. */
private const val SOCIAL_PENDING_FIELD_COUNT = 10

internal fun buildSocialPendingPayload(
    data: SocialLoginNeedsRegistration,
    slug: String,
    oauthParamsRaw: String,
    csrfNonce: String,
): String {
    val enc =
        java.util.Base64
            .getUrlEncoder()
            .withoutPadding()

    fun String?.b64() = enc.encodeToString((this ?: "").toByteArray(Charsets.UTF_8))
    return listOf(
        data.provider.value,
        slug,
        data.providerUserId.b64(),
        data.email.b64(),
        data.name.b64(),
        data.avatarUrl.b64(),
        data.emailVerified.toString(),
        oauthParamsRaw.b64(),
        System.currentTimeMillis().toString(),
        csrfNonce,
    ).joinToString("|")
}

internal fun parseSocialPendingCookie(
    rawCookie: String?,
    encryptionService: EncryptionService,
): SocialPendingData? {
    if (rawCookie.isNullOrBlank()) return null
    val payload = encryptionService.verifyCookie(rawCookie) ?: return null
    val parts = payload.split("|")
    if (parts.size != SOCIAL_PENDING_FIELD_COUNT) return null

    val timestamp = parts[8].toLongOrNull() ?: return null
    if (System.currentTimeMillis() - timestamp > 600_000) return null

    return try {
        val dec = java.util.Base64.getUrlDecoder()

        fun decode(s: String) = String(dec.decode(s), Charsets.UTF_8)

        val provider =
            com.kauth.domain.model.ProviderKey
                .of(parts[0]) ?: return null
        val slug = parts[1]
        val providerUserId = decode(parts[2])
        val email = decode(parts[3])
        val name = decode(parts[4]).ifBlank { null }
        val avatarUrl = decode(parts[5]).ifBlank { null }
        val emailVerified = parts[6].toBooleanStrictOrNull() ?: false
        val oauthParamsRaw = decode(parts[7])
        val csrfNonce = parts[9]

        if (email.isBlank() || providerUserId.isBlank() || csrfNonce.isBlank()) return null

        SocialPendingData(
            provider = provider,
            slug = slug,
            providerUserId = providerUserId,
            email = email,
            name = name,
            avatarUrl = avatarUrl,
            emailVerified = emailVerified,
            oauthParamsRaw = oauthParamsRaw,
            csrfNonce = csrfNonce,
        )
    } catch (_: Exception) {
        null
    }
}

// -- Authorization-code flow completion ----------------------------------------

/**
 * Issues an authorization code and returns the fully-built redirect URL, or
 * null on failure (in which case [renderError] has already been invoked).
 *
 * Does NOT emit any HTTP response. Callers decide whether to redirect or
 * return JSON (e.g. passkey finish, which uses a fetch and needs JSON).
 */
internal suspend fun ApplicationCall.buildAuthorizationCodeRedirectUrl(
    slug: String,
    userId: UserId,
    tenantId: TenantId,
    oauthParams: AuthView.OAuthParams,
    ipAddress: String?,
    authTime: Instant,
    amr: List<String>,
    ssoTtlSeconds: Long,
    secure: Boolean,
    oauthService: OAuthService,
    encryptionService: EncryptionService,
    renderError: suspend (message: String) -> Unit,
): String? {
    // The user id comes from whichever login leg completed and the tenant from the URL. Refusing
    // the pair here is what keeps a code row and an SSO witness from being written for a tenant
    // the user is not in — the exchange only refuses it afterwards.
    if (!oauthService.userCanSignIn(userId, tenantId)) {
        renderError(EnglishStrings.SIGN_IN_WRONG_WORKSPACE)
        return null
    }

    val clientId =
        oauthParams.clientId
            ?: run {
                respond(HttpStatusCode.BadRequest, "Missing client_id")
                return null
            }
    val redirectUri =
        oauthParams.redirectUri
            ?: run {
                respond(HttpStatusCode.BadRequest, "Missing redirect_uri")
                return null
            }

    return when (
        val codeResult =
            oauthService.issueAuthorizationCode(
                tenantSlug = slug,
                userId = userId,
                clientId = clientId,
                redirectUri = redirectUri,
                scopes = oauthParams.scope ?: "openid",
                codeChallenge = oauthParams.codeChallenge,
                codeChallengeMethod = oauthParams.codeChallengeMethod,
                nonce = oauthParams.nonce,
                state = oauthParams.state,
                ipAddress = ipAddress,
                authTime = authTime,
                resources = oauthParams.resources,
                amr = amr,
                forceConsent = oauthParams.forceConsent,
            )
    ) {
        is OAuthResult.Success -> {
            // Only after the client and redirect URI are validated: a session cookie written
            // ahead of that survives a rejected authorization request.
            setSsoCookie(
                SsoCookieData(
                    userId = userId.value,
                    tenantId = tenantId.value,
                    authTime = authTime,
                    amr = amr,
                    expiresAt = Instant.now().plusSeconds(ssoTtlSeconds),
                ),
                slug = slug,
                encryptionService = encryptionService,
                secure = secure,
            )
            clearAuthContextCookie(slug)
            val code = codeResult.value.code
            val state = oauthParams.state
            buildString {
                append(redirectUri)
                append("?code=").append(encodeParam(code))
                if (!state.isNullOrBlank()) append("&state=").append(encodeParam(state))
            }
        }
        is OAuthResult.Failure -> {
            if (codeResult.error is OAuthError.ConsentRequired) {
                // The sign-in succeeded against a validated client, so the session starts now even
                // if the user goes on to deny the application.
                setSsoCookie(
                    SsoCookieData(
                        userId = userId.value,
                        tenantId = tenantId.value,
                        authTime = authTime,
                        amr = amr,
                        expiresAt = Instant.now().plusSeconds(ssoTtlSeconds),
                    ),
                    slug = slug,
                    encryptionService = encryptionService,
                    secure = secure,
                )
                return startConsent(slug, userId, oauthParams, authTime, amr, encryptionService, secure)
            }
            renderError(codeResult.error.toDescription())
            null
        }
    }
}

/**
 * Issues an authorization code and performs the redirect directly.
 * Thin wrapper around [buildAuthorizationCodeRedirectUrl] for callers
 * that always want an HTTP redirect (password login, MFA, magic-link).
 */
internal suspend fun ApplicationCall.completeAuthorizationCodeFlow(
    slug: String,
    userId: UserId,
    tenantId: TenantId,
    oauthParams: AuthView.OAuthParams,
    ipAddress: String?,
    authTime: Instant,
    amr: List<String>,
    ssoTtlSeconds: Long,
    secure: Boolean,
    oauthService: OAuthService,
    encryptionService: EncryptionService,
    renderError: suspend (message: String) -> Unit,
) {
    val url =
        buildAuthorizationCodeRedirectUrl(
            slug = slug,
            userId = userId,
            tenantId = tenantId,
            oauthParams = oauthParams,
            ipAddress = ipAddress,
            authTime = authTime,
            amr = amr,
            ssoTtlSeconds = ssoTtlSeconds,
            secure = secure,
            oauthService = oauthService,
            encryptionService = encryptionService,
            renderError = renderError,
        ) ?: return
    respondRedirect(url)
}
