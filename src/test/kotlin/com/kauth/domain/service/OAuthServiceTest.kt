package com.kauth.domain.service

import com.kauth.domain.model.AccessTokenClaims
import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.AuthorizationCode
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.ResourceServer
import com.kauth.domain.model.ResourceServerId
import com.kauth.domain.model.Session
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TokenResponse
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.util.sha256Hex
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuthorizationCodeRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTokenPort
import com.kauth.fakes.FakeUserRepository
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for [OAuthService].
 *
 * Covers:
 *   - Authorization Code issuance (including PKCE enforcement for public clients)
 *   - Code exchange: happy path, expired code, tampered PKCE verifier, replayed code
 *   - Client Credentials flow
 *   - Refresh Token rotation
 */
class OAuthServiceTest {
    // -------------------------------------------------------------------------
    // Fakes
    // -------------------------------------------------------------------------

    private val tenants = FakeTenantRepository()
    private val users = FakeUserRepository()
    private val apps = FakeApplicationRepository()
    private val authCodes = FakeAuthorizationCodeRepository()
    private val sessions = FakeSessionRepository()
    private val hasher = FakePasswordHasher()
    private val tokens = FakeTokenPort()
    private val auditLog = FakeAuditLogPort()
    private val resourceServers = com.kauth.fakes.FakeResourceServerRepository()

    private val svc =
        OAuthService(
            tenantRepository = tenants,
            userRepository = users,
            applicationRepository = apps,
            sessionRepository = sessions,
            authCodeRepository = authCodes,
            tokenPort = tokens,
            passwordHasher = hasher,
            auditLog = auditLog,
            resourceServerRepository = resourceServers,
        )

    // -------------------------------------------------------------------------
    // Fixtures
    // -------------------------------------------------------------------------

    private val testTenant = Tenant(id = TenantId(1), slug = "acme", displayName = "Acme", issuerUrl = null)
    private val testUser =
        User(
            id = UserId(10),
            tenantId = TenantId(1),
            username = "alice",
            email = "alice@example.com",
            fullName = "Alice",
            passwordHash = "hashed:pw",
            enabled = true,
        )

    /** Public client — PKCE required. */
    private val publicClient =
        Application(
            id = ApplicationId(1),
            tenantId = TenantId(1),
            clientId = "spa-app",
            name = "SPA",
            description = null,
            accessType = AccessType.PUBLIC,
            enabled = true,
            redirectUris = listOf("https://app.example.com/callback"),
            grantTypes = GrantType.defaultsFor(AccessType.PUBLIC),
        )

    /** Confidential client — secret required, PKCE optional. */
    private val confidentialClient =
        Application(
            id = ApplicationId(2),
            tenantId = TenantId(1),
            clientId = "backend-app",
            name = "Backend",
            description = null,
            accessType = AccessType.CONFIDENTIAL,
            enabled = true,
            redirectUris = listOf("https://backend.example.com/callback"),
            grantTypes = GrantType.defaultsFor(AccessType.CONFIDENTIAL),
        )

    // Stable PKCE pair used across multiple tests
    private val pkceVerifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk" // 43-char base64url
    private val pkceChallenge = sha256Base64Url(pkceVerifier)

    @BeforeTest
    fun setup() {
        tenants.clear()
        users.clear()
        apps.clear()
        authCodes.clear()
        sessions.clear()
        auditLog.clear()
        tokens.reset()
        resourceServers.clear()

        tenants.add(testTenant)
        users.add(testUser)
        apps.add(publicClient)
        apps.add(confidentialClient, secretHash = hasher.hash("secret123"))
        resourceServers.registerClient(publicClient.id, publicClient.tenantId)
        resourceServers.registerClient(confidentialClient.id, confidentialClient.tenantId)
    }

    // =========================================================================
    // issueAuthorizationCode
    // =========================================================================

    @Test
    fun `issueAuthorizationCode returns TenantNotFound for unknown slug`() {
        val result =
            svc.issueAuthorizationCode(
                tenantSlug = "no-such",
                userId = UserId(10),
                clientId = "spa-app",
                redirectUri = "https://app.example.com/callback",
                scopes = "openid",
                codeChallenge = pkceChallenge,
                codeChallengeMethod = "S256",
                nonce = null,
                state = null,
            )
        assertIs<OAuthResult.Failure>(result)
        assertIs<OAuthError.TenantNotFound>(result.error)
    }

    @Test
    fun `issueAuthorizationCode refuses a disabled or missing user and writes no code`() {
        fun issue(userId: UserId) =
            svc.issueAuthorizationCode(
                tenantSlug = "acme",
                userId = userId,
                clientId = "spa-app",
                redirectUri = "https://app.example.com/callback",
                scopes = "openid",
                codeChallenge = pkceChallenge,
                codeChallengeMethod = "S256",
                nonce = null,
                state = null,
            )

        val missing = issue(UserId(404))
        assertIs<OAuthResult.Failure>(missing)
        assertIs<OAuthError.UserInactive>(missing.error)

        users.add(testUser.copy(id = UserId(11), username = "bob", email = "bob@example.com", enabled = false))
        val disabled = issue(UserId(11))
        assertIs<OAuthResult.Failure>(disabled)
        assertIs<OAuthError.UserInactive>(disabled.error)

        assertTrue(authCodes.all().isEmpty())
    }

    @Test
    fun `checkAuthorizeTarget names why a client and redirect_uri pair is not trusted`() {
        assertEquals(
            OAuthService.AuthorizeTarget.TRUSTED,
            svc.checkAuthorizeTarget("acme", "spa-app", "https://app.example.com/callback"),
        )
        assertEquals(
            OAuthService.AuthorizeTarget.UNREGISTERED_REDIRECT_URI,
            svc.checkAuthorizeTarget("acme", "spa-app", "https://evil.example/cb"),
        )
        assertEquals(
            OAuthService.AuthorizeTarget.UNKNOWN_CLIENT,
            svc.checkAuthorizeTarget("acme", "ghost-app", "https://app.example.com/callback"),
        )
        assertEquals(
            OAuthService.AuthorizeTarget.UNKNOWN_CLIENT,
            svc.checkAuthorizeTarget("no-such-tenant", "spa-app", "https://app.example.com/callback"),
        )
    }

    @Test
    fun `checkAuthorizeTarget reports a disabled client as disabled, even with a registered redirect_uri`() {
        apps.add(publicClient.copy(id = ApplicationId(99), clientId = "retired-app", enabled = false))
        assertEquals(
            OAuthService.AuthorizeTarget.DISABLED_CLIENT,
            svc.checkAuthorizeTarget("acme", "retired-app", "https://app.example.com/callback"),
        )
        assertFalse(svc.validateRedirectUri("acme", "retired-app", "https://app.example.com/callback"))
    }

    @Test
    fun `issueAuthorizationCode returns InvalidClient for unknown client_id`() {
        val result =
            svc.issueAuthorizationCode(
                tenantSlug = "acme",
                userId = UserId(10),
                clientId = "ghost-app",
                redirectUri = "https://app.example.com/callback",
                scopes = "openid",
                codeChallenge = pkceChallenge,
                codeChallengeMethod = "S256",
                nonce = null,
                state = null,
            )
        assertIs<OAuthResult.Failure>(result)
        assertIs<OAuthError.InvalidClient>(result.error)
    }

    @Test
    fun `issueAuthorizationCode returns InvalidRedirectUri for unregistered redirect URI`() {
        val result =
            svc.issueAuthorizationCode(
                tenantSlug = "acme",
                userId = UserId(10),
                clientId = "spa-app",
                redirectUri = "https://evil.attacker.com/steal",
                scopes = "openid",
                codeChallenge = pkceChallenge,
                codeChallengeMethod = "S256",
                nonce = null,
                state = null,
            )
        assertIs<OAuthResult.Failure>(result)
        assertIs<OAuthError.InvalidRedirectUri>(result.error)
    }

    // -------------------------------------------------------------------------
    // RFC 8252 §7.3 — loopback redirect URIs match on any port, for public clients only
    // -------------------------------------------------------------------------

    /** Public native client registered on a loopback URI with one fixed port. */
    private val nativeClient
        get() =
            publicClient.copy(
                id = ApplicationId(3),
                clientId = "native-app",
                redirectUris = listOf("http://127.0.0.1:47821/cb"),
            )

    /** Same loopback registration, but confidential — must NOT get the relaxation. */
    private val confidentialLoopbackClient
        get() =
            confidentialClient.copy(
                id = ApplicationId(4),
                clientId = "backend-loopback",
                redirectUris = listOf("http://127.0.0.1:47821/cb"),
            )

    @Test
    fun `issueAuthorizationCode accepts an ephemeral loopback port for a PUBLIC client`() {
        apps.add(nativeClient)
        val result =
            svc.issueAuthorizationCode(
                tenantSlug = "acme",
                userId = UserId(10),
                clientId = "native-app",
                redirectUri = "http://127.0.0.1:58139/cb",
                scopes = "openid",
                codeChallenge = pkceChallenge,
                codeChallengeMethod = "S256",
                nonce = null,
                state = null,
            )
        assertIs<OAuthResult.Success<AuthorizationCode>>(result)
    }

    @Test
    fun `issueAuthorizationCode refuses an ephemeral loopback port for a CONFIDENTIAL client`() {
        apps.add(confidentialLoopbackClient, secretHash = hasher.hash("secret123"))
        val result =
            svc.issueAuthorizationCode(
                tenantSlug = "acme",
                userId = UserId(10),
                clientId = "backend-loopback",
                redirectUri = "http://127.0.0.1:58139/cb",
                scopes = "openid",
                codeChallenge = null,
                codeChallengeMethod = null,
                nonce = null,
                state = null,
            )
        assertIs<OAuthResult.Failure>(result)
        assertIs<OAuthError.InvalidRedirectUri>(result.error)
    }

    @Test
    fun `issueAuthorizationCode still refuses a non-loopback host on a different port`() {
        val result =
            svc.issueAuthorizationCode(
                tenantSlug = "acme",
                userId = UserId(10),
                clientId = "spa-app",
                redirectUri = "https://app.example.com:9999/callback",
                scopes = "openid",
                codeChallenge = pkceChallenge,
                codeChallengeMethod = "S256",
                nonce = null,
                state = null,
            )
        assertIs<OAuthResult.Failure>(result)
        assertIs<OAuthError.InvalidRedirectUri>(result.error)
    }

    @Test
    fun `the code stays bound to the exact loopback URI it was issued for`() {
        apps.add(nativeClient)
        val issued =
            svc.issueAuthorizationCode(
                tenantSlug = "acme",
                userId = UserId(10),
                clientId = "native-app",
                redirectUri = "http://127.0.0.1:58139/cb",
                scopes = "openid",
                codeChallenge = pkceChallenge,
                codeChallengeMethod = "S256",
                nonce = null,
                state = null,
            )
        assertIs<OAuthResult.Success<AuthorizationCode>>(issued)

        // A different port at the token endpoint must still fail: the relaxation governs
        // which URIs a client may be sent to, never the code-to-callback binding.
        val redeemed =
            svc.exchangeAuthorizationCode(
                tenantSlug = "acme",
                code = issued.value.code,
                clientId = "native-app",
                clientSecret = null,
                redirectUri = "http://127.0.0.1:47821/cb",
                codeVerifier = pkceVerifier,
            )
        assertIs<OAuthResult.Failure>(redeemed)
        assertIs<OAuthError.InvalidGrant>(redeemed.error)
    }

    @Test
    fun `issueAuthorizationCode returns PkceRequired for PUBLIC client without code_challenge`() {
        val result =
            svc.issueAuthorizationCode(
                tenantSlug = "acme",
                userId = UserId(10),
                clientId = "spa-app",
                redirectUri = "https://app.example.com/callback",
                scopes = "openid",
                codeChallenge = null, // ← missing
                codeChallengeMethod = null,
                nonce = null,
                state = null,
            )
        assertIs<OAuthResult.Failure>(result)
        assertIs<OAuthError.PkceRequired>(result.error)
    }

    @Test
    fun `issueAuthorizationCode succeeds for public client with valid PKCE`() {
        val result =
            svc.issueAuthorizationCode(
                tenantSlug = "acme",
                userId = UserId(10),
                clientId = "spa-app",
                redirectUri = "https://app.example.com/callback",
                scopes = "openid profile",
                codeChallenge = pkceChallenge,
                codeChallengeMethod = "S256",
                nonce = "nonce-xyz",
                state = "state-abc",
            )
        assertIs<OAuthResult.Success<AuthorizationCode>>(result)
        val code = result.value
        assertNotNull(code.code)
        assertEquals(pkceChallenge, code.codeChallenge)
        assertTrue(code.isValid)
        assertTrue(auditLog.hasEvent(AuditEventType.AUTHORIZATION_CODE_ISSUED))
    }

    // =========================================================================
    // exchangeAuthorizationCode
    // =========================================================================

    @Test
    fun `exchangeAuthorizationCode returns InvalidGrant for unknown code`() {
        val result =
            svc.exchangeAuthorizationCode(
                tenantSlug = "acme",
                code = "no-such-code",
                clientId = "spa-app",
                redirectUri = "https://app.example.com/callback",
                codeVerifier = pkceVerifier,
                clientSecret = null,
            )
        assertIs<OAuthResult.Failure>(result)
        assertIs<OAuthError.InvalidGrant>(result.error)
    }

    @Test
    fun `exchangeAuthorizationCode returns InvalidGrant for expired code`() {
        // Save an already-expired code directly into the fake repository
        val expiredCode =
            AuthorizationCode(
                code = "expired-code",
                tenantId = TenantId(1),
                clientId = publicClient.id,
                userId = UserId(10),
                redirectUri = "https://app.example.com/callback",
                scopes = "openid",
                codeChallenge = pkceChallenge,
                codeChallengeMethod = "S256",
                expiresAt = Instant.now().minusSeconds(120), // ← in the past
            )
        authCodes.save(expiredCode)

        val result =
            svc.exchangeAuthorizationCode(
                tenantSlug = "acme",
                code = "expired-code",
                clientId = "spa-app",
                redirectUri = "https://app.example.com/callback",
                codeVerifier = pkceVerifier,
                clientSecret = null,
            )
        assertIs<OAuthResult.Failure>(result)
        assertIs<OAuthError.InvalidGrant>(result.error)
    }

    @Test
    fun `exchangeAuthorizationCode returns InvalidGrant when PKCE verifier does not match challenge`() {
        val issueResult =
            svc.issueAuthorizationCode(
                tenantSlug = "acme",
                userId = UserId(10),
                clientId = "spa-app",
                redirectUri = "https://app.example.com/callback",
                scopes = "openid",
                codeChallenge = pkceChallenge,
                codeChallengeMethod = "S256",
                nonce = null,
                state = null,
            )
        assertIs<OAuthResult.Success<*>>(issueResult)
        val code = (issueResult as OAuthResult.Success<AuthorizationCode>).value.code

        // Use a different verifier — SHA256 won't match the stored challenge
        val result =
            svc.exchangeAuthorizationCode(
                tenantSlug = "acme",
                code = code,
                clientId = "spa-app",
                redirectUri = "https://app.example.com/callback",
                codeVerifier = "tampered-verifier-that-is-long-enough-for-pkce-spec",
                clientSecret = null,
            )
        assertIs<OAuthResult.Failure>(result)
        assertIs<OAuthError.InvalidGrant>(result.error)
    }

    @Test
    fun `exchangeAuthorizationCode succeeds and marks code as consumed`() {
        val issueResult =
            svc.issueAuthorizationCode(
                tenantSlug = "acme",
                userId = UserId(10),
                clientId = "spa-app",
                redirectUri = "https://app.example.com/callback",
                scopes = "openid",
                codeChallenge = pkceChallenge,
                codeChallengeMethod = "S256",
                nonce = null,
                state = null,
            )
        val code = (issueResult as OAuthResult.Success<AuthorizationCode>).value.code

        val result =
            svc.exchangeAuthorizationCode(
                tenantSlug = "acme",
                code = code,
                clientId = "spa-app",
                redirectUri = "https://app.example.com/callback",
                codeVerifier = pkceVerifier,
                clientSecret = null,
            )

        assertIs<OAuthResult.Success<*>>(result)
        // Code must be consumed — replaying it must fail
        val replayResult =
            svc.exchangeAuthorizationCode(
                tenantSlug = "acme",
                code = code,
                clientId = "spa-app",
                redirectUri = "https://app.example.com/callback",
                codeVerifier = pkceVerifier,
                clientSecret = null,
            )
        assertIs<OAuthResult.Failure>(replayResult)
        assertIs<OAuthError.InvalidGrant>(replayResult.error)
    }

    private fun signInToSpa(): OAuthResult<*> {
        val code =
            (
                svc.issueAuthorizationCode(
                    tenantSlug = "acme",
                    userId = UserId(10),
                    clientId = "spa-app",
                    redirectUri = "https://app.example.com/callback",
                    scopes = "openid",
                    codeChallenge = pkceChallenge,
                    codeChallengeMethod = "S256",
                    nonce = null,
                    state = null,
                ) as OAuthResult.Success<AuthorizationCode>
            ).value.code
        return svc.exchangeAuthorizationCode(
            tenantSlug = "acme",
            code = code,
            clientId = "spa-app",
            redirectUri = "https://app.example.com/callback",
            codeVerifier = pkceVerifier,
            clientSecret = null,
        )
    }

    @Test
    fun `a sign-in past the per-app session limit ends the oldest session in that app`() {
        tenants.update(tenants.findBySlug("acme")!!.copy(maxConcurrentSessions = 2))

        repeat(3) { assertIs<OAuthResult.Success<*>>(signInToSpa()) }

        val usable = sessions.all().filter { it.userId == UserId(10) && it.isUsable }
        assertEquals(2, usable.size, "Only the two newest sessions stay")
        val ended = sessions.all().single { it.revokedAt != null }
        assertEquals(com.kauth.domain.model.Session.REVOCATION_REASON_SESSION_LIMIT, ended.revocationReason)
        assertEquals(usable.minOf { it.createdAt }.isAfter(ended.createdAt), true, "The oldest one is ended")
        assertTrue(auditLog.events.any { it.eventType == AuditEventType.SESSION_REVOKED })
    }

    @Test
    fun `without a limit every sign-in keeps its session`() {
        repeat(3) { signInToSpa() }

        assertEquals(3, sessions.all().count { it.userId == UserId(10) && it.isUsable })
    }

    @Test
    fun `the limit does not count sessions in other applications`() {
        tenants.update(tenants.findBySlug("acme")!!.copy(maxConcurrentSessions = 1))
        val otherApp =
            sessions.save(
                com.kauth.domain.model.Session(
                    tenantId = TenantId(1),
                    userId = UserId(10),
                    clientId =
                        com.kauth.domain.model
                            .ApplicationId(9_999),
                    accessTokenHash = "other-app",
                    refreshTokenHash = null,
                    scopes = "openid",
                    ipAddress = null,
                    userAgent = null,
                    expiresAt =
                        java.time.Instant
                            .now()
                            .plusSeconds(3600),
                ),
            )

        signInToSpa()
        signInToSpa()

        assertEquals(null, sessions.findById(otherApp.id!!)?.revokedAt, "Another app's session is untouched")
        assertEquals(1, sessions.all().count { it.clientId != otherApp.clientId && it.isUsable })
    }

    @Test
    fun `exchangeAuthorizationCode omits refresh token for client not registered for refresh_token grant`() {
        val codeOnlyClient =
            Application(
                id = ApplicationId(3),
                tenantId = TenantId(1),
                clientId = "code-only-app",
                name = "Code Only",
                description = null,
                accessType = AccessType.PUBLIC,
                enabled = true,
                redirectUris = listOf("https://code-only.example.com/callback"),
                grantTypes = setOf(GrantType.AUTHORIZATION_CODE),
            )
        apps.add(codeOnlyClient)
        resourceServers.registerClient(codeOnlyClient.id, codeOnlyClient.tenantId)

        val issueResult =
            svc.issueAuthorizationCode(
                tenantSlug = "acme",
                userId = UserId(10),
                clientId = "code-only-app",
                redirectUri = "https://code-only.example.com/callback",
                scopes = "openid",
                codeChallenge = pkceChallenge,
                codeChallengeMethod = "S256",
                nonce = null,
                state = null,
            )
        val code = (issueResult as OAuthResult.Success<AuthorizationCode>).value.code

        val result =
            svc.exchangeAuthorizationCode(
                tenantSlug = "acme",
                code = code,
                clientId = "code-only-app",
                redirectUri = "https://code-only.example.com/callback",
                codeVerifier = pkceVerifier,
                clientSecret = null,
            )

        assertIs<OAuthResult.Success<TokenResponse>>(result)
        assertNull(result.value.refresh_token)
        assertNull(result.value.refresh_expires_in)

        val session = sessions.all().single { it.clientId == codeOnlyClient.id }
        assertNull(session.refreshTokenHash)
        assertNull(session.refreshExpiresAt)
    }

    @Test
    fun `exchangeAuthorizationCode revokes all user sessions on replay attack`() {
        // First: create and exchange a valid code to get a session
        val issueResult =
            svc.issueAuthorizationCode(
                tenantSlug = "acme",
                userId = UserId(10),
                clientId = "spa-app",
                redirectUri = "https://app.example.com/callback",
                scopes = "openid",
                codeChallenge = pkceChallenge,
                codeChallengeMethod = "S256",
                nonce = null,
                state = null,
            )
        val code = (issueResult as OAuthResult.Success<AuthorizationCode>).value.code
        svc.exchangeAuthorizationCode(
            tenantSlug = "acme",
            code = code,
            clientId = "spa-app",
            redirectUri = "https://app.example.com/callback",
            codeVerifier = pkceVerifier,
            clientSecret = null,
        )

        // Now replay the already-used code — sessions must be revoked
        svc.exchangeAuthorizationCode(
            tenantSlug = "acme",
            code = code,
            clientId = "spa-app",
            redirectUri = "https://app.example.com/callback",
            codeVerifier = pkceVerifier,
            clientSecret = null,
        )

        val activeSessions = sessions.findActiveByUser(TenantId(1), UserId(10))
        assertEquals(0, activeSessions.size, "All sessions must be revoked after a replay attack")
        assertTrue(auditLog.hasEvent(AuditEventType.SESSION_REVOKED))
    }

    @Test
    fun `exchangeAuthorizationCode fails closed when repo is null but code has bound resources`() {
        val svcNoRepo =
            OAuthService(
                tenantRepository = tenants,
                userRepository = users,
                applicationRepository = apps,
                sessionRepository = sessions,
                authCodeRepository = authCodes,
                tokenPort = tokens,
                passwordHasher = hasher,
                auditLog = auditLog,
                resourceServerRepository = null,
            )

        val issueResult =
            svc.issueAuthorizationCode(
                tenantSlug = "acme",
                userId = UserId(10),
                clientId = "spa-app",
                redirectUri = "https://app.example.com/callback",
                scopes = "openid",
                codeChallenge = pkceChallenge,
                codeChallengeMethod = "S256",
                nonce = null,
                state = null,
                resources = listOf("https://api.example.com"),
            )
        val code = (issueResult as OAuthResult.Success<AuthorizationCode>).value.code

        val result =
            svcNoRepo.exchangeAuthorizationCode(
                tenantSlug = "acme",
                code = code,
                clientId = "spa-app",
                redirectUri = "https://app.example.com/callback",
                codeVerifier = pkceVerifier,
                clientSecret = null,
            )

        assertIs<OAuthResult.Failure>(result)
        assertIs<OAuthError.InvalidTarget>(result.error)
    }

    // =========================================================================
    // clientCredentials
    // =========================================================================

    @Test
    fun `clientCredentials returns InvalidClient for wrong secret`() {
        val result =
            svc.clientCredentials(
                tenantSlug = "acme",
                clientId = "backend-app",
                clientSecret = "wrong-secret",
                scopes = "openid",
            )
        assertIs<OAuthResult.Failure>(result)
        assertIs<OAuthError.InvalidClient>(result.error)
    }

    @Test
    fun `clientCredentials returns InvalidClient for public client`() {
        // Public clients are not allowed to use client_credentials flow
        val result =
            svc.clientCredentials(
                tenantSlug = "acme",
                clientId = "spa-app",
                clientSecret = "any",
                scopes = "openid",
            )
        assertIs<OAuthResult.Failure>(result)
        assertIs<OAuthError.InvalidClient>(result.error)
    }

    @Test
    fun `clientCredentials returns token without refresh_token on success`() {
        val result =
            svc.clientCredentials(
                tenantSlug = "acme",
                clientId = "backend-app",
                clientSecret = "secret123",
                scopes = "openid",
            )
        assertIs<OAuthResult.Success<*>>(result)
        val tokenResponse = (result as OAuthResult.Success<*>).value as com.kauth.domain.model.TokenResponse
        assertNotNull(tokenResponse.access_token)
        assertNull(tokenResponse.refresh_token, "M2M tokens must not include a refresh_token")
        assertTrue(auditLog.hasEvent(AuditEventType.TOKEN_ISSUED))
    }

    // =========================================================================
    // clientCredentials — RFC 8707 Resource Indicators
    // =========================================================================

    @Test
    fun `clientCredentials without resource falls back to client_id when audience column is unset`() {
        val result =
            svc.clientCredentials(
                tenantSlug = "acme",
                clientId = "backend-app",
                clientSecret = "secret123",
                scopes = "openid",
            )
        assertIs<OAuthResult.Success<*>>(result)
        assertEquals(listOf("backend-app"), tokens.lastClientCredentialsAudiences)
    }

    @Test
    fun `clientCredentials without resource honors the client audience column when set`() {
        apps.clear()
        apps.add(
            confidentialClient.copy(audience = "static-audience"),
            secretHash = hasher.hash("secret123"),
        )
        val result =
            svc.clientCredentials(
                tenantSlug = "acme",
                clientId = "backend-app",
                clientSecret = "secret123",
                scopes = "openid",
            )
        assertIs<OAuthResult.Success<*>>(result)
        assertEquals(listOf("static-audience"), tokens.lastClientCredentialsAudiences)
    }

    @Test
    fun `clientCredentials with authorized resource sets aud to the resource identifier`() {
        val payment = resourceServers.create(testTenant.id, "payment-api", "Payment API", null)
        resourceServers.setAuthorizedResources(confidentialClient.id, listOf(payment.id!!))

        val result =
            svc.clientCredentials(
                tenantSlug = "acme",
                clientId = "backend-app",
                clientSecret = "secret123",
                scopes = "openid",
                resources = listOf("payment-api"),
            )
        assertIs<OAuthResult.Success<*>>(result)
        assertEquals(listOf("payment-api"), tokens.lastClientCredentialsAudiences)
    }

    @Test
    fun `clientCredentials with two authorized resources passes both as audiences`() {
        val a = resourceServers.create(testTenant.id, "payment-api", "Payment API", null)
        val b = resourceServers.create(testTenant.id, "ledger-api", "Ledger API", null)
        resourceServers.setAuthorizedResources(confidentialClient.id, listOf(a.id!!, b.id!!))

        val result =
            svc.clientCredentials(
                tenantSlug = "acme",
                clientId = "backend-app",
                clientSecret = "secret123",
                scopes = "openid",
                resources = listOf("payment-api", "ledger-api"),
            )
        assertIs<OAuthResult.Success<*>>(result)
        assertEquals(listOf("payment-api", "ledger-api"), tokens.lastClientCredentialsAudiences)
    }

    @Test
    fun `clientCredentials with unknown resource returns InvalidTarget`() {
        val result =
            svc.clientCredentials(
                tenantSlug = "acme",
                clientId = "backend-app",
                clientSecret = "secret123",
                scopes = "openid",
                resources = listOf("does-not-exist"),
            )
        assertIs<OAuthResult.Failure>(result)
        val error = result.error
        assertIs<OAuthError.InvalidTarget>(error)
        assertTrue(error.reason.contains("does-not-exist"))
    }

    @Test
    fun `clientCredentials with unauthorized resource returns InvalidTarget`() {
        resourceServers.create(testTenant.id, "payment-api", "Payment API", null)
        // intentionally not authorizing the client

        val result =
            svc.clientCredentials(
                tenantSlug = "acme",
                clientId = "backend-app",
                clientSecret = "secret123",
                scopes = "openid",
                resources = listOf("payment-api"),
            )
        assertIs<OAuthResult.Failure>(result)
        assertIs<OAuthError.InvalidTarget>(result.error)
    }

    @Test
    fun `clientCredentials with disabled resource returns InvalidTarget`() {
        val payment = resourceServers.create(testTenant.id, "payment-api", "Payment API", null)
        resourceServers.setAuthorizedResources(confidentialClient.id, listOf(payment.id!!))
        resourceServers.setEnabled(testTenant.id, payment.id, false)

        val result =
            svc.clientCredentials(
                tenantSlug = "acme",
                clientId = "backend-app",
                clientSecret = "secret123",
                scopes = "openid",
                resources = listOf("payment-api"),
            )
        assertIs<OAuthResult.Failure>(result)
        assertIs<OAuthError.InvalidTarget>(result.error)
    }

    @Test
    fun `TOKEN_ISSUED audit event records the resolved resource list`() {
        val payment = resourceServers.create(testTenant.id, "payment-api", "Payment API", null)
        resourceServers.setAuthorizedResources(confidentialClient.id, listOf(payment.id!!))

        svc.clientCredentials(
            tenantSlug = "acme",
            clientId = "backend-app",
            clientSecret = "secret123",
            scopes = "openid",
            resources = listOf("payment-api"),
        )

        val event =
            auditLog.events.firstOrNull { it.eventType == AuditEventType.TOKEN_ISSUED }
        assertNotNull(event)
        assertEquals("payment-api", event.details["resources"])
        assertEquals("client_credentials", event.details["grant_type"])
    }

    @Test
    fun `clientCredentials rejects out-of-API scope with InvalidScope (strict)`() {
        val api =
            resourceServerOf(
                identifier = "https://api.example.com",
                scopes = listOf("read:invoices"),
            )
        val seeded = resourceServers.seed(api)
        resourceServers.setAuthorizedResources(confidentialClient.id, listOf(seeded.id!!))

        val result =
            svc.clientCredentials(
                tenantSlug = "acme",
                clientId = "backend-app",
                clientSecret = "secret123",
                scopes = "read:invoices delete:invoices",
                resources = listOf("https://api.example.com"),
            )

        assertIs<OAuthResult.Failure>(result)
        assertIs<OAuthError.InvalidScope>(result.error)
    }

    @Test
    fun `clientCredentials narrows scope per targeted API`() {
        val api =
            resourceServerOf(
                identifier = "https://api.example.com",
                scopes = listOf("read:invoices"),
            )
        val seeded = resourceServers.seed(api)
        resourceServers.setAuthorizedResources(confidentialClient.id, listOf(seeded.id!!))

        val result =
            svc.clientCredentials(
                tenantSlug = "acme",
                clientId = "backend-app",
                clientSecret = "secret123",
                scopes = "read:invoices",
                resources = listOf("https://api.example.com"),
            )

        assertIs<OAuthResult.Success<*>>(result)
        val tokenResponse = (result as OAuthResult.Success<*>).value as com.kauth.domain.model.TokenResponse
        assertEquals("read:invoices", tokenResponse.scope)
    }

    @Test
    fun `clientCredentials without resource param bypasses narrowing even when audience matches a ResourceServer`() {
        val clientWithAudience =
            Application(
                id = ApplicationId(3),
                tenantId = TenantId(1),
                clientId = "m2m-app",
                name = "M2M",
                description = null,
                accessType = AccessType.CONFIDENTIAL,
                enabled = true,
                redirectUris = emptyList(),
                grantTypes = GrantType.defaultsFor(AccessType.CONFIDENTIAL),
                audience = "https://api.example.com",
            )
        apps.add(clientWithAudience, secretHash = hasher.hash("m2m-secret"))

        val api =
            resourceServerOf(
                identifier = "https://api.example.com",
                scopes = listOf("read:invoices"),
            )
        resourceServers.seed(api)

        val result =
            svc.clientCredentials(
                tenantSlug = "acme",
                clientId = "m2m-app",
                clientSecret = "m2m-secret",
                scopes = "openid",
                resources = emptyList(),
            )

        assertIs<OAuthResult.Success<*>>(result)
        val tokenResponse = (result as OAuthResult.Success<*>).value as com.kauth.domain.model.TokenResponse
        assertEquals("openid", tokenResponse.scope)
    }

    @Test
    fun `refreshTokens returns InvalidTarget when resourceServerRepository is null but session has bound resources`() {
        val svcNoRepo =
            OAuthService(
                tenantRepository = tenants,
                userRepository = users,
                applicationRepository = apps,
                sessionRepository = sessions,
                authCodeRepository = authCodes,
                tokenPort = tokens,
                passwordHasher = hasher,
                auditLog = auditLog,
                resourceServerRepository = null,
            )

        sessions.save(
            Session(
                tenantId = TenantId(1),
                userId = UserId(10),
                clientId = publicClient.id,
                accessTokenHash = sha256Hex("access-token"),
                refreshTokenHash = sha256Hex("refresh-token-value"),
                scopes = "openid",
                expiresAt = Instant.now().plusSeconds(3600),
                refreshExpiresAt = Instant.now().plusSeconds(86400),
                resources = listOf("https://api.example.com"),
            ),
        )

        val result =
            svcNoRepo.refreshTokens(
                tenantSlug = "acme",
                refreshToken = "refresh-token-value",
                clientId = "spa-app",
            )

        assertIs<OAuthResult.Failure>(result)
        assertIs<OAuthError.InvalidTarget>(result.error)
    }

    // =========================================================================
    // refreshTokens
    // =========================================================================

    @Test
    fun `refreshTokens returns InvalidGrant for unknown refresh token`() {
        val result =
            svc.refreshTokens(
                tenantSlug = "acme",
                refreshToken = "no-such-token",
                clientId = "spa-app",
            )
        assertIs<OAuthResult.Failure>(result)
        assertIs<OAuthError.InvalidGrant>(result.error)
    }

    @Test
    fun `SESSION_CREATED records the sign-in's methods, and none when the code kept none`() {
        fun exchange(amr: List<String>): AuditEvent {
            auditLog.clear()
            val code =
                (
                    svc.issueAuthorizationCode(
                        tenantSlug = "acme",
                        userId = UserId(10),
                        clientId = "spa-app",
                        redirectUri = "https://app.example.com/callback",
                        scopes = "openid",
                        codeChallenge = pkceChallenge,
                        codeChallengeMethod = "S256",
                        nonce = null,
                        state = null,
                        amr = amr,
                    ) as OAuthResult.Success<AuthorizationCode>
                ).value.code
            svc.exchangeAuthorizationCode(
                tenantSlug = "acme",
                code = code,
                clientId = "spa-app",
                redirectUri = "https://app.example.com/callback",
                codeVerifier = pkceVerifier,
                clientSecret = null,
            )
            return auditLog.events.single { it.eventType == AuditEventType.SESSION_CREATED }
        }

        assertEquals(mapOf("amr" to "pwd otp mfa"), exchange(listOf("pwd", "otp", "mfa")).details)
        assertEquals(emptyMap(), exchange(emptyList()).details)
    }

    @Test
    fun `the sign-in's methods and time survive the exchange and every refresh`() {
        val authTime = Instant.parse("2026-11-24T10:00:00Z")
        val amr = listOf("pwd", "otp", "mfa")
        val code =
            (
                svc.issueAuthorizationCode(
                    tenantSlug = "acme",
                    userId = UserId(10),
                    clientId = "spa-app",
                    redirectUri = "https://app.example.com/callback",
                    scopes = "openid",
                    codeChallenge = pkceChallenge,
                    codeChallengeMethod = "S256",
                    nonce = null,
                    state = null,
                    authTime = authTime,
                    amr = amr,
                ) as OAuthResult.Success<AuthorizationCode>
            ).value.code
        val exchanged =
            svc.exchangeAuthorizationCode(
                tenantSlug = "acme",
                code = code,
                clientId = "spa-app",
                redirectUri = "https://app.example.com/callback",
                codeVerifier = pkceVerifier,
                clientSecret = null,
            ) as OAuthResult.Success<com.kauth.domain.model.TokenResponse>
        assertEquals(amr, tokens.lastAmr)

        var refreshToken = exchanged.value.refresh_token!!
        repeat(2) {
            tokens.reset()
            val refreshed =
                svc.refreshTokens(tenantSlug = "acme", refreshToken = refreshToken, clientId = "spa-app")
                    as OAuthResult.Success<com.kauth.domain.model.TokenResponse>
            assertEquals(amr, tokens.lastAmr, "refresh ${it + 1}")
            assertEquals(authTime, tokens.lastAuthTime, "refresh ${it + 1}")
            refreshToken = refreshed.value.refresh_token!!
        }
    }

    @Test
    fun `refreshTokens rotates token — old session is revoked, new session is created`() {
        // First, establish a session via code exchange
        val issueResult =
            svc.issueAuthorizationCode(
                tenantSlug = "acme",
                userId = UserId(10),
                clientId = "spa-app",
                redirectUri = "https://app.example.com/callback",
                scopes = "openid",
                codeChallenge = pkceChallenge,
                codeChallengeMethod = "S256",
                nonce = null,
                state = null,
            )
        val code = (issueResult as OAuthResult.Success<AuthorizationCode>).value.code
        val exchangeResult =
            svc.exchangeAuthorizationCode(
                tenantSlug = "acme",
                code = code,
                clientId = "spa-app",
                redirectUri = "https://app.example.com/callback",
                codeVerifier = pkceVerifier,
                clientSecret = null,
            )
        val firstRefreshToken =
            (exchangeResult as OAuthResult.Success<*>)
                .value
                .let { it as com.kauth.domain.model.TokenResponse }
                .refresh_token!!

        // Refresh
        val refreshResult =
            svc.refreshTokens(
                tenantSlug = "acme",
                refreshToken = firstRefreshToken,
                clientId = "spa-app",
            )
        assertIs<OAuthResult.Success<*>>(refreshResult)

        // Replaying the old refresh token must now fail (rotation = single-use)
        val replayResult =
            svc.refreshTokens(
                tenantSlug = "acme",
                refreshToken = firstRefreshToken,
                clientId = "spa-app",
            )
        assertIs<OAuthResult.Failure>(replayResult)
        assertIs<OAuthError.InvalidGrant>(replayResult.error)
    }

    @Test
    fun `a refresh for a client that was deleted is refused and ends the session`() {
        val refreshToken = establishSession(publicClient)
        apps.softDelete(publicClient.id)

        val result = svc.refreshTokens(tenantSlug = "acme", refreshToken = refreshToken, clientId = "spa-app")

        assertIs<OAuthError.InvalidGrant>((result as OAuthResult.Failure).error)
        assertTrue(sessions.all().none { it.isActive }, "The deleted client's session must end")
    }

    @Test
    fun `a refresh whose session lost its client to a hard delete is refused`() {
        val refreshToken = establishSession(publicClient)
        sessions.detachClient(publicClient.id)

        val result = svc.refreshTokens(tenantSlug = "acme", refreshToken = refreshToken, clientId = "spa-app")

        assertIs<OAuthError.InvalidGrant>((result as OAuthResult.Failure).error)
        assertTrue(sessions.all().none { it.isActive })
    }

    @Test
    fun `a refresh for a disabled client is refused until the client is enabled again`() {
        val refreshToken = establishSession(publicClient)
        apps.setEnabled(publicClient.id, false)

        val refused = svc.refreshTokens(tenantSlug = "acme", refreshToken = refreshToken, clientId = "spa-app")
        assertIs<OAuthError.InvalidClient>((refused as OAuthResult.Failure).error)

        apps.setEnabled(publicClient.id, true)
        val refreshed = svc.refreshTokens(tenantSlug = "acme", refreshToken = refreshToken, clientId = "spa-app")
        assertIs<OAuthResult.Success<*>>(refreshed)
    }

    @Test
    fun `a refresh token presented to another tenant mints nothing there`() {
        val refreshToken = establishSession(publicClient)
        tenants.add(Tenant(id = TenantId(2), slug = "other", displayName = "Other", issuerUrl = null))
        val sessionsBefore = sessions.all().size

        val result = svc.refreshTokens(tenantSlug = "other", refreshToken = refreshToken, clientId = "spa-app")

        assertIs<OAuthError.InvalidGrant>((result as OAuthResult.Failure).error)
        assertEquals(sessionsBefore, sessions.all().size)
        assertTrue(sessions.all().none { it.tenantId == TenantId(2) })
    }

    @Test
    fun `a code issued before its client was disabled cannot be exchanged`() {
        val code =
            (
                svc.issueAuthorizationCode(
                    tenantSlug = "acme",
                    userId = UserId(10),
                    clientId = "spa-app",
                    redirectUri = "https://app.example.com/callback",
                    scopes = "openid",
                    codeChallenge = pkceChallenge,
                    codeChallengeMethod = "S256",
                    nonce = null,
                    state = null,
                ) as OAuthResult.Success<AuthorizationCode>
            ).value.code
        apps.setEnabled(publicClient.id, false)

        val result =
            svc.exchangeAuthorizationCode(
                tenantSlug = "acme",
                code = code,
                clientId = "spa-app",
                redirectUri = "https://app.example.com/callback",
                codeVerifier = pkceVerifier,
                clientSecret = null,
            )

        assertIs<OAuthError.InvalidClient>((result as OAuthResult.Failure).error)
    }

    @Test
    fun `refreshTokens replay of rotated token revokes all user sessions and audits`() {
        val firstRefreshToken = establishSession(client = publicClient)

        val refreshResult =
            svc.refreshTokens(
                tenantSlug = "acme",
                refreshToken = firstRefreshToken,
                clientId = "spa-app",
            )
        assertIs<OAuthResult.Success<*>>(refreshResult)

        // Attacker replays the rotated token — theft assumption kicks in
        svc.refreshTokens(
            tenantSlug = "acme",
            refreshToken = firstRefreshToken,
            clientId = "spa-app",
        )

        assertTrue(
            sessions.all().filter { it.userId == UserId(10) }.none { it.isActive },
            "Replay of a rotated refresh token must revoke every session for the user",
        )
        assertTrue(
            auditLog.events.any {
                it.eventType == AuditEventType.SESSION_REVOKED &&
                    it.details["reason"] == "refresh_token_replay_detected"
            },
            "Replay must record a refresh_token_replay_detected audit event",
        )
    }

    @Test
    fun `refreshTokens replay after logout does not cascade to other sessions`() {
        val refreshToken = establishSession(client = publicClient)
        val otherSession =
            sessions.save(
                Session(
                    tenantId = TenantId(1),
                    userId = UserId(10),
                    clientId = publicClient.id,
                    accessTokenHash = sha256Hex("other-device-access"),
                    refreshTokenHash = sha256Hex("other-device-refresh"),
                    scopes = "openid",
                    expiresAt = Instant.now().plusSeconds(3600),
                    refreshExpiresAt = Instant.now().plusSeconds(86400),
                ),
            )

        // Logout-style revocation (no rotation reason)
        val loggedOut = sessions.findByRefreshTokenHash(sha256Hex(refreshToken))!!
        sessions.revoke(loggedOut.id!!)

        // A benign client retry after logout must NOT destroy unrelated sessions
        val result =
            svc.refreshTokens(
                tenantSlug = "acme",
                refreshToken = refreshToken,
                clientId = "spa-app",
            )
        assertIs<OAuthResult.Failure>(result)
        assertTrue(
            sessions.findById(otherSession.id!!)!!.isActive,
            "Logout replay must not cascade to the user's other sessions",
        )
    }

    @Test
    fun `refreshTokens requires client_secret for confidential clients`() {
        val refreshToken = establishSession(client = confidentialClient, clientSecret = "secret123")

        // Missing secret → invalid_client
        val noSecret =
            svc.refreshTokens(
                tenantSlug = "acme",
                refreshToken = refreshToken,
                clientId = "backend-app",
            )
        assertIs<OAuthResult.Failure>(noSecret)
        assertIs<OAuthError.InvalidClient>(noSecret.error)

        // Wrong secret → invalid_client
        val wrongSecret =
            svc.refreshTokens(
                tenantSlug = "acme",
                refreshToken = refreshToken,
                clientId = "backend-app",
                clientSecret = "wrong-secret",
            )
        assertIs<OAuthResult.Failure>(wrongSecret)
        assertIs<OAuthError.InvalidClient>(wrongSecret.error)

        // Correct secret → rotation succeeds
        val ok =
            svc.refreshTokens(
                tenantSlug = "acme",
                refreshToken = refreshToken,
                clientId = "backend-app",
                clientSecret = "secret123",
            )
        assertIs<OAuthResult.Success<*>>(ok)
    }

    @Test
    fun `refreshTokens auto-drops cross-API scopes when refresh narrows to a resource subset`() {
        val apiA =
            resourceServerOf(
                identifier = "https://api-a.example.com",
                scopes = listOf("read:a"),
            )
        val apiB =
            resourceServerOf(
                identifier = "https://api-b.example.com",
                scopes = listOf("read:b"),
            )
        val seededA = resourceServers.seed(apiA)
        resourceServers.seed(apiB)
        resourceServers.setAuthorizedResources(publicClient.id, listOf(seededA.id!!))

        sessions.save(
            Session(
                tenantId = TenantId(1),
                userId = UserId(10),
                clientId = publicClient.id,
                accessTokenHash = sha256Hex("at-two-apis"),
                refreshTokenHash = sha256Hex("rt-two-apis"),
                scopes = "read:a read:b",
                expiresAt = Instant.now().plusSeconds(3600),
                refreshExpiresAt = Instant.now().plusSeconds(86400),
                resources = listOf("https://api-a.example.com", "https://api-b.example.com"),
            ),
        )

        val result =
            svc.refreshTokens(
                tenantSlug = "acme",
                refreshToken = "rt-two-apis",
                clientId = "spa-app",
                requestedResources = listOf("https://api-a.example.com"),
            )

        assertIs<OAuthResult.Success<*>>(result)
        val tokenResponse = (result as OAuthResult.Success<*>).value as com.kauth.domain.model.TokenResponse
        assertEquals("read:a", tokenResponse.scope, "Narrowed refresh must drop scopes from the excluded API")
    }

    /** Runs the full code flow for [client] and returns the issued refresh token. */
    private fun establishSession(
        client: Application,
        clientSecret: String? = null,
    ): String {
        val issueResult =
            svc.issueAuthorizationCode(
                tenantSlug = "acme",
                userId = UserId(10),
                clientId = client.clientId,
                redirectUri = client.redirectUris.first(),
                scopes = "openid",
                codeChallenge = pkceChallenge,
                codeChallengeMethod = "S256",
                nonce = null,
                state = null,
            )
        val code = (issueResult as OAuthResult.Success<AuthorizationCode>).value.code
        val exchangeResult =
            svc.exchangeAuthorizationCode(
                tenantSlug = "acme",
                code = code,
                clientId = client.clientId,
                redirectUri = client.redirectUris.first(),
                codeVerifier = pkceVerifier,
                clientSecret = clientSecret,
            )
        return (exchangeResult as OAuthResult.Success<*>)
            .value
            .let { it as com.kauth.domain.model.TokenResponse }
            .refresh_token!!
    }

    // =========================================================================
    // introspectToken
    // =========================================================================

    @Test
    fun `introspectToken returns Inactive for unknown token`() {
        val result = introspectAsBackend("unknown-token")
        assertIs<IntrospectionResult.Inactive>(result)
    }

    @Test
    fun `introspectToken returns Unauthorized without client credentials`() {
        val result =
            svc.introspectToken(
                tenantSlug = "acme",
                token = "any-token",
                clientId = null,
                clientSecret = null,
            )
        assertIs<IntrospectionResult.Unauthorized>(result)
    }

    @Test
    fun `introspectToken returns Unauthorized for wrong client secret`() {
        val result =
            svc.introspectToken(
                tenantSlug = "acme",
                token = "any-token",
                clientId = "backend-app",
                clientSecret = "wrong-secret",
            )
        assertIs<IntrospectionResult.Unauthorized>(result)
    }

    @Test
    fun `introspectToken returns Unauthorized for public client credentials`() {
        // RFC 7662: only clients able to hold a secret may introspect
        val result =
            svc.introspectToken(
                tenantSlug = "acme",
                token = "any-token",
                clientId = "spa-app",
                clientSecret = "irrelevant",
            )
        assertIs<IntrospectionResult.Unauthorized>(result)
    }

    private fun introspectAsBackend(token: String) =
        svc.introspectToken(
            tenantSlug = "acme",
            token = token,
            clientId = "backend-app",
            clientSecret = "secret123",
        )

    @Test
    fun `introspectToken returns Inactive when session exists but token cannot be decoded`() {
        // Create a session with a known access token hash
        val accessToken = "valid-access-token"
        sessions.save(
            Session(
                tenantId = TenantId(1),
                userId = UserId(10),
                clientId = publicClient.id,
                accessTokenHash = sha256Hex(accessToken),
                refreshTokenHash = null,
                scopes = "openid",
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )
        // FakeTokenPort.decodeAccessToken returns null by default
        tokens.claimsToReturn = null

        val result = introspectAsBackend(accessToken)
        assertIs<IntrospectionResult.Inactive>(result)
    }

    @Test
    fun `introspectToken returns Active with claims when session and token are valid`() {
        val accessToken = "valid-access-token"
        sessions.save(
            Session(
                tenantId = TenantId(1),
                userId = UserId(10),
                clientId = publicClient.id,
                accessTokenHash = sha256Hex(accessToken),
                refreshTokenHash = null,
                scopes = "openid profile",
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )
        val expiresAt = Instant.now().plusSeconds(3600).epochSecond
        tokens.claimsToReturn =
            AccessTokenClaims(
                sub = "10",
                iss = "https://acme.example.com",
                aud = listOf("spa-app"),
                tenantId = TenantId(1),
                username = "alice",
                email = "alice@example.com",
                scopes = listOf("openid", "profile"),
                issuedAt = Instant.now().epochSecond,
                expiresAt = expiresAt,
            )

        val result = introspectAsBackend(accessToken)
        assertIs<IntrospectionResult.Active>(result)
        assertEquals("10", result.sub)
        assertEquals("alice", result.username)
        assertEquals("alice@example.com", result.email)
        assertEquals(listOf("openid", "profile"), result.scopes)
        assertEquals(expiresAt, result.expiresAt)
    }

    @Test
    fun `introspectToken Active result carries aud from claims`() {
        val accessToken = "valid-access-token-multi-aud"
        sessions.save(
            Session(
                tenantId = TenantId(1),
                userId = UserId(10),
                clientId = publicClient.id,
                accessTokenHash = sha256Hex(accessToken),
                refreshTokenHash = null,
                scopes = "openid profile",
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )
        tokens.claimsToReturn =
            AccessTokenClaims(
                sub = "10",
                iss = "https://acme.example.com",
                aud = listOf("res1", "res2"),
                tenantId = TenantId(1),
                username = "alice",
                email = "alice@example.com",
                scopes = listOf("openid", "profile"),
                issuedAt = Instant.now().epochSecond,
                expiresAt = Instant.now().plusSeconds(3600).epochSecond,
            )

        val result = introspectAsBackend(accessToken)
        assertIs<IntrospectionResult.Active>(result)
        assertEquals(listOf("res1", "res2"), result.aud)
    }

    // =========================================================================
    // revokeToken
    // =========================================================================

    @Test
    fun `revokeToken - unknown token is a no-op after successful client auth`() {
        val ok = svc.revokeToken("acme", "nonexistent-token", "backend-app", "secret123")
        assertTrue(ok, "Per RFC 7009 unknown tokens still return success")
    }

    @Test
    fun `revokeToken - fails client authentication without credentials`() {
        val accessToken = "access-not-revocable"
        val session =
            sessions.save(
                Session(
                    tenantId = TenantId(1),
                    userId = UserId(10),
                    clientId = publicClient.id,
                    accessTokenHash = sha256Hex(accessToken),
                    refreshTokenHash = null,
                    scopes = "openid",
                    expiresAt = Instant.now().plusSeconds(3600),
                ),
            )

        val ok = svc.revokeToken("acme", accessToken, null, null)

        assertEquals(false, ok, "Missing credentials must fail RFC 7009 client auth")
        assertNull(sessions.findById(session.id!!)?.revokedAt, "Session must not be revoked")
    }

    @Test
    fun `revokeToken - revokes session by access token`() {
        val accessToken = "access-to-revoke"
        val session =
            sessions.save(
                Session(
                    tenantId = TenantId(1),
                    userId = UserId(10),
                    clientId = publicClient.id,
                    accessTokenHash = sha256Hex(accessToken),
                    refreshTokenHash = null,
                    scopes = "openid",
                    expiresAt = Instant.now().plusSeconds(3600),
                ),
            )

        svc.revokeToken("acme", accessToken, "backend-app", "secret123")

        val revoked = sessions.findById(session.id!!)
        assertNotNull(revoked)
        assertNotNull(revoked.revokedAt, "Session should be revoked")
        assertTrue(auditLog.hasEvent(AuditEventType.TOKEN_REVOKED))
    }

    @Test
    fun `revokeToken - revokes session by refresh token`() {
        val refreshToken = "refresh-to-revoke"
        val session =
            sessions.save(
                Session(
                    tenantId = TenantId(1),
                    userId = UserId(10),
                    clientId = publicClient.id,
                    accessTokenHash = sha256Hex("some-access"),
                    refreshTokenHash = sha256Hex(refreshToken),
                    scopes = "openid",
                    expiresAt = Instant.now().plusSeconds(3600),
                    refreshExpiresAt = Instant.now().plusSeconds(86400),
                ),
            )

        svc.revokeToken("acme", refreshToken, "backend-app", "secret123")

        val revoked = sessions.findById(session.id!!)
        assertNotNull(revoked)
        assertNotNull(revoked.revokedAt, "Session should be revoked via refresh token")
    }

    // =========================================================================
    // getUserInfo
    // =========================================================================

    @Test
    fun `getUserInfo returns the user's subject as sub`() {
        val stored = users.findById(UserId(10), TenantId(1))!!
        users.add(stored.copy(subject = "c0ffee00-0000-4000-8000-000000000010"))
        sessions.save(
            Session(
                tenantId = TenantId(1),
                userId = UserId(10),
                clientId = publicClient.id,
                accessTokenHash = sha256Hex("at-userinfo-subject"),
                refreshTokenHash = null,
                scopes = "openid",
                expiresAt = Instant.now().plusSeconds(3600),
                refreshExpiresAt = null,
            ),
        )

        assertEquals("c0ffee00-0000-4000-8000-000000000010", svc.getUserInfo("at-userinfo-subject")?.sub)
    }

    @Test
    fun `getUserInfo carries the name parts only when the user has them`() {
        val stored = users.findById(UserId(10), TenantId(1))!!
        users.add(stored.copy(givenName = "Ada", familyName = "Lovelace"))
        sessions.save(
            Session(
                tenantId = TenantId(1),
                userId = UserId(10),
                clientId = publicClient.id,
                accessTokenHash = sha256Hex("at-userinfo-names"),
                refreshTokenHash = null,
                scopes = "openid",
                expiresAt = Instant.now().plusSeconds(3600),
                refreshExpiresAt = null,
            ),
        )

        val named = svc.getUserInfo("at-userinfo-names")!!
        assertEquals("Ada", named.givenName)
        assertEquals("Lovelace", named.familyName)

        users.add(stored.copy(givenName = null, familyName = null))
        assertNull(svc.getUserInfo("at-userinfo-names")!!.givenName)
    }

    @Test
    fun `getUserInfo - returns null for unknown token`() {
        assertNull(svc.getUserInfo("unknown-token"))
    }

    @Test
    fun `getUserInfo - returns null for M2M session (no userId)`() {
        val accessToken = "m2m-access"
        sessions.save(
            Session(
                tenantId = TenantId(1),
                userId = null,
                clientId = confidentialClient.id,
                accessTokenHash = sha256Hex(accessToken),
                refreshTokenHash = null,
                scopes = "openid",
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )

        assertNull(svc.getUserInfo(accessToken))
    }

    @Test
    fun `getUserInfo - returns null for disabled user`() {
        val disabledUser = testUser.copy(id = UserId(20), username = "bob", email = "bob@example.com", enabled = false)
        users.add(disabledUser)
        val accessToken = "disabled-user-access"
        sessions.save(
            Session(
                tenantId = TenantId(1),
                userId = UserId(20),
                clientId = publicClient.id,
                accessTokenHash = sha256Hex(accessToken),
                refreshTokenHash = null,
                scopes = "openid",
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )

        assertNull(svc.getUserInfo(accessToken))
    }

    @Test
    fun `getUserInfo - returns user claims for valid token`() {
        val accessToken = "valid-userinfo-token"
        sessions.save(
            Session(
                tenantId = TenantId(1),
                userId = UserId(10),
                clientId = publicClient.id,
                accessTokenHash = sha256Hex(accessToken),
                refreshTokenHash = null,
                scopes = "openid profile",
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )

        val info = svc.getUserInfo(accessToken)
        assertNotNull(info)
        assertEquals("10", info.sub)
        assertEquals("alice", info.username)
        assertEquals("alice@example.com", info.email)
        assertTrue(info.emailVerified.not(), "testUser has emailVerified=false by default")
        assertEquals("Alice", info.name)
    }

    // =========================================================================
    // endSession
    // =========================================================================

    @Test
    fun `endSession - unknown token is a no-op`() {
        svc.endSession(accessToken = "no-such-token")
        // No exception
    }

    @Test
    fun `endSession - revokes single session`() {
        val accessToken = "session-to-end"
        val session =
            sessions.save(
                Session(
                    tenantId = TenantId(1),
                    userId = UserId(10),
                    clientId = publicClient.id,
                    accessTokenHash = sha256Hex(accessToken),
                    refreshTokenHash = null,
                    scopes = "openid",
                    expiresAt = Instant.now().plusSeconds(3600),
                ),
            )
        // Create a second session that should NOT be revoked
        sessions.save(
            Session(
                tenantId = TenantId(1),
                userId = UserId(10),
                clientId = publicClient.id,
                accessTokenHash = sha256Hex("other-access"),
                refreshTokenHash = null,
                scopes = "openid",
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )

        svc.endSession(accessToken = accessToken)

        assertNotNull(sessions.findById(session.id!!)?.revokedAt, "Target session should be revoked")
        assertEquals(1, sessions.findActiveByUser(TenantId(1), UserId(10)).size, "Other session should remain active")
        assertTrue(auditLog.hasEvent(AuditEventType.SESSION_REVOKED))
    }

    @Test
    fun `endSession - revokeAll revokes all user sessions`() {
        val accessToken = "session-global-logout"
        sessions.save(
            Session(
                tenantId = TenantId(1),
                userId = UserId(10),
                clientId = publicClient.id,
                accessTokenHash = sha256Hex(accessToken),
                refreshTokenHash = null,
                scopes = "openid",
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )
        sessions.save(
            Session(
                tenantId = TenantId(1),
                userId = UserId(10),
                clientId = publicClient.id,
                accessTokenHash = sha256Hex("other-access-2"),
                refreshTokenHash = null,
                scopes = "openid",
                expiresAt = Instant.now().plusSeconds(3600),
            ),
        )

        svc.endSession(accessToken = accessToken, revokeAll = true)

        assertEquals(
            0,
            sessions.findActiveByUser(TenantId(1), UserId(10)).size,
            "All sessions should be revoked for global logout",
        )
    }

    // =========================================================================
    // getJwks
    // =========================================================================

    @Test
    fun `getJwks - delegates to tokenPort and returns empty by default`() {
        val jwks = svc.getJwks(tenantId = TenantId(1))
        assertTrue(jwks.isEmpty())
    }

    @Test
    fun `getJwks - returns configured JWKS from tokenPort`() {
        tokens.jwksToReturn = listOf(mapOf("kty" to "RSA", "kid" to "key-1", "use" to "sig"))
        val jwks = svc.getJwks(tenantId = TenantId(1))
        assertEquals(1, jwks.size)
        assertEquals("RSA", jwks[0]["kty"])
        assertEquals("key-1", jwks[0]["kid"])
    }

    // =========================================================================
    // narrowScopes
    // =========================================================================

    @Test
    fun `narrowScopes accepts all requested when API declares them`() {
        val api = resourceServerOf(scopes = listOf("read:invoices", "write:invoices"))
        val result = svc.narrowScopes(listOf("read:invoices"), listOf(api), grantingAll(api))
        assertEquals(
            OAuthService.ScopeNarrowing.Ok(listOf("read:invoices")),
            result,
        )
    }

    @Test
    fun `narrowScopes rejects requested scope not declared by any targeted API (strict mode)`() {
        val api = resourceServerOf(scopes = listOf("read:invoices"))
        val result = svc.narrowScopes(listOf("read:invoices", "delete:invoices"), listOf(api), grantingAll(api))
        assertEquals(
            OAuthService.ScopeNarrowing.InvalidScope(listOf("delete:invoices")),
            result,
        )
    }

    @Test
    fun `narrowScopes treats empty API scopes as no narrowing — returns requested as-is`() {
        val api = resourceServerOf(scopes = emptyList())
        val result = svc.narrowScopes(listOf("anything:goes"), listOf(api), grantingAll(api))
        assertEquals(
            OAuthService.ScopeNarrowing.Ok(listOf("anything:goes")),
            result,
        )
    }

    @Test
    fun `narrowScopes unions scopes across multiple targeted APIs`() {
        val a = resourceServerOf(identifier = "https://a", scopes = listOf("read:a"))
        val b = resourceServerOf(identifier = "https://b", scopes = listOf("read:b"))
        val result = svc.narrowScopes(listOf("read:a", "read:b"), listOf(a, b), grantingAll(a, b))
        assertEquals(
            OAuthService.ScopeNarrowing.Ok(listOf("read:a", "read:b")),
            result,
        )
    }

    // ---- the client axis: what this client was granted, not merely what the API offers ----

    @Test
    fun `narrowScopes rejects a scope the API declares but this client was not granted`() {
        val api = resourceServerOf(scopes = listOf("ingest:write", "keys:read", "handoff:admin"))
        // Client created for ingest only — the exact shape measured on a live integration.
        val granted = mapOf(api.id!! to setOf("ingest:write"))
        assertEquals(
            OAuthService.ScopeNarrowing.InvalidScope(listOf("keys:read")),
            svc.narrowScopes(listOf("ingest:write", "keys:read"), listOf(api), granted),
        )
    }

    @Test
    fun `narrowScopes accepts the scopes this client was granted`() {
        val api = resourceServerOf(scopes = listOf("ingest:write", "keys:read"))
        assertEquals(
            OAuthService.ScopeNarrowing.Ok(listOf("ingest:write")),
            svc.narrowScopes(listOf("ingest:write"), listOf(api), mapOf(api.id!! to setOf("ingest:write"))),
        )
    }

    @Test
    fun `narrowScopes treats an absent client grant as nothing, never as everything`() {
        val api = resourceServerOf(scopes = listOf("ingest:write"))
        // No entry at all. Reading this as unrestricted is precisely the pre-v1.25.0 bug.
        assertEquals(
            OAuthService.ScopeNarrowing.InvalidScope(listOf("ingest:write")),
            svc.narrowScopes(listOf("ingest:write"), listOf(api), emptyMap()),
        )
    }

    @Test
    fun `narrowScopes treats an empty client grant as nothing`() {
        val api = resourceServerOf(scopes = listOf("ingest:write"))
        assertEquals(
            OAuthService.ScopeNarrowing.InvalidScope(listOf("ingest:write")),
            svc.narrowScopes(listOf("ingest:write"), listOf(api), mapOf(api.id!! to emptySet())),
        )
    }

    @Test
    fun `narrowScopes intersects per resource — a grant on one does not leak into another`() {
        val a = resourceServerOf(identifier = "https://a", scopes = listOf("read:a", "write:a"))
        val b = resourceServerOf(identifier = "https://b", scopes = listOf("read:b"))
        val granted = mapOf(a.id!! to setOf("write:a"), b.id!! to setOf("read:b"))
        assertEquals(
            OAuthService.ScopeNarrowing.InvalidScope(listOf("read:a")),
            svc.narrowScopes(listOf("read:a", "read:b"), listOf(a, b), granted),
        )
    }

    @Test
    fun `narrowScopes cannot grant a scope the API stopped declaring`() {
        // The operator removed keys:read from the API; the client's old grant row survives.
        val api = resourceServerOf(scopes = listOf("ingest:write"))
        val granted = mapOf(api.id!! to setOf("ingest:write", "keys:read"))
        assertEquals(
            OAuthService.ScopeNarrowing.InvalidScope(listOf("keys:read")),
            svc.narrowScopes(listOf("keys:read"), listOf(api), granted),
        )
    }

    // -------------------------------------------------------------------------
    // PKCE helper — mirrors OAuthService.verifyPkce
    // -------------------------------------------------------------------------

    private fun sha256Base64Url(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    // -------------------------------------------------------------------------
    // Resource server fixture builder
    // -------------------------------------------------------------------------

    private var nextResourceServerId = 100

    /** Mirrors the V67 backfill: the client is granted every scope each resource declares. */
    private fun grantingAll(vararg servers: ResourceServer): Map<ResourceServerId, Set<String>> =
        servers.associate { it.id!! to it.scopes.toSet() }

    private fun resourceServerOf(
        identifier: String = "https://api",
        name: String = "Test API",
        description: String? = null,
        enabled: Boolean = true,
        scopes: List<String> = emptyList(),
        id: ResourceServerId = ResourceServerId(nextResourceServerId++),
    ): ResourceServer =
        ResourceServer(
            id = id,
            tenantId = TenantId(1),
            identifier = identifier,
            name = name,
            description = description,
            enabled = enabled,
            scopes = scopes,
        )

    @Test
    fun `a code for openid and a scoped API exchanges, keeping both`() {
        resourceServers.seedAuthorized(
            resourceServerOf(identifier = "https://api-p.example.com", scopes = listOf("read:p")),
            publicClient.id,
            TenantId(1),
        )
        val issue =
            svc.issueAuthorizationCode(
                tenantSlug = "acme",
                userId = UserId(10),
                clientId = "spa-app",
                redirectUri = "https://app.example.com/callback",
                scopes = "openid profile email read:p",
                codeChallenge = pkceChallenge,
                codeChallengeMethod = "S256",
                nonce = null,
                state = null,
                resources = listOf("https://api-p.example.com"),
            )
        val code = (issue as OAuthResult.Success<AuthorizationCode>).value.code

        val result =
            svc.exchangeAuthorizationCode(
                tenantSlug = "acme",
                code = code,
                clientId = "spa-app",
                redirectUri = "https://app.example.com/callback",
                codeVerifier = pkceVerifier,
                clientSecret = null,
            )

        assertIs<OAuthResult.Success<*>>(result)
        val tokenResponse = result.value as com.kauth.domain.model.TokenResponse
        assertEquals("openid profile email read:p", tokenResponse.scope)
    }

    @Test
    fun `narrowScopes passes the OIDC identity scopes and still rejects an undeclared API scope`() {
        val api = resourceServerOf(scopes = listOf("read:invoices"))

        val ok = svc.narrowScopes(listOf("openid", "email", "read:invoices"), listOf(api), grantingAll(api))
        val rejected = svc.narrowScopes(listOf("openid", "delete:invoices"), listOf(api), grantingAll(api))

        assertEquals(OAuthService.ScopeNarrowing.Ok(listOf("openid", "email", "read:invoices")), ok)
        assertEquals(OAuthService.ScopeNarrowing.InvalidScope(listOf("delete:invoices")), rejected)
    }

    @Test
    fun `a refresh narrowed to one API keeps openid`() {
        val apiA = resourceServerOf(identifier = "https://api-a.example.com", scopes = listOf("read:a"))
        val apiB = resourceServerOf(identifier = "https://api-b.example.com", scopes = listOf("read:b"))
        val seededA = resourceServers.seed(apiA)
        resourceServers.seed(apiB)
        resourceServers.setAuthorizedResources(publicClient.id, listOf(seededA.id!!))
        sessions.save(
            Session(
                tenantId = TenantId(1),
                userId = UserId(10),
                clientId = publicClient.id,
                accessTokenHash = sha256Hex("at-oidc-two-apis"),
                refreshTokenHash = sha256Hex("rt-oidc-two-apis"),
                scopes = "openid read:a read:b",
                expiresAt = Instant.now().plusSeconds(3600),
                refreshExpiresAt = Instant.now().plusSeconds(86400),
                resources = listOf("https://api-a.example.com", "https://api-b.example.com"),
            ),
        )

        val result =
            svc.refreshTokens(
                tenantSlug = "acme",
                refreshToken = "rt-oidc-two-apis",
                clientId = "spa-app",
                requestedResources = listOf("https://api-a.example.com"),
            )

        assertIs<OAuthResult.Success<*>>(result)
        assertEquals("openid read:a", (result.value as com.kauth.domain.model.TokenResponse).scope)
    }
}
