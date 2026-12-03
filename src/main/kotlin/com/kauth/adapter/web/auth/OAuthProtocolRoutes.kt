package com.kauth.adapter.web.auth

import com.kauth.adapter.web.SignInApp
import com.kauth.adapter.web.admin.resolvedBaseUrl
import com.kauth.domain.model.AuthMethods
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.OidcScopes
import com.kauth.domain.model.Tenant
import com.kauth.domain.port.IdentityProviderRepository
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.port.ResourceServerRepository
import com.kauth.domain.service.AuthResult
import com.kauth.domain.service.AuthService
import com.kauth.domain.service.IntrospectionResult
import com.kauth.domain.service.OAuthError
import com.kauth.domain.service.OAuthResult
import com.kauth.domain.service.OAuthService
import com.kauth.infrastructure.EncryptionService
import io.ktor.http.HttpStatusCode
import io.ktor.server.html.respondHtml
import io.ktor.server.plugins.origin
import io.ktor.server.request.queryString
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.serialization.json.*
import java.time.Instant

/**
 * OIDC Core §3.1.2.1 `prompt` values we recognize at GET /authorize.
 *
 * - `none`: silent auth — never display UI. Phase 3 honors this against the
 *   SSO witness cookie; Phase 2 always returns `login_required`.
 * - `login`: force re-auth — always render the login form.
 * - `consent`: force consent screen. We have no separate consent UI yet, so
 *   it is treated like `login` for now (server simply re-authenticates).
 * - `select_account`: account picker. Single-account-per-browser today, so
 *   identical to `login` in behavior.
 * - `create`: OpenID Connect Initiating User Registration 1.0 — open on the
 *   create-account page. Falls back to the login page when the workspace has
 *   registration turned off.
 */
private val OIDC_SUPPORTED_PROMPTS = setOf("none", "login", "consent", "select_account", "create")

/**
 * Best-effort `sub` claim extraction from an OIDC ID token used as
 * `id_token_hint`. The token was issued by us in a prior login and the RP is
 * now hinting at the desired session — we read the sub but do NOT verify the
 * signature here. Mismatch only makes us fall back to interactive auth, so the
 * worst case from an attacker-supplied hint is "no silent auth", which is the
 * safe default. Strict signature verification would harden the flow further;
 * tracked as a follow-up to v1.8.1.
 */
private fun decodeIdTokenSub(token: String): String? =
    try {
        val parts = token.split(".")
        if (parts.size != 3) {
            null
        } else {
            val payload =
                String(
                    java.util.Base64
                        .getUrlDecoder()
                        .decode(parts[1]),
                    Charsets.UTF_8,
                )
            val element = Json.parseToJsonElement(payload)
            element.jsonObject["sub"]?.jsonPrimitive?.contentOrNull
        }
    } catch (_: Exception) {
        null
    }

internal fun Route.oauthProtocolRoutes(
    oauthService: OAuthService,
    identityProviderRepository: IdentityProviderRepository?,
    tokenRateLimiter: RateLimiterPort,
    authService: AuthService,
    mfaGate: MfaGate,
    encryptionService: EncryptionService,
    loginRateLimiter: RateLimiterPort,
    resourceServerRepository: ResourceServerRepository? = null,
    baseUrl: String = "",
    ssoTtlSeconds: Long,
) {
    get("/.well-known/openid-configuration") {
        val ctx = call.attributes[AuthTenantAttr]
        val slug = ctx.slug
        val tenant =
            ctx.tenant
                ?: return@get call.respond(HttpStatusCode.NotFound, mapOf("error" to "tenant_not_found"))

        // The same issuer the tokens carry, so a validator comparing the two never disagrees.
        val issuer = oauthService.issuerFor(tenant)

        call.respond(
            buildJsonObject {
                put("issuer", issuer)
                put("authorization_endpoint", "$issuer/authorize")
                put("token_endpoint", "$issuer/protocol/openid-connect/token")
                put("userinfo_endpoint", "$issuer/protocol/openid-connect/userinfo")
                put("jwks_uri", "$issuer/protocol/openid-connect/certs")
                put("end_session_endpoint", "$issuer/protocol/openid-connect/logout")
                put("revocation_endpoint", "$issuer/protocol/openid-connect/revoke")
                put("introspection_endpoint", "$issuer/protocol/openid-connect/introspect")
                put("response_types_supported", buildJsonArray { add("code") })
                put(
                    "grant_types_supported",
                    buildJsonArray {
                        add("authorization_code")
                        add("client_credentials")
                        add("refresh_token")
                    },
                )
                put("subject_types_supported", buildJsonArray { add("public") })
                put("id_token_signing_alg_values_supported", buildJsonArray { add("RS256") })
                put(
                    "token_endpoint_auth_methods_supported",
                    buildJsonArray {
                        add("client_secret_post")
                        add("client_secret_basic")
                        // Public clients authenticate with no secret at all (RFC 6749 §2.1,
                        // OIDC Core §9). The server has always supported it; omitting it here
                        // made conforming libraries refuse to start against a public client.
                        add("none")
                    },
                )
                val baselineScopes = OidcScopes.IDENTITY.toList()
                val apiScopes =
                    resourceServerRepository
                        ?.findByTenantId(tenant.id)
                        ?.filter { it.enabled }
                        ?.flatMap { it.scopes }
                        ?.distinct()
                        ?: emptyList()
                val allScopes = (baselineScopes + apiScopes).distinct()
                put(
                    "scopes_supported",
                    buildJsonArray { allScopes.forEach { add(it) } },
                )
                put(
                    "claims_supported",
                    buildJsonArray {
                        add("sub")
                        add("iss")
                        add("aud")
                        add("exp")
                        add("iat")
                        add("email")
                        add("email_verified")
                        add("name")
                        add("preferred_username")
                        add("auth_time")
                        add("amr")
                        add("acr")
                    },
                )
                put("acr_values_supported", buildJsonArray { add(AuthMethods.ACR_MULTI_FACTOR) })
                put("code_challenge_methods_supported", buildJsonArray { add("S256") })
                put("resource_indicators_supported", true)
                put(
                    "prompt_values_supported",
                    buildJsonArray {
                        OIDC_SUPPORTED_PROMPTS.forEach { add(it) }
                    },
                )
            },
        )
    }

    get("/protocol/openid-connect/certs") {
        val ctx = call.attributes[AuthTenantAttr]
        val tenant =
            ctx.tenant
                ?: return@get call.respond(HttpStatusCode.NotFound)

        val jwks = oauthService.getJwks(tenant.id)
        call.respond(mapOf("keys" to jwks))
    }

    // Legacy endpoint — redirects to the canonical /authorize path.
    // Kept for backwards compatibility with existing OIDC clients that
    // have the old URL hardcoded before their discovery doc refreshes.
    get("/protocol/openid-connect/auth") {
        val slug = call.attributes[AuthTenantAttr].slug
        val queryString = call.request.queryString()
        call.respondRedirect("/t/$slug/authorize?$queryString")
    }

    get("/authorize") {
        val ctx = call.attributes[AuthTenantAttr]
        val slug = ctx.slug
        val q = call.request.queryParameters

        val responseType = q["response_type"] ?: ""
        val clientId = q["client_id"] ?: ""
        val redirectUri = q["redirect_uri"] ?: ""
        val scope = q["scope"] ?: "openid"
        val state = q["state"]
        val nonce = q["nonce"]
        val acrValues = q["acr_values"]?.takeIf { it.isNotBlank() }
        val codeChallenge = q["code_challenge"]
        val codeChallengeMethod = q["code_challenge_method"]

        val promptValues =
            q["prompt"]
                ?.trim()
                ?.split(Regex("\\s+"))
                ?.filter { it.isNotBlank() }
                ?: emptyList()
        val unknownPrompts = promptValues.filterNot { it in OIDC_SUPPORTED_PROMPTS }
        if (unknownPrompts.isNotEmpty()) {
            call.respond(
                HttpStatusCode.BadRequest,
                mapOf(
                    "error" to "invalid_request",
                    "error_description" to "Unsupported prompt value(s): ${unknownPrompts.joinToString(",")}",
                ),
            )
            return@get
        }
        // OIDC Core §3.1.2.1: `none` MUST NOT appear with any other prompt value.
        if ("none" in promptValues && promptValues.size > 1) {
            call.respond(
                HttpStatusCode.BadRequest,
                mapOf(
                    "error" to "invalid_request",
                    "error_description" to "prompt=none cannot be combined with other prompt values",
                ),
            )
            return@get
        }

        // If no OAuth query params, check for an existing auth context cookie.
        // This handles returning from registration/password-reset during an active OAuth flow.
        // If no cookie either, redirect to the portal login which initiates a proper OAuth flow.
        val hasOAuthParams = responseType.isNotBlank() || clientId.isNotBlank() || redirectUri.isNotBlank()

        if (!hasOAuthParams) {
            val existingContext = call.getAuthContext(encryptionService)
            if (existingContext != null) {
                // OAuth flow in progress via cookie — render login within that context
                call.setAuthContextCookie(
                    existingContext,
                    slug,
                    encryptionService,
                    baseUrl.startsWith("https://", ignoreCase = true),
                )
                val tenant = ctx.tenant
                val registered = q["registered"] == "true"
                val enabledProviders =
                    if (tenant != null && identityProviderRepository != null) {
                        identityProviderRepository.findEnabledByTenant(tenant.id).asLoginProviders()
                    } else {
                        emptyList()
                    }
                call.respondHtml(
                    HttpStatusCode.OK,
                    AuthView.loginPage(
                        tenantSlug = slug,
                        ctx = ctx.viewContext,
                        success = registered,
                        oauthParams = existingContext,
                        enabledProviders = enabledProviders,
                        registrationEnabled = tenant?.registrationEnabled ?: true,
                        magicLinkEnabled = tenant?.securityConfig?.magicLinkEnabled == true,
                        passwordLoginEnabled = tenant?.securityConfig?.passwordLoginEnabled != false,
                        emailOtpLoginEnabled = tenant?.securityConfig?.emailOtpLoginEnabled == true,
                        passkeysEnabled = tenant?.passkeysEnabled == true,
                        loginIdentifierMode =
                            tenant?.securityConfig?.loginIdentifierMode ?: LoginIdentifierMode.USERNAME,
                    ),
                )
                return@get
            }
            // No OAuth flow — redirect to portal login which starts a proper flow
            call.respondRedirect("/t/$slug/account/login")
            return@get
        }
        if (responseType != "code") {
            call.respond(
                HttpStatusCode.BadRequest,
                mapOf(
                    "error" to "unsupported_response_type",
                    "error_description" to "Only 'code' response_type is supported",
                ),
            )
            return@get
        }

        if (clientId.isBlank() || redirectUri.isBlank()) {
            call.respond(
                HttpStatusCode.BadRequest,
                mapOf(
                    "error" to "invalid_request",
                    "error_description" to "client_id and redirect_uri are required",
                ),
            )
            return@get
        }

        val tenant =
            ctx.tenant
                ?: return@get call.respond(HttpStatusCode.NotFound, mapOf("error" to "tenant_not_found"))

        val isSilentOnly = "none" in promptValues
        // `consent` asks for the consent screen again, not for a new sign-in (OIDC Core §3.1.2.1).
        val forceReauth = promptValues.any { it == "login" || it == "select_account" }
        // `create` asks for the sign-up page, so an existing session is not reused to skip it.
        val opensRegistration = "create" in promptValues && tenant.registrationEnabled

        // RFC 6749 §3.1.2.4 / §4.1.2.1: an unknown or disabled client, or a redirect_uri the client
        // never registered, is reported to the user and never redirected to. Refusing here, before
        // any redirect is built and before the login page or its auth-context cookie, also keeps a
        // phishing link from showing the real sign-in page for a flow that can only fail.
        val target = oauthService.checkAuthorizeTarget(slug, clientId, redirectUri)
        if (target != OAuthService.AuthorizeTarget.TRUSTED) {
            if (isSilentOnly) {
                call.respond(
                    HttpStatusCode.BadRequest,
                    mapOf(
                        "error" to "invalid_request",
                        "error_description" to "Invalid redirect_uri for client",
                    ),
                )
                return@get
            }
            // The pages may still carry an earlier flow's application; a refused link shows none.
            return@get call.respondAuthorizeRefusal(target, ctx.copy(viewContext = ctx.viewContext.copy(app = null)))
        }

        // Refuse a client that isn't registered for authorization_code before the login page is
        // ever rendered, instead of collecting the user's password and MFA only to fail at code issuance.
        if (!oauthService.clientHasGrant(slug, clientId, GrantType.AUTHORIZATION_CODE)) {
            call.respondRedirect(
                buildString {
                    append(redirectUri)
                    append("?error=unauthorized_client")
                    append("&error_description=")
                        .append(encodeParam("Client is not registered for the authorization_code grant"))
                    if (!state.isNullOrBlank()) append("&state=").append(encodeParam(state))
                },
            )
            return@get
        }

        val requestedResources =
            call.parameters
                .getAll("resource")
                .orEmpty()
                .filter { it.isNotBlank() }
                .map { it.trim() }
        val audienceResolution =
            if (requestedResources.isNotEmpty()) {
                oauthService.resolveAudiencesForClient(slug, clientId, requestedResources)
            } else {
                OAuthService.AudienceResolution.Ok(emptyList())
            }
        if (audienceResolution is OAuthService.AudienceResolution.Failed) {
            call.respondRedirect(
                buildString {
                    append(redirectUri)
                    append("?error=invalid_target")
                    append("&error_description=").append(encodeParam(audienceResolution.error.reason))
                    if (!state.isNullOrBlank()) append("&state=").append(encodeParam(state))
                },
            )
            return@get
        }
        val resolvedResources = (audienceResolution as OAuthService.AudienceResolution.Ok).values

        val oauthParams =
            AuthView.OAuthParams(
                responseType = responseType,
                clientId = clientId,
                redirectUri = redirectUri,
                scope = scope,
                state = state,
                codeChallenge = codeChallenge,
                codeChallengeMethod = codeChallengeMethod,
                nonce = nonce,
                resources = resolvedResources,
                acrValues = acrValues,
                forceConsent = "consent" in promptValues,
            )

        // ---- Silent auth attempt -------------------------------------------
        // Skip when the RP explicitly asked for a fresh login. Otherwise read the SSO witness
        // cookie and, if it still matches the RP's hints (max_age, id_token_hint), let the MFA
        // gate decide what the session still owes: nothing, and a code is issued without UI; or a
        // second factor (workspace policy, `acr_values`, or a factor enrolled since), and only
        // that is asked for, since the session already proves the first.
        if (!forceReauth && !opensRegistration) {
            val sso = call.getSsoCookie(encryptionService)
            if (sso != null && sso.tenantId == tenant.id.value) {
                val maxAge = q["max_age"]?.toLongOrNull()
                // max_age=0 is the OIDC sentinel for "force a fresh credential proof now",
                // so any prior cookie — however recent — fails the check.
                val withinMaxAge =
                    when {
                        maxAge == null -> true
                        maxAge <= 0L -> false
                        else -> (Instant.now().epochSecond - sso.authTime.epochSecond) <= maxAge
                    }
                val hintSub = q["id_token_hint"]?.let { decodeIdTokenSub(it) }
                val hintMatches =
                    hintSub == null ||
                        hintSub ==
                        oauthService.subjectOf(
                            com.kauth.domain.model
                                .UserId(sso.userId),
                            tenant.id,
                        )
                val ssoUser =
                    com.kauth.domain.model
                        .UserId(sso.userId)
                val step =
                    if (sso.mfaCompleted) {
                        MfaStep.PROCEED
                    } else {
                        mfaGate.stepFor(ssoUser, tenant, clientId, oauthParams.requiresMultiFactor)
                    }

                if (withinMaxAge && hintMatches && step == MfaStep.PROCEED) {
                    val codeResult =
                        oauthService.issueAuthorizationCode(
                            tenantSlug = slug,
                            userId = ssoUser,
                            clientId = clientId,
                            redirectUri = redirectUri,
                            scopes = scope,
                            codeChallenge = codeChallenge,
                            codeChallengeMethod = codeChallengeMethod,
                            nonce = nonce,
                            state = state,
                            ipAddress = call.request.origin.remoteAddress,
                            authTime = sso.authTime,
                            resources = resolvedResources,
                            amr = sso.amr,
                            forceConsent = oauthParams.forceConsent,
                        )
                    val consentOwed =
                        codeResult is OAuthResult.Failure && codeResult.error is OAuthError.ConsentRequired
                    if (consentOwed && isSilentOnly) {
                        call.respondRedirect(
                            buildString {
                                append(redirectUri)
                                append("?error=consent_required")
                                append("&error_description=")
                                    .append(encodeParam("The user has not approved this application"))
                                if (!state.isNullOrBlank()) append("&state=").append(encodeParam(state))
                            },
                        )
                        return@get
                    }
                    if (consentOwed) {
                        val consentUrl =
                            call.startConsent(
                                slug = slug,
                                userId = ssoUser,
                                oauthParams = oauthParams,
                                authTime = sso.authTime,
                                amr = sso.amr,
                                encryptionService = encryptionService,
                                secure = baseUrl.startsWith("https://", ignoreCase = true),
                            )
                        call.respondRedirect(consentUrl)
                        return@get
                    }
                    if (codeResult is OAuthResult.Success) {
                        val redirect =
                            buildString {
                                append(redirectUri)
                                append("?code=").append(codeResult.value.code)
                                if (!state.isNullOrBlank()) append("&state=").append(encodeParam(state))
                            }
                        call.respondRedirect(redirect)
                        return@get
                    }
                    // OAuth failure (e.g., PKCE required + missing challenge): fall through
                    // to the interactive flow; never leak a silent-auth failure to the client.
                } else if (withinMaxAge && hintMatches && !isSilentOnly) {
                    val stepUpUrl =
                        call.signInRedirectUrl(
                            gate = mfaGate,
                            slug = slug,
                            userId = ssoUser,
                            tenant = tenant,
                            oauthParams = oauthParams,
                            ipAddress = call.request.origin.remoteAddress,
                            ssoTtlSeconds = ssoTtlSeconds,
                            secure = baseUrl.startsWith("https://", ignoreCase = true),
                            oauthService = oauthService,
                            encryptionService = encryptionService,
                            // Nothing is shown on failure; the sign-in page below takes over.
                            renderError = {},
                            firstFactor = sso.amr,
                        )
                    if (stepUpUrl != null) {
                        call.respondRedirect(stepUpUrl)
                        return@get
                    }
                }
            }
        }

        // Silent auth did not happen. If the caller said `prompt=none`, surface
        // login_required per OIDC §3.1.2.6.
        if (isSilentOnly) {
            val errorRedirect =
                buildString {
                    append(redirectUri)
                    append("?error=login_required")
                    append("&error_description=").append(encodeParam("Silent authentication failed"))
                    if (!state.isNullOrBlank()) append("&state=").append(encodeParam(state))
                }
            call.respondRedirect(errorRedirect)
            return@get
        }

        if (forceReauth) {
            call.clearSsoCookie(slug)
        }

        call.setAuthContextCookie(
            oauthParams,
            slug,
            encryptionService,
            baseUrl.startsWith("https://", ignoreCase = true),
        )

        // The register page reads the flow back from the cookie, and after sign-up sends the
        // browser to /authorize?registered=true, which picks the flow up from there.
        if (opensRegistration) {
            call.respondRedirect("/t/$slug/register")
            return@get
        }

        val enabledProviders =
            identityProviderRepository
                ?.findEnabledByTenant(tenant.id)
                ?.asLoginProviders() ?: emptyList()
        val signInApp = oauthService.signInApplication(tenant.id, clientId)?.let(SignInApp::of)

        call.respondHtml(
            HttpStatusCode.OK,
            AuthView.loginPage(
                tenantSlug = slug,
                ctx = ctx.viewContext.copy(app = signInApp),
                oauthParams = oauthParams,
                enabledProviders = enabledProviders,
                registrationEnabled = tenant.registrationEnabled,
                magicLinkEnabled = tenant.securityConfig.magicLinkEnabled,
                passwordLoginEnabled = tenant.securityConfig.passwordLoginEnabled,
                emailOtpLoginEnabled = tenant.securityConfig.emailOtpLoginEnabled,
                passkeysEnabled = tenant.passkeysEnabled,
                loginIdentifierMode = tenant.securityConfig.loginIdentifierMode,
            ),
        )
    }

    post("/authorize") {
        val ctx = call.attributes[AuthTenantAttr]
        val slug = ctx.slug
        val tenant = ctx.tenant
        val ipAddress = call.request.origin.remoteAddress
        val userAgent = call.request.headers["User-Agent"]

        val enabledProviders =
            if (tenant != null && identityProviderRepository != null) {
                identityProviderRepository.findEnabledByTenant(tenant.id).asLoginProviders()
            } else {
                emptyList()
            }

        // Rate limit login attempts per IP + tenant
        val rateLimitKey = "login:$ipAddress:$slug"
        if (!loginRateLimiter.isAllowed(rateLimitKey)) {
            return@post call.respondHtml(
                HttpStatusCode.TooManyRequests,
                AuthView.loginPage(
                    slug,
                    ctx.viewContext,
                    error = "Too many login attempts. Please wait a moment and try again.",
                    enabledProviders = enabledProviders,
                    registrationEnabled = tenant?.registrationEnabled ?: true,
                    magicLinkEnabled = tenant?.securityConfig?.magicLinkEnabled == true,
                    passwordLoginEnabled = tenant?.securityConfig?.passwordLoginEnabled != false,
                    emailOtpLoginEnabled = tenant?.securityConfig?.emailOtpLoginEnabled == true,
                    passkeysEnabled = tenant?.passkeysEnabled == true,
                    loginIdentifierMode =
                        tenant?.securityConfig?.loginIdentifierMode ?: LoginIdentifierMode.USERNAME,
                ),
            )
        }

        // OAuth context comes from the signed cookie, not form fields.
        // If the cookie is absent or expired, the session has timed out.
        val oauthParams = call.getAuthContext(encryptionService)
        if (oauthParams == null) {
            call.respondRedirect("/t/$slug/authorize?error=session_expired")
            return@post
        }

        val params = call.receiveParameters()
        val username = params["username"]?.trim() ?: ""
        val password = params["password"] ?: ""

        when (val result = authService.authenticate(slug, username, password, ipAddress, userAgent, baseUrl)) {
            is AuthResult.Failure -> {
                call.respondHtml(
                    HttpStatusCode.Unauthorized,
                    AuthView.loginPage(
                        tenantSlug = slug,
                        ctx = ctx.viewContext,
                        error = result.error.toMessage(),
                        oauthParams = oauthParams,
                        enabledProviders = enabledProviders,
                        registrationEnabled = tenant?.registrationEnabled ?: true,
                        magicLinkEnabled = tenant?.securityConfig?.magicLinkEnabled == true,
                        passwordLoginEnabled = tenant?.securityConfig?.passwordLoginEnabled != false,
                        emailOtpLoginEnabled = tenant?.securityConfig?.emailOtpLoginEnabled == true,
                        passkeysEnabled = tenant?.passkeysEnabled == true,
                        loginIdentifierMode =
                            tenant?.securityConfig?.loginIdentifierMode ?: LoginIdentifierMode.USERNAME,
                    ),
                )
            }
            is AuthResult.Success -> {
                val user = result.value
                if (tenant == null) {
                    return@post call.respond(HttpStatusCode.NotFound, mapOf("error" to "tenant_not_found"))
                }

                val renderLoginError: suspend (HttpStatusCode, String) -> Unit = { status, message ->
                    call.respondHtml(
                        status,
                        AuthView.loginPage(
                            tenantSlug = slug,
                            ctx = ctx.viewContext,
                            error = message,
                            oauthParams = oauthParams,
                            enabledProviders = enabledProviders,
                            registrationEnabled = tenant.registrationEnabled,
                            magicLinkEnabled = tenant.securityConfig.magicLinkEnabled,
                            passwordLoginEnabled = tenant.securityConfig.passwordLoginEnabled,
                            emailOtpLoginEnabled = tenant.securityConfig.emailOtpLoginEnabled,
                            passkeysEnabled = tenant.passkeysEnabled,
                            loginIdentifierMode = tenant.securityConfig.loginIdentifierMode,
                        ),
                    )
                }
                call.finishSignIn(
                    gate = mfaGate,
                    slug = slug,
                    userId = user.id!!,
                    tenant = tenant,
                    oauthParams = oauthParams,
                    ipAddress = ipAddress,
                    ssoTtlSeconds = ssoTtlSeconds,
                    secure = baseUrl.startsWith("https://", ignoreCase = true),
                    oauthService = oauthService,
                    encryptionService = encryptionService,
                    renderError = { renderLoginError(HttpStatusCode.BadRequest, it) },
                    firstFactor = listOf(AuthMethods.PASSWORD),
                )
            }
        }
    }

    post("/protocol/openid-connect/token") {
        val slug = call.parameters["slug"] ?: return@post call.respond(HttpStatusCode.BadRequest)
        val ipAddress = call.request.origin.remoteAddress

        if (!tokenRateLimiter.isAllowed("token:$ipAddress:$slug")) {
            return@post call.respond(
                HttpStatusCode.TooManyRequests,
                mapOf(
                    "error" to "rate_limit_exceeded",
                    "error_description" to "Too many token requests. Please slow down.",
                ),
            )
        }

        val params = call.receiveParameters()
        val grantType = params["grant_type"] ?: ""
        val userAgent = call.request.headers["User-Agent"]
        val (formClientId, formClientSecret) = extractClientCredentials(call, params)

        when (grantType) {
            "authorization_code" -> {
                val code =
                    params["code"] ?: return@post oauthError(call, "invalid_request", "code is required")
                val redirectUri =
                    params["redirect_uri"]
                        ?: return@post oauthError(call, "invalid_request", "redirect_uri is required")
                val codeVerifier = params["code_verifier"]
                val requestedResources = params.getAll("resource").orEmpty().filter { it.isNotBlank() }

                when (
                    val result =
                        oauthService.exchangeAuthorizationCode(
                            tenantSlug = slug,
                            code = code,
                            clientId =
                                formClientId ?: return@post oauthError(
                                    call,
                                    "invalid_client",
                                    "client_id required",
                                ),
                            redirectUri = redirectUri,
                            codeVerifier = codeVerifier,
                            clientSecret = formClientSecret,
                            ipAddress = ipAddress,
                            userAgent = userAgent,
                            requestedResources = requestedResources,
                        )
                ) {
                    is OAuthResult.Success -> call.respond(result.value)
                    is OAuthResult.Failure ->
                        oauthError(
                            call,
                            result.error.toErrorCode(),
                            result.error.toDescription(),
                        )
                }
            }

            "client_credentials" -> {
                val scopes = params["scope"] ?: ""
                val resources = params.getAll("resource").orEmpty().filter { it.isNotBlank() }

                when (
                    val result =
                        oauthService.clientCredentials(
                            tenantSlug = slug,
                            clientId =
                                formClientId ?: return@post oauthError(
                                    call,
                                    "invalid_client",
                                    "client_id required",
                                ),
                            clientSecret =
                                formClientSecret ?: return@post oauthError(
                                    call,
                                    "invalid_client",
                                    "client_secret required",
                                ),
                            scopes = scopes,
                            ipAddress = ipAddress,
                            resources = resources,
                        )
                ) {
                    is OAuthResult.Success -> call.respond(result.value)
                    is OAuthResult.Failure ->
                        oauthError(
                            call,
                            result.error.toErrorCode(),
                            result.error.toDescription(),
                        )
                }
            }

            "refresh_token" -> {
                val refreshToken =
                    params["refresh_token"]
                        ?: return@post oauthError(call, "invalid_request", "refresh_token is required")
                val requestedResources = params.getAll("resource").orEmpty().filter { it.isNotBlank() }

                when (
                    val result =
                        oauthService.refreshTokens(
                            tenantSlug = slug,
                            refreshToken = refreshToken,
                            clientId =
                                formClientId ?: return@post oauthError(
                                    call,
                                    "invalid_client",
                                    "client_id required",
                                ),
                            clientSecret = formClientSecret,
                            ipAddress = ipAddress,
                            userAgent = userAgent,
                            requestedResources = requestedResources,
                        )
                ) {
                    is OAuthResult.Success -> call.respond(result.value)
                    is OAuthResult.Failure ->
                        oauthError(
                            call,
                            result.error.toErrorCode(),
                            result.error.toDescription(),
                        )
                }
            }

            else -> oauthError(call, "unsupported_grant_type", "Unsupported grant_type: $grantType")
        }
    }

    get("/protocol/openid-connect/userinfo") {
        val bearerToken =
            extractBearerToken(call)
                ?: return@get call.respond(
                    HttpStatusCode.Unauthorized,
                    buildJsonObject { put("error", "invalid_token") },
                )

        val userInfo =
            oauthService.getUserInfo(bearerToken)
                ?: return@get call.respond(
                    HttpStatusCode.Unauthorized,
                    buildJsonObject { put("error", "invalid_token") },
                )

        call.respond(
            buildJsonObject {
                put("sub", userInfo.sub)
                put("preferred_username", userInfo.username)
                put("email", userInfo.email)
                put("email_verified", userInfo.emailVerified)
                put("name", userInfo.name)
            },
        )
    }

    post("/protocol/openid-connect/revoke") {
        val slug = call.parameters["slug"] ?: return@post call.respond(HttpStatusCode.BadRequest)
        val params = call.receiveParameters()
        val token =
            params["token"] ?: return@post call.respond(
                HttpStatusCode.BadRequest,
                buildJsonObject {
                    put("error", "invalid_request")
                    put("error_description", "token parameter is required")
                },
            )
        val (clientId, clientSecret) = extractClientCredentials(call, params)

        // RFC 7009 §2.1: the caller must authenticate before any revocation
        if (!oauthService.revokeToken(slug, token, clientId, clientSecret)) {
            return@post call.respond(
                HttpStatusCode.Unauthorized,
                buildJsonObject {
                    put("error", "invalid_client")
                    put("error_description", "Client authentication failed")
                },
            )
        }
        call.respond(HttpStatusCode.OK)
    }

    post("/protocol/openid-connect/introspect") {
        val params = call.receiveParameters()
        val token = params["token"] ?: return@post call.respond(HttpStatusCode.BadRequest)
        val typeHint = params["token_type_hint"]
        val slug = call.parameters["slug"] ?: return@post call.respond(HttpStatusCode.BadRequest)
        val (clientId, clientSecret) = extractClientCredentials(call, params)

        when (val result = oauthService.introspectToken(slug, token, clientId, clientSecret, typeHint)) {
            is IntrospectionResult.Unauthorized ->
                call.respond(
                    HttpStatusCode.Unauthorized,
                    buildJsonObject {
                        put("error", "invalid_client")
                        put("error_description", "Client authentication failed")
                    },
                )
            is IntrospectionResult.Inactive ->
                call.respond(buildJsonObject { put("active", false) })
            is IntrospectionResult.Active ->
                call.respond(
                    buildJsonObject {
                        put("active", true)
                        put("sub", result.sub)
                        put("username", result.username ?: "")
                        put("email", result.email ?: "")
                        put("scope", result.scopes.joinToString(" "))
                        put("exp", result.expiresAt)
                        put("client_id", result.clientId ?: "")
                        when (result.aud.size) {
                            0 -> Unit
                            1 -> put("aud", result.aud.first())
                            else -> put("aud", buildJsonArray { result.aud.forEach { add(it) } })
                        }
                    },
                )
        }
    }

    route("/protocol/openid-connect/logout") {
        get {
            val slug = call.parameters["slug"] ?: "master"
            val bearerToken =
                extractBearerToken(call)
                    ?: call.request.queryParameters["id_token_hint"]

            if (bearerToken != null) {
                val revokeAll = call.request.queryParameters["global_logout"] == "true"
                oauthService.endSession(bearerToken, revokeAll, call.request.origin.remoteAddress)
            }

            // OIDC end_session must also kill the SSO witness — otherwise the
            // very next /authorize would silent-auth the user back in via the
            // KOTAUTH_SSO cookie they just nominally signed out of.
            call.clearSsoCookie(slug)

            // The configured base URL is trusted alongside the request's own origin: behind a proxy
            // chain the origin Ktor sees can differ from the public URL in scheme or port.
            val postLogoutUri = call.request.queryParameters["post_logout_redirect_uri"]
            val trustedOrigins =
                listOfNotNull(
                    call.resolvedBaseUrl(),
                    baseUrl.takeIf { it.isNotBlank() },
                    call.attributes
                        .getOrNull(AuthTenantAttr)
                        ?.tenant
                        ?.publicBaseUrl,
                )
            if (postLogoutUri.isNullOrBlank() || !isSafePostLogoutRedirect(postLogoutUri, trustedOrigins)) {
                call.respondRedirect(postLogoutFallback(slug))
            } else {
                call.respondRedirect(postLogoutUri)
            }
        }

        post {
            val slug = call.parameters["slug"] ?: "master"
            val params = call.receiveParameters()
            val token = params["token"] ?: extractBearerToken(call)

            if (token != null) {
                val revokeAll = params["global_logout"] == "true"
                oauthService.endSession(token, revokeAll, call.request.origin.remoteAddress)
            }

            call.clearSsoCookie(slug)
            call.respond(HttpStatusCode.OK)
        }
    }
}

/** Master has no portal client and no hosted login of its own; its sign-in is the admin console. */
private fun postLogoutFallback(slug: String): String =
    if (slug == Tenant.MASTER_SLUG) "/admin/login" else "/t/$slug/authorize"

internal fun isSafePostLogoutRedirect(
    uri: String,
    trustedOrigins: List<String>,
): Boolean {
    val trimmed = uri.trim()
    // "//evil.com" / "/\evil.com" / "\\evil.com" start with "/" but resolve to external origins.
    if (trimmed.startsWith("//") || trimmed.startsWith("/\\") || trimmed.startsWith("\\")) return false
    if (trimmed.startsWith("/")) return true
    return try {
        val target = java.net.URI(trimmed)
        if (target.userInfo != null || target.host == null) return false
        // Parse + compare scheme/host/port exactly. Prefix string match is bypassable by
        // "https://legit.com.evil.com" against origin "https://legit.com".
        trustedOrigins.any { origin ->
            val base = java.net.URI(origin)
            target.scheme.equals(base.scheme, ignoreCase = true) &&
                target.host.equals(base.host, ignoreCase = true) &&
                effectivePort(target) == effectivePort(base)
        }
    } catch (_: Exception) {
        false
    }
}

private fun effectivePort(u: java.net.URI): Int =
    if (u.port != -1) {
        u.port
    } else if (u.scheme.equals("https", ignoreCase = true)) {
        443
    } else {
        80
    }

private suspend fun io.ktor.server.application.ApplicationCall.respondAuthorizeRefusal(
    target: OAuthService.AuthorizeTarget,
    ctx: AuthTenantContext,
) {
    val (messageKey, detail) =
        when (target) {
            OAuthService.AuthorizeTarget.UNKNOWN_CLIENT ->
                "AUTHORIZE_ERROR_UNKNOWN_CLIENT" to "invalid_client (unknown client_id)"
            OAuthService.AuthorizeTarget.DISABLED_CLIENT ->
                "AUTHORIZE_ERROR_DISABLED_CLIENT" to "invalid_client (client is disabled)"
            OAuthService.AuthorizeTarget.UNREGISTERED_REDIRECT_URI ->
                "AUTHORIZE_ERROR_UNREGISTERED_REDIRECT_URI" to
                    "invalid_request (redirect_uri is not registered for this client)"
            OAuthService.AuthorizeTarget.TRUSTED -> error("a trusted target is not refused")
        }
    respondHtml(HttpStatusCode.BadRequest, AuthView.authorizeErrorPage(ctx.viewContext, messageKey, detail))
}
