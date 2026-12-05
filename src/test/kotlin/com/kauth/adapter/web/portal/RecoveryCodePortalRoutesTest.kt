package com.kauth.adapter.web.portal

import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.MfaEnrollment
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebAuthnCredential
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.WebAuthnService
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeMfaRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakeRelyingPartyAdapter
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebAuthnChallengeRepository
import com.kauth.fakes.FakeWebAuthnCredentialRepository
import com.kauth.infrastructure.InMemoryRateLimiter
import com.kauth.infrastructure.TotpUtil
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.response.respond
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.sessions.SessionTransportTransformerMessageAuthentication
import io.ktor.server.sessions.Sessions
import io.ktor.server.sessions.cookie
import io.ktor.server.sessions.sessions
import io.ktor.server.sessions.set
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.util.Base64
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** New recovery codes from the account portal, only after a fresh check with the user's own factor. */
class RecoveryCodePortalRoutesTest {
    private val tenants = FakeTenantRepository()
    private val users = FakeUserRepository()
    private val mfaRepo = FakeMfaRepository()
    private val passkeys = FakeWebAuthnCredentialRepository()
    private val challenges = FakeWebAuthnChallengeRepository()
    private val relyingParty = FakeRelyingPartyAdapter()
    private val auditLog = FakeAuditLogPort()
    private val hasher = FakePasswordHasher()

    private val tenant =
        Tenant(
            id = TenantId(1),
            slug = "acme",
            displayName = "Acme",
            issuerUrl = null,
            theme = TenantTheme.DEFAULT,
            passkeysEnabled = true,
        )
    private val alice = UserId(10)

    private val mfaService =
        MfaService(mfaRepo, users, tenants, hasher, auditLog, passkeys = passkeys)

    @BeforeTest
    fun reset() {
        tenants.clear()
        users.clear()
        mfaRepo.clear()
        passkeys.clear()
        challenges.clear()
        auditLog.clear()
        tenants.add(tenant)
        users.add(
            User(
                id = alice,
                tenantId = tenant.id,
                username = "alice",
                email = "alice@acme.dev",
                fullName = "Alice",
                passwordHash = hasher.hash("secret"),
            ),
        )
    }

    private fun ApplicationTestBuilder.setUp(mfaLimiter: InMemoryRateLimiter = InMemoryRateLimiter(1000, 60)) {
        application { installTestApp(mfaLimiter) }
    }

    private fun Application.installTestApp(mfaLimiter: InMemoryRateLimiter) {
        install(ContentNegotiation) { json() }
        install(io.ktor.server.plugins.forwardedheaders.XForwardedHeaders)
        install(Sessions) {
            cookie<PortalSession>("KOTAUTH_PORTAL") {
                transform(SessionTransportTransformerMessageAuthentication(ByteArray(32)))
            }
        }
        routing {
            post("/test-login/{sessionId}") {
                val sessionId = call.parameters["sessionId"]!!.toInt()
                val impersonating = call.request.queryParameters["impersonating"] != null
                call.sessions.set(
                    PortalSession(
                        userId = alice.value,
                        tenantId = tenant.id.value,
                        tenantSlug = "acme",
                        username = "alice",
                        portalSessionId = sessionId.takeIf { it > 0 },
                        impersonatorAdminUserId = if (impersonating) 1 else null,
                        impersonatorAdminUsername = if (impersonating) "admin" else null,
                        impersonatorAdminSessionId = if (impersonating) 99 else null,
                    ),
                )
                call.respond(HttpStatusCode.OK)
            }
            recoveryCodePortalRoutes(
                mfaService = mfaService,
                webAuthnService =
                    WebAuthnService(
                        recoveryCodes = com.kauth.fakes.fakeRecoveryCodes(),
                        credentialRepository = passkeys,
                        relyingParty = relyingParty,
                        challenges = challenges,
                        startLimiter = InMemoryRateLimiter(1000, 60),
                        secondFactorStartLimiter = InMemoryRateLimiter(1000, 60),
                        secretKey = "test-secret-key-32chars-long-xxxx",
                        auditLog = auditLog,
                        userRepository = users,
                    ),
                tenantRepository = tenants,
                sessionRepository = null,
                mfaRateLimiter = mfaLimiter,
            )
        }
    }

    private suspend fun ApplicationTestBuilder.signedIn(
        portalSessionId: Int = 1,
        impersonating: Boolean = false,
    ): HttpClient {
        val client =
            createClient {
                install(HttpCookies)
                followRedirects = false
            }
        client.post("/test-login/$portalSessionId" + if (impersonating) "?impersonating" else "")
        return client
    }

    private fun addPasskey() =
        passkeys.save(
            WebAuthnCredential(
                userId = alice,
                tenantId = tenant.id,
                credentialId = FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID,
                publicKeyCose = ByteArray(4),
                signCounter = 0,
                aaguid = null,
                transports = emptyList(),
                name = "Phone",
                backupEligible = true,
                backupState = true,
                createdAt = Instant.now(),
                lastUsedAt = null,
            ),
        )

    private fun enrollAuthenticator(): String {
        val secret = TotpUtil.generateSecret()
        mfaRepo.saveEnrollment(MfaEnrollment(userId = alice, tenantId = tenant.id, secret = secret, verified = true))
        return secret
    }

    private fun assertion(challenge: String = FakeRelyingPartyAdapter.CANNED_CHALLENGE): String {
        val clientData =
            Base64
                .getUrlEncoder()
                .withoutPadding()
                .encodeToString("""{"type":"webauthn.get","challenge":"$challenge"}""".toByteArray())
        val id = FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID
        return """{"credential":{"id":"$id","response":{"clientDataJSON":"$clientData"}}}"""
    }

    private suspend fun HttpClient.regenerate(
        body: String,
        fromIp: String = "203.0.113.1",
    ): HttpResponse =
        post("/t/acme/account/recovery-codes/regenerate") {
            header("X-Forwarded-For", fromIp)
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    private fun codesIn(response: HttpResponse): List<String> =
        Json
            .parseToJsonElement(kotlinx.coroutines.runBlocking { response.bodyAsText() })
            .jsonObject["recovery_codes"]!!
            .jsonArray
            .map { it.jsonPrimitive.content }

    private fun stillWork(codes: List<String>): Boolean {
        val stored = mfaRepo.findUnusedRecoveryCodes(alice)
        return codes.all { code -> stored.any { hasher.verify(code, it.codeHash) } }
    }

    @Test
    fun `regenerate needs a fresh passkey or authenticator check`() =
        testApplication {
            setUp()
            val secret = enrollAuthenticator()
            addPasskey()
            val old =
                (
                    mfaService.issueRecoveryCodes(
                        alice,
                        tenant.id,
                    ) as com.kauth.domain.service.MfaResult.Success
                ).value
            val client = signedIn()

            assertEquals(HttpStatusCode.Unauthorized, client.regenerate("{}").status)
            assertEquals(HttpStatusCode.Unauthorized, client.regenerate("""{"code":"000000"}""").status)
            assertEquals(HttpStatusCode.Unauthorized, client.regenerate(assertion()).status, "No challenge started")
            assertTrue(stillWork(old), "Nothing changed without proof")
            assertTrue(auditLog.events.none { it.eventType == AuditEventType.MFA_RECOVERY_CODES_REGENERATED })

            val response = client.regenerate("""{"code":"${TotpUtil.generateCode(secret)}"}""")

            assertEquals(HttpStatusCode.OK, response.status)
            val fresh = codesIn(response)
            assertEquals(MfaService.RECOVERY_CODE_COUNT, fresh.size)
            assertTrue(stillWork(fresh))
            assertTrue(
                old.none { code ->
                    mfaRepo.findUnusedRecoveryCodes(alice).any { hasher.verify(code, it.codeHash) }
                },
            )
            val event = auditLog.events.single { it.eventType == AuditEventType.MFA_RECOVERY_CODES_REGENERATED }
            assertEquals(mapOf("remaining" to "8"), event.details)
        }

    @Test
    fun `a passkey user regenerates with a fresh assertion`() =
        testApplication {
            setUp()
            addPasskey()
            val client = signedIn()

            assertEquals(HttpStatusCode.OK, client.post("/t/acme/account/recovery-codes/passkey/start").status)
            val response = client.regenerate(assertion())

            assertEquals(HttpStatusCode.OK, response.status)
            assertTrue(stillWork(codesIn(response)))
        }

    @Test
    fun `a replayed passkey assertion or TOTP code cannot regenerate twice`() =
        testApplication {
            setUp()
            val secret = enrollAuthenticator()
            addPasskey()
            val client = signedIn()

            client.post("/t/acme/account/recovery-codes/passkey/start")
            assertEquals(HttpStatusCode.OK, client.regenerate(assertion()).status)
            val afterPasskey = mfaRepo.findUnusedRecoveryCodes(alice)
            assertEquals(HttpStatusCode.Unauthorized, client.regenerate(assertion()).status)
            assertEquals(afterPasskey, mfaRepo.findUnusedRecoveryCodes(alice))

            val code = """{"code":"${TotpUtil.generateCode(secret)}"}"""
            assertEquals(HttpStatusCode.OK, client.regenerate(code).status)
            val afterCode = mfaRepo.findUnusedRecoveryCodes(alice)
            assertEquals(HttpStatusCode.Unauthorized, client.regenerate(code).status)
            assertEquals(afterCode, mfaRepo.findUnusedRecoveryCodes(alice))
        }

    @Test
    fun `a challenge started in one portal session is useless in another`() =
        testApplication {
            setUp()
            addPasskey()
            mfaService.recoveryCodesForFirstPasskey(alice, tenant.id)
            val before = mfaRepo.findUnusedRecoveryCodes(alice)
            val first = signedIn(portalSessionId = 1)
            val second = signedIn(portalSessionId = 2)

            first.post("/t/acme/account/recovery-codes/passkey/start")

            assertEquals(HttpStatusCode.Unauthorized, second.regenerate(assertion()).status)
            assertEquals(before, mfaRepo.findUnusedRecoveryCodes(alice))
        }

    @Test
    fun `without a portal session or its server record nothing starts`() =
        testApplication {
            setUp()
            addPasskey()
            val anonymous = createClient { followRedirects = false }
            assertEquals(
                HttpStatusCode.Unauthorized,
                anonymous.post("/t/acme/account/recovery-codes/passkey/start").status,
            )
            assertEquals(HttpStatusCode.Unauthorized, anonymous.regenerate("{}").status)

            val unbound = signedIn(portalSessionId = 0)
            assertEquals(
                HttpStatusCode.Unauthorized,
                unbound.post("/t/acme/account/recovery-codes/passkey/start").status,
            )
            assertTrue(challenges.all.isEmpty())
        }

    @Test
    fun `wrong answers spend the shared MFA budget`() =
        testApplication {
            setUp(mfaLimiter = InMemoryRateLimiter(maxRequests = 2, windowSeconds = 60))
            val secret = enrollAuthenticator()
            val client = signedIn()

            client.regenerate("""{"code":"000000"}""")
            client.regenerate("""{"code":"000001"}""")
            val limited = client.regenerate("""{"code":"${TotpUtil.generateCode(secret)}"}""")

            assertEquals(HttpStatusCode.TooManyRequests, limited.status)
            assertEquals(0, mfaService.recoveryCodesLeft(alice, tenant.id))
        }

    @Test
    fun `a fresh IP is still limited for the same user`() =
        testApplication {
            setUp(mfaLimiter = InMemoryRateLimiter(maxRequests = 2, windowSeconds = 60))
            val secret = enrollAuthenticator()
            val client = signedIn()

            client.regenerate("""{"code":"000000"}""", fromIp = "203.0.113.1")
            client.regenerate("""{"code":"000001"}""", fromIp = "203.0.113.2")
            val limited = client.regenerate("""{"code":"${TotpUtil.generateCode(secret)}"}""", fromIp = "203.0.113.3")

            assertEquals(HttpStatusCode.TooManyRequests, limited.status)
            assertEquals(0, mfaService.recoveryCodesLeft(alice, tenant.id))
        }

    @Test
    fun `an impersonating admin can neither start a passkey check nor regenerate`() =
        testApplication {
            setUp()
            val secret = enrollAuthenticator()
            addPasskey()
            val admin = signedIn(impersonating = true)

            assertEquals(HttpStatusCode.Forbidden, admin.post("/t/acme/account/recovery-codes/passkey/start").status)
            val response = admin.regenerate("""{"code":"${TotpUtil.generateCode(secret)}"}""")

            assertEquals(HttpStatusCode.Forbidden, response.status)
            assertEquals(0, mfaService.recoveryCodesLeft(alice, tenant.id))
            assertTrue(challenges.all.isEmpty())
        }

    @Test
    fun `the proof's success event says it was for recovery codes`() =
        testApplication {
            setUp()
            val secret = enrollAuthenticator()
            val client = signedIn()

            client.regenerate("""{"code":"${TotpUtil.generateCode(secret)}"}""")

            val proof = auditLog.events.single { it.eventType == AuditEventType.MFA_CHALLENGE_SUCCESS }
            assertEquals("recovery_codes", proof.details["purpose"])
        }
}
