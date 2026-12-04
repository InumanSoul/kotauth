package com.kauth.domain.service

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuthorizationCode
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TokenResponse
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuthorizationCodeRepository
import com.kauth.fakes.FakeConsentRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTokenPort
import com.kauth.fakes.FakeUserRepository
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * A user's last sign-in is written when the sign-in hands out its session, which for every
 * interactive method is the authorization code (or the consent screen it stops at). The steps
 * before that — a password checked while a second factor is still owed — and token refreshes
 * leave it alone.
 */
class OAuthServiceLastSignInTest {
    private val tenants = FakeTenantRepository()
    private val users = FakeUserRepository()
    private val apps = FakeApplicationRepository()
    private val authCodes = FakeAuthorizationCodeRepository()
    private val sessions = FakeSessionRepository()
    private val auditLog = FakeAuditLogPort()
    private val consents = FakeConsentRepository()

    private val svc =
        OAuthService(
            tenantRepository = tenants,
            userRepository = users,
            applicationRepository = apps,
            sessionRepository = sessions,
            authCodeRepository = authCodes,
            tokenPort = FakeTokenPort(),
            passwordHasher = FakePasswordHasher(),
            auditLog = auditLog,
            resourceServerRepository = com.kauth.fakes.FakeResourceServerRepository(),
            consentService = ConsentService(consents, apps, sessions, users, auditLog),
        )

    private val tenant = Tenant(id = TenantId(1), slug = "acme", displayName = "Acme", issuerUrl = null)
    private val userId = UserId(10)

    private val client =
        Application(
            id = ApplicationId(2),
            tenantId = tenant.id,
            clientId = "backend-app",
            name = "Backend",
            description = null,
            accessType = AccessType.CONFIDENTIAL,
            enabled = true,
            redirectUris = listOf("https://backend.example.com/callback"),
            grantTypes = GrantType.defaultsFor(AccessType.CONFIDENTIAL),
        )

    @BeforeTest
    fun setup() {
        tenants.add(tenant)
        users.add(
            User(
                id = userId,
                tenantId = tenant.id,
                username = "alice",
                email = "alice@example.com",
                fullName = "Alice",
                passwordHash = "hashed:pw",
            ),
        )
        apps.add(client, secretHash = FakePasswordHasher().hash("secret"))
    }

    private fun issue(
        authTime: Instant = Instant.now(),
        redirectUri: String = "https://backend.example.com/callback",
    ): OAuthResult<AuthorizationCode> =
        svc.issueAuthorizationCode(
            tenantSlug = "acme",
            userId = userId,
            clientId = "backend-app",
            redirectUri = redirectUri,
            scopes = "openid",
            codeChallenge = null,
            codeChallengeMethod = null,
            nonce = null,
            state = null,
            authTime = authTime,
        )

    private fun lastLoginAt(): Instant? = users.findById(userId, tenant.id)!!.lastLoginAt

    @Test
    fun `issuing the code records the sign-in at its auth time`() {
        val signedInAt = Instant.now().truncatedTo(ChronoUnit.SECONDS)

        assertIs<OAuthResult.Success<AuthorizationCode>>(issue(signedInAt))

        assertEquals(signedInAt, lastLoginAt())
    }

    @Test
    fun `a refused request records nothing`() {
        assertIs<OAuthResult.Failure>(issue(redirectUri = "https://evil.example.com/callback"))

        assertNull(lastLoginAt())
    }

    @Test
    fun `a sign-in that stops at the consent screen has started its session, so it is recorded`() {
        apps.add(client.copy(consentRequired = true), secretHash = FakePasswordHasher().hash("secret"))
        val signedInAt = Instant.now().truncatedTo(ChronoUnit.SECONDS)

        val result = issue(signedInAt)

        assertIs<OAuthError.ConsentRequired>((result as OAuthResult.Failure).error)
        assertEquals(signedInAt, lastLoginAt())
    }

    @Test
    fun `reusing an earlier session never moves the last sign-in back`() {
        val latest = Instant.now().truncatedTo(ChronoUnit.SECONDS)
        issue(latest)

        issue(latest.minusSeconds(3600))

        assertEquals(latest, lastLoginAt())
    }

    @Test
    fun `refreshing tokens is not a sign-in`() {
        val signedInAt = Instant.now().minusSeconds(600).truncatedTo(ChronoUnit.SECONDS)
        val code = (issue(signedInAt) as OAuthResult.Success).value.code
        val tokens =
            (
                svc.exchangeAuthorizationCode(
                    "acme",
                    code,
                    "backend-app",
                    "https://backend.example.com/callback",
                    codeVerifier = null,
                    clientSecret = "secret",
                ) as OAuthResult.Success<TokenResponse>
            ).value

        assertIs<OAuthResult.Success<TokenResponse>>(
            svc.refreshTokens("acme", tokens.refresh_token!!, "backend-app", clientSecret = "secret"),
        )

        assertEquals(signedInAt, lastLoginAt())
    }

    @Test
    fun `a failed write is logged and the sign-in still gets its code`() {
        users.failRecordLogin = true

        assertIs<OAuthResult.Success<AuthorizationCode>>(issue())

        assertNull(lastLoginAt())
    }
}
