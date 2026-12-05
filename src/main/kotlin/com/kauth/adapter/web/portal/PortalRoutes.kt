package com.kauth.adapter.web.portal

import com.kauth.adapter.web.ViewContext
import com.kauth.adapter.web.admin.portalImpersonationStopRoute
import com.kauth.adapter.web.auth.clearSsoCookie
import com.kauth.adapter.web.auth.postMagicLinkPage
import com.kauth.adapter.web.auth.resolveLocale
import com.kauth.adapter.web.decodeJwtPayload
import com.kauth.adapter.web.generatePkceChallenge
import com.kauth.adapter.web.generatePkceVerifier
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.ProviderKey
import com.kauth.domain.model.SessionId
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.UserId
import com.kauth.domain.port.SessionRepository
import com.kauth.domain.port.SocialAccountRepository
import com.kauth.domain.port.TenantRepository
import com.kauth.domain.port.TranslationPort
import com.kauth.domain.service.AccountSelfService
import com.kauth.domain.service.MfaError
import com.kauth.domain.service.MfaResult
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.OAuthResult
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.SelfServiceResult
import com.kauth.domain.service.UnlinkResult
import com.kauth.domain.service.UsernameChangeResult
import com.kauth.domain.service.WebAuthnService
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.PortalClientProvisioning
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.html.*
import io.ktor.server.plugins.origin
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.sessions.*
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Self-service portal routes.
 *
 * URL structure under /t/{slug}/account/:
 *   GET  /login            — initiates OAuth Authorization Code + PKCE flow
 *   GET  /callback         — handles OAuth redirect, exchanges code for session
 *   POST /logout           — clears portal session and end-session at auth server
 *   GET  /profile          — view & edit profile (email, full name)
 *   POST /profile          — submit profile changes
 *   GET  /security         — security overview (links to MFA, passkeys, sessions)
 *   GET  /change-password  — change password form
 *   POST /change-password  — submit new password
 *   GET  /sessions         — active sessions list
 *   POST /sessions/{id}/revoke — revoke one session
 *   GET  /mfa              — MFA management (enroll, disable)
 *   POST /mfa/enroll|verify|disable — MFA operations
 *
 * Auth flow:
 *   1. GET /login redirects to the standard /t/{slug}/protocol/openid-connect/auth
 *      with PKCE (code_challenge/code_verifier). The verifier is stored in a
 *      short-lived HMAC-signed cookie to prevent CSRF.
 *   2. After login (+ MFA if required), the auth server redirects to /account/callback.
 *   3. /callback exchanges the code + verifier for tokens, decodes the userId from
 *      the access token's sub claim, and creates a PortalSession.
 *
 * MFA is handled by the standard auth flow (AuthRoutes.kt) — no duplicate MFA logic here.
 * Password expiry is enforced by AuthService.authenticate() — portal login benefits automatically.
 *
 * Auth guard: all /account/{path} routes except /login and /callback redirect to /account/login
 * if no valid PortalSession cookie is found.
 */
fun Route.portalRoutes(
    accountSelfService: AccountSelfService,
    tenantRepository: TenantRepository,
    sessionRepository: SessionRepository? = null,
    mfaService: MfaService? = null,
    oauthService: OAuthService? = null,
    socialAccountRepository: SocialAccountRepository? = null,
    linkedIdentityService: com.kauth.domain.service.LinkedIdentityService? = null,
    usernameChangeService: com.kauth.domain.service.UsernameChangeService? = null,
    consentService: com.kauth.domain.service.ConsentService? = null,
    baseUrl: String = "",
    encryptionService: EncryptionService,
    translationPort: TranslationPort,
    impersonationService: com.kauth.domain.service.ImpersonationService? = null,
    webAuthnService: WebAuthnService? = null,
) {
    // Must equal the portal client's registered redirect URI (PortalClientProvisioning).
    fun portalCallbackUri(slug: String): String =
        (tenantRepository.findBySlug(slug)?.publicPrefix(baseUrl) ?: "$baseUrl/t/$slug") + "/account/callback"

    fun ApplicationCall.portalViewContext(tenant: Tenant?): ViewContext {
        val theme = tenant?.theme ?: TenantTheme.DEFAULT
        val portal = sessions.get<PortalSession>()
        val impersonation =
            if (portal != null && portal.isImpersonation) {
                com.kauth.adapter.web.ImpersonationContext(
                    adminUsername = portal.impersonatorAdminUsername.orEmpty(),
                    targetUsername = portal.username,
                )
            } else {
                null
            }
        return ViewContext(
            theme = theme,
            workspaceName = tenant?.displayName ?: "KotAuth",
            locale = resolveLocale(tenant, translationPort),
            translator = translationPort,
            impersonation = impersonation,
        )
    }
    route("/t/{slug}/account") {
        // ------------------------------------------------------------------
        // Login — redirect to standard OAuth auth endpoint (PKCE)
        // ------------------------------------------------------------------

        get("/login") {
            val slug = call.parameters["slug"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            tenantRepository.findBySlug(slug) ?: return@get call.respond(HttpStatusCode.NotFound)
            // Master has no portal client; its accounts sign in through the admin console.
            if (slug == Tenant.MASTER_SLUG) return@get call.respondRedirect("/admin/login")

            if (oauthService == null) {
                // Fallback: show the old login page if OAuth service is not wired
                val tenant = tenantRepository.findBySlug(slug)!!
                val error = call.request.queryParameters["error"]
                return@get call.respondHtml(
                    HttpStatusCode.OK,
                    PortalView.loginPage(
                        slug,
                        call.portalViewContext(tenant),
                        error,
                        tenant.securityConfig.loginIdentifierMode,
                    ),
                )
            }

            // Generate PKCE verifier + challenge
            val verifier = generatePkceVerifier()
            val challenge = generatePkceChallenge(verifier)
            val state = generatePkceVerifier()

            // Store the verifier in a short-lived signed cookie (5 min) to survive
            // the round-trip through the auth server
            val cookieVal = encryptionService.signCookie("$verifier|$slug|${System.currentTimeMillis()}|$state")
            call.response.cookies.append(
                name = "KOTAUTH_PORTAL_PKCE",
                value = cookieVal,
                maxAge = 300L,
                httpOnly = true,
                secure = baseUrl.startsWith("https://", ignoreCase = true),
                path = "/t/$slug/account",
            )

            // Try silent SSO first — if a KOTAUTH_SSO cookie exists from prior
            // authentication (typically the SaaS app), this redirects with a
            // code and the user lands on /account/profile without seeing the
            // login form. /callback handles the prompt=none failure path by
            // bouncing back here with ?prompt_failed=true to break the loop.
            val promptFailed = call.request.queryParameters["prompt_failed"] == "true"

            val redirectUri = portalCallbackUri(slug)
            val authEndpoint = "/t/$slug/authorize"
            val authUrl =
                buildString {
                    append(authEndpoint)
                    append("?response_type=code")
                    append("&client_id=").append(PortalClientProvisioning.PORTAL_CLIENT_ID)
                    append("&redirect_uri=").append(java.net.URLEncoder.encode(redirectUri, "UTF-8"))
                    append("&scope=openid+profile+email")
                    append("&code_challenge=").append(challenge)
                    append("&code_challenge_method=S256")
                    append("&state=").append(state)
                    if (!promptFailed) append("&prompt=none")
                }
            call.respondRedirect(authUrl)
        }

        // ------------------------------------------------------------------
        // OAuth callback — exchange code for tokens, create portal session
        // ------------------------------------------------------------------

        get("/callback") {
            val slug = call.parameters["slug"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            val code = call.request.queryParameters["code"]
            val error = call.request.queryParameters["error"]

            // Silent SSO miss — the KOTAUTH_SSO cookie was absent or rejected.
            // Loop back to /login with the marker that suppresses prompt=none on
            // the next attempt so the user actually sees the form.
            if (error == "login_required") {
                return@get call.respondRedirect("/t/$slug/account/login?prompt_failed=true")
            }

            if (oauthService == null || code.isNullOrBlank()) {
                val desc = error ?: "Authentication failed. Please try again."
                return@get call.respondRedirect(
                    "/t/$slug/account/login?error=${encodeParam(desc)}",
                )
            }

            // Verify and extract PKCE verifier from signed cookie
            val rawPkce = call.request.cookies["KOTAUTH_PORTAL_PKCE"]
            if (rawPkce.isNullOrBlank()) {
                return@get call.respondRedirect(
                    "/t/$slug/account/login?error=${encodeParam("Session expired. Please try again.")}",
                )
            }
            val pkcePayload = encryptionService.verifyCookie(rawPkce)
            if (pkcePayload == null) {
                return@get call.respondRedirect(
                    "/t/$slug/account/login?error=${encodeParam("Invalid session. Please try again.")}",
                )
            }
            val pkceParts = pkcePayload.split("|")
            if (pkceParts.size != 4 || pkceParts[1] != slug) {
                return@get call.respondRedirect(
                    "/t/$slug/account/login?error=${encodeParam("Session mismatch. Please try again.")}",
                )
            }
            val verifier = pkceParts[0]
            val timestamp = pkceParts[2].toLongOrNull() ?: 0L
            val state = pkceParts[3]
            if (System.currentTimeMillis() - timestamp > 300_000) {
                return@get call.respondRedirect(
                    "/t/$slug/account/login?error=${encodeParam("Login session expired. Please try again.")}",
                )
            }
            val callbackState = call.request.queryParameters["state"]
            if (callbackState != state) {
                return@get call.respondRedirect(
                    "/t/$slug/account/login?error=${encodeParam("Invalid state parameter. Please try again.")}",
                )
            }

            // Clear the PKCE cookie — single-use
            call.response.cookies.append(
                name = "KOTAUTH_PORTAL_PKCE",
                value = "",
                maxAge = 0L,
                secure = baseUrl.startsWith("https://", ignoreCase = true),
                path = "/t/$slug/account",
                httpOnly = true,
            )

            val redirectUri = portalCallbackUri(slug)
            val ipAddress = call.request.origin.remoteAddress
            val userAgent = call.request.headers["User-Agent"]

            val tokenResult =
                oauthService.exchangeAuthorizationCode(
                    tenantSlug = slug,
                    code = code,
                    clientId = PortalClientProvisioning.PORTAL_CLIENT_ID,
                    redirectUri = redirectUri,
                    codeVerifier = verifier,
                    clientSecret = null, // PUBLIC client — no secret
                    ipAddress = ipAddress,
                    userAgent = userAgent,
                )

            if (tokenResult is OAuthResult.Failure) {
                return@get call.respondRedirect(
                    "/t/$slug/account/login?error=${encodeParam("Login failed: ${tokenResult.error}")}",
                )
            }

            // Decode userId and username from the access token payload (base64 JWT claim)
            val accessToken = (tokenResult as OAuthResult.Success).value.access_token
            val claims = decodeJwtPayload(accessToken)
            val username = claims["preferred_username"] ?: ""
            val tenantObj = tenantRepository.findBySlug(slug)
            val userId =
                tenantObj?.let { t -> claims["sub"]?.let { accountSelfService.userIdForSubject(t.id, it) } }?.value

            if (userId == null || tenantObj == null) {
                return@get call.respondRedirect(
                    "/t/$slug/account/login?error=${encodeParam("Could not establish portal session.")}",
                )
            }

            val latestSession =
                accountSelfService
                    .getActiveSessions(UserId(userId), tenantObj.id)
                    .maxByOrNull { it.createdAt }

            call.sessions.set(
                PortalSession(
                    userId = userId,
                    tenantId = tenantObj.id.value,
                    tenantSlug = slug,
                    username = username,
                    portalSessionId = latestSession?.id?.value,
                    accountLabel =
                        claims["email"].takeIf {
                            tenantObj.securityConfig.loginIdentifierMode == LoginIdentifierMode.EMAIL
                        },
                ),
            )

            // If the tenant requires MFA but this user hasn't enrolled yet, redirect
            // directly to the MFA setup page with a prominent notice instead of landing
            // on the profile page. The standard login flow normally blocks these users
            // outright, but for portal logins we bypass that gate (in AuthRoutes) and
            // handle it here as a softer, guided redirect.
            val mfaSetupNeeded =
                mfaService != null &&
                    tenantObj.mfaPolicy != "optional" &&
                    !mfaService.shouldChallengeMfa(UserId(userId))

            if (mfaSetupNeeded) {
                val notice =
                    encodeParam(
                        "⚠\uFE0F Multi-factor authentication is required for your account. " +
                            "Please set up an authenticator app below to keep your account secure.",
                    )
                call.respondRedirect("/t/$slug/account/mfa?notice=$notice")
            } else if (!tenantObj.securityConfig.passwordLoginEnabled) {
                val hasPasskeys = webAuthnService?.listForUser(UserId(userId), tenantObj.id)?.isNotEmpty() ?: false
                if (!hasPasskeys) {
                    call.respondRedirect("/t/$slug/account/enroll-passkey")
                } else {
                    call.respondRedirect("/t/$slug/launcher")
                }
            } else {
                call.respondRedirect("/t/$slug/launcher")
            }
        }

        if (impersonationService != null) {
            portalImpersonationStopRoute(impersonationService)
        }

        post("/logout") {
            val slug = call.parameters["slug"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            call.sessions.clear<PortalSession>()
            // Wipe the SSO witness too — otherwise the redirect to /account/login
            // would silent-auth the user straight back into the session they
            // just signed out of.
            call.clearSsoCookie(slug)
            call.respondRedirect("/t/$slug/account/login")
        }

        // ------------------------------------------------------------------
        // Auth guard — everything below requires an active portal session
        // ------------------------------------------------------------------

        fun ApplicationCall.portalSession(slug: String): PortalSession? {
            val session = sessions.get<PortalSession>() ?: return null
            if (session.tenantSlug != slug) return null
            // Validate the backing DB session hasn't been revoked by an admin
            val dbSessionId = session.portalSessionId
            if (dbSessionId != null && sessionRepository != null) {
                val dbSession = sessionRepository.findById(SessionId(dbSessionId))
                if (dbSession == null || dbSession.endsPortal()) {
                    sessions.clear<PortalSession>()
                    return null
                }
            }
            return session
        }

        // ------------------------------------------------------------------
        // Post-magic-link passkey enrollment landing
        // ------------------------------------------------------------------

        get("/enroll-passkey") {
            val slug = call.parameters["slug"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            call.portalSession(slug) ?: return@get call.respondRedirect("/t/$slug/account/login")
            val tenant = tenantRepository.findBySlug(slug) ?: return@get call.respond(HttpStatusCode.NotFound)
            call.respondHtml(HttpStatusCode.OK, postMagicLinkPage(slug, call.portalViewContext(tenant)))
        }

        // ------------------------------------------------------------------
        // Profile
        // ------------------------------------------------------------------

        get("/profile") {
            val slug = call.parameters["slug"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            val session = call.portalSession(slug) ?: return@get call.respondRedirect("/t/$slug/account/login")
            val tenant = tenantRepository.findBySlug(slug) ?: return@get call.respond(HttpStatusCode.NotFound)
            val successMsg = call.request.queryParameters["saved"]
            val errorMsg = call.request.queryParameters["error"]

            val user =
                when (val r = accountSelfService.getProfile(UserId(session.userId), TenantId(session.tenantId))) {
                    is SelfServiceResult.Success -> r.value
                    is SelfServiceResult.Failure -> null
                }

            val connectedAccounts = socialAccountRepository?.findByUserId(UserId(session.userId)) ?: emptyList()
            val onlyWayIn =
                linkedIdentityService
                    ?.let { service ->
                        connectedAccounts
                            .map { it.provider }
                            .filter { service.isOnlyWayToSignIn(tenant.id, UserId(session.userId), it) }
                            .toSet()
                    }.orEmpty()

            call.respondHtml(
                HttpStatusCode.OK,
                PortalView.profilePage(
                    slug = slug,
                    session = session,
                    ctx = call.portalViewContext(tenant),
                    layout = tenant.portalConfig.layout,
                    successMsg = successMsg,
                    errorMsg = errorMsg,
                    email = user?.email ?: "",
                    fullName = user?.fullName ?: "",
                    connectedAccounts = connectedAccounts,
                    nameFormat = tenant.nameFormat,
                    givenName = user?.givenName.orEmpty(),
                    familyName = user?.familyName.orEmpty(),
                    showUsername = tenant.securityConfig.loginIdentifierMode != LoginIdentifierMode.EMAIL,
                    onlyWayIn = onlyWayIn,
                    canDisconnect = linkedIdentityService != null,
                    usernameChange =
                        usernameChangeService?.let { service ->
                            user
                                ?.takeIf { service.isEnabled(tenant.id) }
                                ?.let { UsernameChangeState(nextAllowedAt = service.nextAllowedAt(it)) }
                        },
                ),
            )
        }

        post("/profile") {
            val slug = call.parameters["slug"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val session = call.portalSession(slug) ?: return@post call.respondRedirect("/t/$slug/account/login")
            val params = call.receiveParameters()
            val email = params["email"]?.trim() ?: ""
            val fullName = params["full_name"]?.trim() ?: ""

            when (
                val result =
                    accountSelfService.updateProfile(
                        UserId(session.userId),
                        TenantId(session.tenantId),
                        email,
                        fullName,
                        givenName = params["given_name"],
                        familyName = params["family_name"],
                    )
            ) {
                is SelfServiceResult.Success ->
                    call.respondRedirect("/t/$slug/account/profile?saved=true")
                is SelfServiceResult.Failure ->
                    call.respondRedirect("/t/$slug/account/profile?error=${encodeParam(result.error.message)}")
            }
        }

        post("/connected-accounts/{provider}/disconnect") {
            val slug = call.parameters["slug"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val session = call.portalSession(slug) ?: return@post call.respondRedirect("/t/$slug/account/login")
            if (session.isImpersonation || linkedIdentityService == null) {
                return@post call.respond(HttpStatusCode.Forbidden)
            }
            val tenant = tenantRepository.findBySlug(slug) ?: return@post call.respond(HttpStatusCode.NotFound)
            val provider =
                call.parameters["provider"]?.let(ProviderKey::of)
                    ?: return@post call.respond(HttpStatusCode.BadRequest)
            val result =
                linkedIdentityService.unlinkOwn(
                    tenantId = TenantId(session.tenantId),
                    userId = UserId(session.userId),
                    provider = provider,
                    ipAddress = call.request.origin.remoteAddress,
                )
            when (result) {
                UnlinkResult.Unlinked -> call.respondRedirect("/t/$slug/account/profile?saved=disconnected")
                UnlinkResult.OnlyWayToSignIn -> {
                    val message = call.portalViewContext(tenant).t("CONNECTED_ACCOUNTS_ONLY_WAY")
                    call.respondRedirect("/t/$slug/account/profile?error=${encodeParam(message)}")
                }
                UnlinkResult.NotLinked -> call.respond(HttpStatusCode.NotFound)
            }
        }

        post("/username") {
            val slug = call.parameters["slug"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val session = call.portalSession(slug) ?: return@post call.respondRedirect("/t/$slug/account/login")
            if (session.isImpersonation || usernameChangeService == null) {
                return@post call.respond(HttpStatusCode.Forbidden)
            }
            val tenant = tenantRepository.findBySlug(slug) ?: return@post call.respond(HttpStatusCode.NotFound)
            val requested = call.receiveParameters()["username"].orEmpty()
            val result =
                usernameChangeService.changeOwn(
                    tenantId = TenantId(session.tenantId),
                    userId = UserId(session.userId),
                    requested = requested,
                    ipAddress = call.request.origin.remoteAddress,
                )
            val ctx = call.portalViewContext(tenant)
            val error =
                when (result) {
                    is UsernameChangeResult.Changed -> {
                        call.sessions.set(session.copy(username = result.user.username))
                        return@post call.respondRedirect("/t/$slug/account/profile?saved=username")
                    }
                    UsernameChangeResult.Unchanged -> return@post call.respondRedirect("/t/$slug/account/profile")
                    UsernameChangeResult.Disabled -> return@post call.respond(HttpStatusCode.Forbidden)
                    UsernameChangeResult.NotFound -> return@post call.respond(HttpStatusCode.NotFound)
                    UsernameChangeResult.TooManyAttempts -> ctx.t("PORTAL_USERNAME_TOO_MANY")
                    is UsernameChangeResult.CoolingDown ->
                        ctx.t("PORTAL_USERNAME_COOLDOWN", UsernameChangeState.dayOf(result.nextAllowedAt))
                    is UsernameChangeResult.Invalid -> result.message
                    is UsernameChangeResult.Taken -> result.message
                }
            call.respondRedirect("/t/$slug/account/profile?error=${encodeParam(error)}")
        }

        post("/delete") {
            val slug = call.parameters["slug"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val session = call.portalSession(slug) ?: return@post call.respondRedirect("/t/$slug/account/login")
            if (session.isImpersonation) {
                return@post call.respond(HttpStatusCode.Forbidden)
            }
            val confirmUsername = call.receiveParameters()["confirm_username"]?.trim() ?: ""

            // What the page asked for: the address where usernames are assigned, else the username.
            if (!confirmUsername.equals(session.account.name, ignoreCase = true)) {
                return@post call.respondRedirect(
                    "/t/$slug/account/profile?error=${encodeParam("Username confirmation does not match.")}",
                )
            }

            when (val result = accountSelfService.disableAccount(UserId(session.userId), TenantId(session.tenantId))) {
                is SelfServiceResult.Success -> {
                    call.sessions.clear<PortalSession>()
                    call.respondRedirect(
                        "/t/$slug/account/login?error=${encodeParam("Your account has been deleted.")}",
                    )
                }
                is SelfServiceResult.Failure ->
                    call.respondRedirect("/t/$slug/account/profile?error=${encodeParam(result.error.message)}")
            }
        }

        // The Security group in the nav lists its pages; the old overview address opens the first.
        get("/security") {
            val slug = call.parameters["slug"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            call.portalSession(slug) ?: return@get call.respondRedirect("/t/$slug/account/login")
            call.respondRedirect("/t/$slug/account/mfa")
        }

        // ------------------------------------------------------------------
        // Change password (moved off the overview — keeps its own URL)
        // ------------------------------------------------------------------

        get("/change-password") {
            val slug = call.parameters["slug"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            val session = call.portalSession(slug) ?: return@get call.respondRedirect("/t/$slug/account/login")
            if (session.isImpersonation) return@get call.respond(HttpStatusCode.Forbidden)
            val tenant = tenantRepository.findBySlug(slug) ?: return@get call.respond(HttpStatusCode.NotFound)
            val errorMsg = call.request.queryParameters["error"]

            call.respondHtml(
                HttpStatusCode.OK,
                PortalView.securityPage(
                    slug = slug,
                    session = session,
                    ctx = call.portalViewContext(tenant),
                    layout = tenant.portalConfig.layout,
                    errorMsg = errorMsg,
                    passwordPolicy = tenant.securityConfig,
                ),
            )
        }

        // ------------------------------------------------------------------
        // Sessions
        // ------------------------------------------------------------------

        get("/sessions") {
            val slug = call.parameters["slug"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            val session = call.portalSession(slug) ?: return@get call.respondRedirect("/t/$slug/account/login")
            val tenant = tenantRepository.findBySlug(slug) ?: return@get call.respond(HttpStatusCode.NotFound)
            val sessions = accountSelfService.getActiveSessions(UserId(session.userId), TenantId(session.tenantId))
            val successMsg = call.request.queryParameters["saved"]

            call.respondHtml(HttpStatusCode.OK) {
                portalSessionsPage(
                    tenant,
                    session,
                    sessions,
                    call.portalViewContext(tenant),
                    tenant.portalConfig.layout,
                    session.portalSessionId,
                    successMsg,
                )
            }
        }

        post("/change-password") {
            val slug = call.parameters["slug"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val session = call.portalSession(slug) ?: return@post call.respondRedirect("/t/$slug/account/login")
            if (session.isImpersonation) {
                return@post call.respond(HttpStatusCode.Forbidden)
            }
            val params = call.receiveParameters()
            val current = params["current_password"] ?: ""
            val newPw = params["new_password"] ?: ""

            when (
                val result =
                    accountSelfService.changePassword(
                        UserId(session.userId),
                        TenantId(session.tenantId),
                        current,
                        newPw,
                    )
            ) {
                is SelfServiceResult.Success -> {
                    // All sessions revoked — clear portal cookie, redirect to login
                    call.sessions.clear<PortalSession>()
                    call.respondRedirect(
                        "/t/$slug/account/login?error=${encodeParam("Password changed. Please log in again.")}",
                    )
                }
                is SelfServiceResult.Failure ->
                    call.respondRedirect("/t/$slug/account/change-password?error=${encodeParam(result.error.message)}")
            }
        }

        get("/apps") {
            val slug = call.parameters["slug"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            val session = call.portalSession(slug) ?: return@get call.respondRedirect("/t/$slug/account/login")
            val tenant = tenantRepository.findBySlug(slug) ?: return@get call.respond(HttpStatusCode.NotFound)
            val entries =
                consentService
                    ?.grantsFor(tenant.id, UserId(session.userId))
                    ?.map { grant ->
                        AppAccessEntry(
                            grant,
                            consentService.describe(grant.application, grant.consent.scopes.joinToString(" ")),
                        )
                    }.orEmpty()
            call.respondHtml(HttpStatusCode.OK) {
                portalAppAccessPage(
                    tenant,
                    session,
                    entries,
                    call.portalViewContext(tenant),
                    tenant.portalConfig.layout,
                    revoked = call.request.queryParameters["saved"] == "revoked",
                )
            }
        }

        post("/apps/{appId}/revoke") {
            val slug = call.parameters["slug"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val session = call.portalSession(slug) ?: return@post call.respondRedirect("/t/$slug/account/login")
            if (session.isImpersonation || consentService == null) {
                return@post call.respond(HttpStatusCode.Forbidden)
            }
            val appId =
                call.parameters["appId"]?.toIntOrNull()?.let(::ApplicationId)
                    ?: return@post call.respond(HttpStatusCode.BadRequest)
            val revoked =
                consentService.revokeOwn(
                    tenantId = TenantId(session.tenantId),
                    userId = UserId(session.userId),
                    applicationId = appId,
                    ipAddress = call.request.origin.remoteAddress,
                )
            if (!revoked) return@post call.respond(HttpStatusCode.NotFound)
            call.respondRedirect("/t/$slug/account/apps?saved=revoked")
        }

        post("/sessions/{sessionId}/revoke") {
            val slug = call.parameters["slug"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val session = call.portalSession(slug) ?: return@post call.respondRedirect("/t/$slug/account/login")
            val sessionId =
                call.parameters["sessionId"]?.toIntOrNull()?.let { SessionId(it) }
                    ?: return@post call.respond(HttpStatusCode.BadRequest)

            accountSelfService.revokeSession(UserId(session.userId), TenantId(session.tenantId), sessionId)
            call.respondRedirect("/t/$slug/account/sessions?saved=true")
        }

        post("/sessions/revoke-others") {
            val slug = call.parameters["slug"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val session = call.portalSession(slug) ?: return@post call.respondRedirect("/t/$slug/account/login")
            val keepId = session.portalSessionId?.let { SessionId(it) }
            if (keepId == null) {
                return@post call.respondRedirect(
                    "/t/$slug/account/sessions?error=${encodeParam("Could not identify current session.")}",
                )
            }
            accountSelfService.revokeOtherSessions(UserId(session.userId), TenantId(session.tenantId), keepId)
            call.respondRedirect("/t/$slug/account/sessions?saved=true")
        }

        // ------------------------------------------------------------------
        // MFA management page
        // ------------------------------------------------------------------

        get("/mfa") {
            val slug = call.parameters["slug"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            val session = call.portalSession(slug) ?: return@get call.respondRedirect("/t/$slug/account/login")
            val tenant = tenantRepository.findBySlug(slug) ?: return@get call.respond(HttpStatusCode.NotFound)
            val mfaEnabled = mfaService?.shouldChallengeMfa(UserId(session.userId)) ?: false
            val recoveryCodes =
                mfaService?.let { mfa ->
                    val factor = mfa.secondFactorFor(UserId(session.userId), tenant)
                    RecoveryCodesCard(
                        left = mfa.recoveryCodesLeft(UserId(session.userId), tenant.id),
                        byCode = factor.acceptsCode,
                        byPasskey = factor.acceptsPasskey,
                    ).takeIf { factor.isEnrolled }
                }
            val successMsg = call.request.queryParameters["success"]
            val errorMsg = call.request.queryParameters["error"]
            // notice = shown when the user was redirected here because MFA setup is required
            val noticeMsg = call.request.queryParameters["notice"]

            call.respondHtml(
                HttpStatusCode.OK,
                PortalView.mfaPage(
                    slug = slug,
                    session = session,
                    ctx = call.portalViewContext(tenant),
                    layout = tenant.portalConfig.layout,
                    mfaEnabled = mfaEnabled,
                    recoveryCodes = recoveryCodes,
                    successMsg = successMsg,
                    errorMsg = errorMsg,
                    noticeMsg = noticeMsg,
                ),
            )
        }

        // ------------------------------------------------------------------
        // MFA self-service (JSON API, consumed by portal UI)
        // ------------------------------------------------------------------

        // POST /t/{slug}/account/mfa/enroll — start TOTP enrollment
        post("/mfa/enroll") {
            val slug = call.parameters["slug"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val session =
                call.portalSession(slug)
                    ?: return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "not_authenticated"))
            if (session.isImpersonation) {
                return@post call.respond(HttpStatusCode.Forbidden, mapOf("error" to "Impersonation"))
            }
            if (mfaService == null) return@post call.respond(HttpStatusCode.NotFound)

            val tenant = tenantRepository.findById(TenantId(session.tenantId))
            val issuer = tenant?.displayName ?: "KotAuth"

            when (val result = mfaService.beginEnrollment(UserId(session.userId), TenantId(session.tenantId), issuer)) {
                is MfaResult.Success ->
                    call.respond(
                        buildJsonObject {
                            put("totp_uri", result.value.totpUri)
                            putJsonArray("recovery_codes") {
                                result.value.recoveryCodes.forEach { add(it) }
                            }
                        },
                    )
                is MfaResult.Failure ->
                    call.respond(
                        HttpStatusCode.Conflict,
                        buildJsonObject {
                            put("error", result.error.toCode())
                        },
                    )
            }
        }

        // POST /t/{slug}/account/mfa/verify — confirm enrollment with TOTP code
        post("/mfa/verify") {
            val slug = call.parameters["slug"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val session =
                call.portalSession(slug)
                    ?: return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "not_authenticated"))
            if (session.isImpersonation) {
                return@post call.respond(HttpStatusCode.Forbidden, mapOf("error" to "Impersonation"))
            }
            if (mfaService == null) return@post call.respond(HttpStatusCode.NotFound)

            val params = call.receiveParameters()
            val code = params["code"]?.trim() ?: ""

            when (val result = mfaService.verifyEnrollment(UserId(session.userId), code)) {
                is MfaResult.Success -> call.respond(mapOf("status" to "verified"))
                is MfaResult.Failure ->
                    call.respond(
                        HttpStatusCode.BadRequest,
                        mapOf(
                            "error" to result.error.toCode(),
                        ),
                    )
            }
        }

        // POST /t/{slug}/account/mfa/disable — remove MFA enrollment
        post("/mfa/disable") {
            val slug = call.parameters["slug"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val session =
                call.portalSession(slug)
                    ?: return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "not_authenticated"))
            if (session.isImpersonation) {
                return@post call.respond(HttpStatusCode.Forbidden, mapOf("error" to "Impersonation"))
            }
            if (mfaService == null) return@post call.respond(HttpStatusCode.NotFound)

            mfaService.disableMfa(UserId(session.userId), TenantId(session.tenantId))
            call.respond(mapOf("status" to "disabled"))
        }

        // ------------------------------------------------------------------
        // Passkeys management page
        // ------------------------------------------------------------------

        get("/passkeys") {
            val slug = call.parameters["slug"] ?: return@get call.respond(HttpStatusCode.BadRequest)
            val session = call.portalSession(slug) ?: return@get call.respondRedirect("/t/$slug/account/login")
            val tenant = tenantRepository.findBySlug(slug) ?: return@get call.respond(HttpStatusCode.NotFound)
            val credentials =
                if (webAuthnService != null) {
                    webAuthnService.listForUser(UserId(session.userId), TenantId(session.tenantId))
                } else {
                    emptyList()
                }
            // The query only asks; the notice shows while a factor remains and no code is left.
            val codesRevoked =
                call.request.queryParameters["notice"] == "recovery-codes-revoked" &&
                    mfaService != null &&
                    mfaService.secondFactorFor(UserId(session.userId), tenant).isEnrolled &&
                    mfaService.recoveryCodesLeft(UserId(session.userId), tenant.id) == 0
            call.respondHtml(
                HttpStatusCode.OK,
                PortalView.passkeysPage(
                    slug = slug,
                    session = session,
                    ctx = call.portalViewContext(tenant),
                    layout = tenant.portalConfig.layout,
                    credentials = credentials,
                    recoveryCodesRevoked = codesRevoked,
                ),
            )
        }
    }
}

private fun MfaError.toCode(): String =
    when (this) {
        is MfaError.UserNotFound -> "user_not_found"
        is MfaError.TenantNotFound -> "tenant_not_found"
        is MfaError.AlreadyEnrolled -> "already_enrolled"
        is MfaError.NotEnrolled -> "not_enrolled"
        is MfaError.InvalidCode -> "invalid_code"
        is MfaError.ReplayRejected -> "replay_rejected"
        is MfaError.TotpLocked -> "totp_locked"
        is MfaError.NoRecoveryCodesLeft -> "no_recovery_codes"
    }

private fun encodeParam(value: String) = java.net.URLEncoder.encode(value, "UTF-8")
