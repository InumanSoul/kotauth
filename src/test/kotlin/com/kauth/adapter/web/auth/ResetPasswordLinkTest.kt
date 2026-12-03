package com.kauth.adapter.web.auth

import com.kauth.domain.model.PasswordResetToken
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.service.AuthService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.IdentifierCollisionCheck
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.ResetLinkState
import com.kauth.domain.service.UserIdentifierResolver
import com.kauth.domain.util.sha256Hex
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuthorizationCodeRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeEmailVerificationTokenRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakePasswordResetTokenRepository
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTokenPort
import com.kauth.fakes.FakeUserRepository
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.EnglishOnlyTranslation
import com.kauth.infrastructure.InMemoryRateLimiter
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.mockk.mockk
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A reset link that can't be used says so when it is opened, before a new password is typed. */
class ResetPasswordLinkTest {
    private val tenants = FakeTenantRepository()
    private val users = FakeUserRepository()
    private val hasher = FakePasswordHasher()
    private val auditLog = FakeAuditLogPort()
    private val resetTokens = FakePasswordResetTokenRepository()
    private val limiter = InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60)
    private val tenantId = TenantId(1)
    private val userId = UserId(10)

    private val credentialFlow =
        CredentialFlowService(
            userRepository = users,
            tenantRepository = tenants,
            sessionRepository = FakeSessionRepository(),
            passwordHasher = hasher,
            auditLog = auditLog,
            evTokenRepo = FakeEmailVerificationTokenRepository(),
            prTokenRepo = resetTokens,
            emailPort = FakeEmailPort(),
        )

    private fun seedToken(
        raw: String,
        expiresAt: Instant = Instant.now().plusSeconds(3600),
        usedAt: Instant? = null,
    ) = resetTokens.create(
        PasswordResetToken(
            userId = userId,
            tenantId = tenantId,
            tokenHash = sha256Hex(raw),
            expiresAt = expiresAt,
            usedAt = usedAt,
        ),
    )

    private fun ApplicationTestBuilder.installApp() {
        tenants.add(
            Tenant(id = tenantId, slug = "acme", displayName = "Acme", issuerUrl = null, theme = TenantTheme.DEFAULT),
        )
        users.add(
            User(
                id = userId,
                tenantId = tenantId,
                username = "alice",
                email = "alice@acme.com",
                fullName = "Alice",
                passwordHash = hasher.hash("old-password"),
            ),
        )
        application {
            install(ContentNegotiation) { json() }
            routing {
                authRoutes(
                    authService =
                        AuthService(
                            userRepository = users,
                            tenantRepository = tenants,
                            passwordHasher = hasher,
                            auditLog = auditLog,
                            identifierResolver = UserIdentifierResolver(users),
                            collisionCheck = IdentifierCollisionCheck(users),
                        ),
                    oauthService =
                        OAuthService(
                            tenantRepository = tenants,
                            userRepository = users,
                            applicationRepository = FakeApplicationRepository(),
                            sessionRepository = FakeSessionRepository(),
                            authCodeRepository = FakeAuthorizationCodeRepository(),
                            tokenPort = FakeTokenPort(),
                            passwordHasher = hasher,
                            auditLog = auditLog,
                        ),
                    tenantRepository = tenants,
                    loginRateLimiter = limiter,
                    registerRateLimiter = limiter,
                    tokenRateLimiter = limiter,
                    credentialFlowService = credentialFlow,
                    mfaService = mockk<MfaService>(relaxed = true),
                    encryptionService = EncryptionService("test-secret-key"),
                    translationPort = EnglishOnlyTranslation(),
                )
            }
        }
    }

    @Test
    fun `a usable link shows the new-password form and is not spent by opening it`() =
        testApplication {
            installApp()
            seedToken("good")

            val response = client.get("/t/acme/reset-password?token=good")

            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue(response.bodyAsText().contains("name=\"new_password\""))
            assertNull(resetTokens.all().single().usedAt)
            assertEquals(ResetLinkState.USABLE, credentialFlow.checkPasswordResetLink("good"))
        }

    @Test
    fun `an expired link says so up front and offers a new one, with no password form`() =
        testApplication {
            installApp()
            seedToken("old", expiresAt = Instant.now().minusSeconds(60))

            val response = client.get("/t/acme/reset-password?token=old")
            val body = response.bodyAsText()

            assertEquals(HttpStatusCode.Gone, response.status)
            assertTrue(body.contains("This link has expired"))
            assertTrue(body.contains("href=\"/t/acme/forgot-password\""))
            assertFalse(body.contains("name=\"new_password\""))
        }

    @Test
    fun `a used link says it was used`() =
        testApplication {
            installApp()
            seedToken("spent", usedAt = Instant.now().minusSeconds(10))

            val response = client.get("/t/acme/reset-password?token=spent")

            assertEquals(HttpStatusCode.Gone, response.status)
            assertTrue(response.bodyAsText().contains("already been used"))
        }

    @Test
    fun `an unknown link is not valid`() =
        testApplication {
            installApp()

            val response = client.get("/t/acme/reset-password?token=nonsense")

            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertTrue(response.bodyAsText().contains("isn't valid"))
            assertFalse(response.bodyAsText().contains("name=\"new_password\""))
        }

    @Test
    fun `a link that expires while the form is open gets the same page on submit, and changes nothing`() =
        testApplication {
            installApp()
            seedToken("late", expiresAt = Instant.now().minusSeconds(1))

            val response =
                client.submitForm(
                    url = "/t/acme/reset-password",
                    formParameters =
                        Parameters.build {
                            append("token", "late")
                            append("new_password", "N3w-Passw0rd!")
                            append("confirm_password", "N3w-Passw0rd!")
                        },
                )

            assertEquals(HttpStatusCode.Gone, response.status)
            assertTrue(response.bodyAsText().contains("This link has expired"))
            assertTrue(hasher.verify("old-password", users.findById(userId, tenantId)!!.passwordHash))
        }
}
