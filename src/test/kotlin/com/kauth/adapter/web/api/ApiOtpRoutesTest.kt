package com.kauth.adapter.web.api

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.ApiScope
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.service.ApiKeyResult
import com.kauth.domain.service.ApiKeyService
import com.kauth.domain.service.EmailOtpService
import com.kauth.domain.service.ResourceServerService
import com.kauth.domain.service.WebAuthnService
import com.kauth.domain.service.WebhookService
import com.kauth.fakes.FakeApiKeyRepository
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeAuthorizationCodeRepository
import com.kauth.fakes.FakeEmailOtpChallengeRepository
import com.kauth.fakes.FakeEmailPort
import com.kauth.fakes.FakeRelyingPartyAdapter
import com.kauth.fakes.FakeResourceServerRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.fakes.FakeWebAuthnCredentialRepository
import com.kauth.fakes.FakeWebhookDeliveryRepository
import com.kauth.fakes.FakeWebhookEndpointRepository
import com.kauth.fakes.FakeWebhookSender
import com.kauth.infrastructure.ApiKeyPrincipal
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ApiOtpRoutesTest {
    private val tenants = FakeTenantRepository()
    private val users = FakeUserRepository()
    private val challenges = FakeEmailOtpChallengeRepository()
    private val apps = FakeApplicationRepository()
    private val authCodes = FakeAuthorizationCodeRepository()
    private val roles = FakeRoleRepository()
    private val email = FakeEmailPort()
    private val audit = FakeAuditLogPort()
    private val resources = FakeResourceServerRepository()
    private val apiKeys = FakeApiKeyRepository()
    private val mfaRepository = com.kauth.fakes.FakeMfaRepository()
    private val passkeys = FakeWebAuthnCredentialRepository()
    private val relyingParty = FakeRelyingPartyAdapter()
    private val webAuthnChallenges = com.kauth.fakes.FakeWebAuthnChallengeRepository()
    private val signer = com.kauth.infrastructure.EncryptionService("test-secret-key-32-chars-minimum-len")
    private val totpSecret =
        com.kauth.infrastructure.TotpUtil
            .generateSecret()

    private val apiKeyService = ApiKeyService(apiKeys, tenants)
    private val otpService =
        EmailOtpService(
            tenantRepository = tenants,
            userRepository = users,
            challengeRepository = challenges,
            lockoutRepository = com.kauth.fakes.FakeEmailOtpLockoutRepository(),
            applicationRepository = apps,
            authorizationCodeRepository = authCodes,
            emailPort = email,
            auditLog = audit,
            resourceServerRepository = resources,
            roleRepository = roles,
            emailScope = CoroutineScope(Dispatchers.Unconfined),
        )

    private lateinit var sendKey: String
    private lateinit var verifyKey: String

    @BeforeTest
    fun setUp() {
        tenants.clear()
        users.clear()
        challenges.clear()
        apps.clear()
        authCodes.clear()
        roles.clear()
        email.clear()
        audit.clear()
        resources.clear()
        apiKeys.clear()
        mfaRepository.clear()
        passkeys.clear()
        webAuthnChallenges.clear()

        val tenant =
            tenants.add(
                Tenant(
                    id = TenantId(0),
                    slug = "acme",
                    displayName = "Acme",
                    issuerUrl = null,
                    securityConfig = SecurityConfig(emailOtpSignupEnabled = true),
                ),
            )
        apps.add(
            Application(
                id = ApplicationId(0),
                tenantId = tenant.id,
                clientId = "acme-bff",
                name = "Acme BFF",
                description = null,
                accessType = AccessType.CONFIDENTIAL,
                enabled = true,
                redirectUris = listOf("https://bff.acme.test/auth/callback"),
            ),
        )

        sendKey =
            (
                apiKeyService.create(tenant.id, "send", listOf(ApiScope.AUTH_SEND_OTP, ApiScope.AUTH_VERIFY_OTP))
                    as ApiKeyResult.Success
            ).value.rawKey
        verifyKey = sendKey
    }

    @Test
    fun `send-otp returns 202 and challenge id for a fresh email`() =
        testApplication {
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            val response =
                client.post("/t/acme/api/v1/auth/send-otp") {
                    bearerAuth(sendKey)
                    contentType(ContentType.Application.Json)
                    setBody(
                        """{"email":"alice@acme.test","originatingClientId":"acme-bff","resources":["orders-api"]}""",
                    )
                }
            assertEquals(HttpStatusCode.Accepted, response.status)
            assertTrue(""""challengeId"""" in response.bodyAsText())
            assertEquals(1, email.otps.size)
            assertEquals(listOf("orders-api"), challenges.all().single().resources)
        }

    @Test
    fun `send-otp rejects with 403 when the key lacks the scope`() =
        testApplication {
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            val unscoped =
                (
                    apiKeyService.create(
                        TenantId(1),
                        "rd",
                        listOf(ApiScope.USERS_READ),
                    ) as ApiKeyResult.Success
                ).value.rawKey
            val response =
                client.post("/t/acme/api/v1/auth/send-otp") {
                    bearerAuth(unscoped)
                    contentType(ContentType.Application.Json)
                    setBody("""{"email":"x@y.test"}""")
                }
            assertEquals(HttpStatusCode.Forbidden, response.status)
        }

    @Test
    fun `send-otp returns 429 when the per-email limiter blocks`() =
        testApplication {
            val blocker =
                object : RateLimiterPort {
                    override val maxRequests = 0
                    override val windowSeconds = 60L

                    override fun isAllowed(key: String) = false

                    override fun remaining(key: String) = 0

                    override fun reset(key: String) = Unit
                }
            application { installApp(blocker, AlwaysAllowLimiter()) }
            val response =
                client.post("/t/acme/api/v1/auth/send-otp") {
                    bearerAuth(sendKey)
                    contentType(ContentType.Application.Json)
                    setBody("""{"email":"alice@acme.test"}""")
                }
            assertEquals(HttpStatusCode.TooManyRequests, response.status)
        }

    @Test
    fun `verify-otp returns 200 with an authorization code on the happy path`() =
        testApplication {
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            client.post("/t/acme/api/v1/auth/send-otp") {
                bearerAuth(sendKey)
                contentType(ContentType.Application.Json)
                setBody("""{"email":"alice@acme.test","originatingClientId":"acme-bff"}""")
            }
            val sent = email.otps.single()
            val challengeId = challenges.all().single().challengeId

            val verify =
                client.post("/t/acme/api/v1/auth/verify-otp") {
                    bearerAuth(verifyKey)
                    contentType(ContentType.Application.Json)
                    setBody("""{"challengeId":"$challengeId","otp":"${sent.code}"}""")
                }
            assertEquals(HttpStatusCode.OK, verify.status)
            assertTrue(""""authorizationCode"""" in verify.bodyAsText())
        }

    @Test
    fun `verify-otp answers 422 invalid_scope for a scope the client was not granted`() =
        testApplication {
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            val client = apps.findByClientId(tenants.findBySlug("acme")!!.id, "acme-bff")!!
            val api =
                resources.seedAuthorized(
                    com.kauth.domain.model.ResourceServer(
                        id = null,
                        tenantId = client.tenantId,
                        identifier = "orders-api",
                        name = "Orders API",
                        description = null,
                        scopes = listOf("read:orders", "write:orders"),
                    ),
                    client.id,
                    client.tenantId,
                )
            resources.setAllowedScopes(client.id, api.id!!, setOf("read:orders"))
            this.client.post("/t/acme/api/v1/auth/send-otp") {
                bearerAuth(sendKey)
                contentType(ContentType.Application.Json)
                setBody(
                    """{"email":"alice@acme.test","originatingClientId":"acme-bff","resources":["orders-api"],""" +
                        """"scope":"openid write:orders"}""",
                )
            }
            assertEquals("openid write:orders", challenges.all().single().scope)

            val verify =
                this.client.post("/t/acme/api/v1/auth/verify-otp") {
                    bearerAuth(verifyKey)
                    contentType(ContentType.Application.Json)
                    setBody(
                        """{"challengeId":"${challenges.all().single().challengeId}","otp":"${email.otps.single().code}"}""",
                    )
                }

            assertEquals(HttpStatusCode.UnprocessableEntity, verify.status)
            assertTrue("Invalid scope" in verify.bodyAsText(), verify.bodyAsText())
        }

    @Test
    fun `verify-otp returns 410 Gone for an expired challenge`() =
        testApplication {
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            // Create a challenge that's already past expiry.
            val tenant = tenants.findBySlug("acme")!!
            val user =
                users.add(
                    com.kauth.domain.model.User(
                        tenantId = tenant.id,
                        username = "ghost",
                        email = "ghost@acme.test",
                        fullName = "Ghost",
                        passwordHash = "x",
                    ),
                )
            challenges.create(
                com.kauth.domain.model.EmailOtpChallenge(
                    userId = user.id!!,
                    tenantId = tenant.id,
                    challengeId = "expired-handle",
                    codeHash =
                        com.kauth.domain.util
                            .sha256Hex("123456"),
                    expiresAt =
                        java.time.Instant
                            .now()
                            .minusSeconds(60),
                ),
            )

            val verify =
                client.post("/t/acme/api/v1/auth/verify-otp") {
                    bearerAuth(verifyKey)
                    contentType(ContentType.Application.Json)
                    setBody("""{"challengeId":"expired-handle","otp":"123456"}""")
                }
            assertEquals(HttpStatusCode.Gone, verify.status)
        }

    @Test
    fun `verify-otp returns 422 invalid_otp on wrong code`() =
        testApplication {
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            client.post("/t/acme/api/v1/auth/send-otp") {
                bearerAuth(sendKey)
                contentType(ContentType.Application.Json)
                setBody("""{"email":"alice@acme.test","originatingClientId":"acme-bff"}""")
            }
            val challengeId = challenges.all().single().challengeId

            val verify =
                client.post("/t/acme/api/v1/auth/verify-otp") {
                    bearerAuth(verifyKey)
                    contentType(ContentType.Application.Json)
                    setBody("""{"challengeId":"$challengeId","otp":"999999"}""")
                }
            assertEquals(HttpStatusCode.UnprocessableEntity, verify.status)
            assertTrue("""invalid_otp""" in verify.bodyAsText())
            assertEquals("application/problem+json", verify.headers["Content-Type"])
        }

    @Test
    fun `verify-otp rejects a challenge from a different tenant`() =
        testApplication {
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            val otherTenant =
                tenants.add(
                    Tenant(
                        id = TenantId(0),
                        slug = "other",
                        displayName = "Other",
                        issuerUrl = null,
                    ),
                )
            val otherUser =
                users.add(
                    com.kauth.domain.model.User(
                        tenantId = otherTenant.id,
                        username = "alien",
                        email = "alien@other.test",
                        fullName = "Alien",
                        passwordHash = "x",
                    ),
                )
            challenges.create(
                com.kauth.domain.model.EmailOtpChallenge(
                    userId = otherUser.id!!,
                    tenantId = otherTenant.id,
                    challengeId = "alien-handle",
                    codeHash =
                        com.kauth.domain.util
                            .sha256Hex("123456"),
                    expiresAt =
                        java.time.Instant
                            .now()
                            .plusSeconds(600),
                ),
            )

            val verify =
                client.post("/t/acme/api/v1/auth/verify-otp") {
                    bearerAuth(verifyKey)
                    contentType(ContentType.Application.Json)
                    setBody("""{"challengeId":"alien-handle","otp":"123456"}""")
                }
            assertEquals(HttpStatusCode.UnprocessableEntity, verify.status)
            assertTrue("""invalid_otp""" in verify.bodyAsText())
        }

    // -- Second factor -------------------------------------------------------

    private fun aliceWithTotp(): com.kauth.domain.model.User {
        val tenantId = tenants.findBySlug("acme")!!.id
        val alice =
            users.add(
                com.kauth.domain.model.User(
                    tenantId = tenantId,
                    username = "alice",
                    email = "alice@acme.test",
                    fullName = "Alice",
                    passwordHash = "",
                    emailVerified = true,
                ),
            )
        mfaRepository.saveEnrollment(
            com.kauth.domain.model.MfaEnrollment(
                userId = alice.id!!,
                tenantId = tenantId,
                secret = totpSecret,
                verified = true,
            ),
        )
        return alice
    }

    private suspend fun ApplicationTestBuilder.verifyEmailCode(): HttpResponse {
        client.post("/t/acme/api/v1/auth/send-otp") {
            bearerAuth(sendKey)
            contentType(ContentType.Application.Json)
            setBody("""{"email":"alice@acme.test","originatingClientId":"acme-bff"}""")
        }
        val challengeId = challenges.all().single().challengeId
        return client.post("/t/acme/api/v1/auth/verify-otp") {
            bearerAuth(verifyKey)
            contentType(ContentType.Application.Json)
            setBody("""{"challengeId":"$challengeId","otp":"${email.otps.single().code}"}""")
        }
    }

    private fun mfaTokenFrom(response: String): String =
        kotlinx.serialization.json.Json
            .parseToJsonElement(response)
            .let { it as kotlinx.serialization.json.JsonObject }["mfaToken"]
            .toString()
            .trim('"')

    private suspend fun ApplicationTestBuilder.verifyMfa(
        token: String,
        code: String,
    ) = client.post("/t/acme/api/v1/auth/verify-mfa") {
        bearerAuth(verifyKey)
        contentType(ContentType.Application.Json)
        setBody("""{"mfaToken":"$token","code":"$code"}""")
    }

    @Test
    fun `verify-otp asks for the second factor instead of issuing a code when the user has TOTP`() =
        testApplication {
            aliceWithTotp()
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }

            val verify = verifyEmailCode()

            assertEquals(HttpStatusCode.Forbidden, verify.status)
            val body = verify.bodyAsText()
            assertTrue(""""error":"mfa_required"""" in body, body)
            assertTrue(""""mfaRequirements":["otp","recovery-code"]""" in body, body)
            assertTrue(mfaTokenFrom(body).isNotBlank())
            assertTrue(authCodes.all().isEmpty(), "No code may exist before the second factor")
        }

    @Test
    fun `verify-mfa with a TOTP code returns the authorization code`() =
        testApplication {
            aliceWithTotp()
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            val token = mfaTokenFrom(verifyEmailCode().bodyAsText())

            val response =
                verifyMfa(
                    token,
                    com.kauth.infrastructure.TotpUtil
                        .generateCode(totpSecret),
                )

            assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
            assertTrue(""""authorizationCode"""" in response.bodyAsText())
            assertEquals(1, authCodes.all().size)
        }

    @Test
    fun `verify-mfa accepts a recovery code`() =
        testApplication {
            val alice = aliceWithTotp()
            mfaRepository.replaceRecoveryCodes(
                alice.id!!,
                listOf(
                    com.kauth.domain.model.MfaRecoveryCode(
                        userId = alice.id!!,
                        tenantId = alice.tenantId,
                        codeHash =
                            com.kauth.fakes
                                .FakePasswordHasher()
                                .hash("recovery-code-one"),
                    ),
                ),
            )
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            val token = mfaTokenFrom(verifyEmailCode().bodyAsText())

            val response = verifyMfa(token, "recovery-code-one")

            assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        }

    @Test
    fun `verify-mfa refuses a wrong code and issues nothing`() =
        testApplication {
            aliceWithTotp()
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            val token = mfaTokenFrom(verifyEmailCode().bodyAsText())

            val response = verifyMfa(token, "000000")

            assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
            assertTrue(authCodes.all().isEmpty())
        }

    @Test
    fun `verify-mfa refuses a forged or tampered token`() =
        testApplication {
            aliceWithTotp()
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            val token = mfaTokenFrom(verifyEmailCode().bodyAsText())
            val code =
                com.kauth.infrastructure.TotpUtil
                    .generateCode(totpSecret)

            assertEquals(HttpStatusCode.Unauthorized, verifyMfa("not-a-token", code).status)
            assertEquals(HttpStatusCode.Unauthorized, verifyMfa(token.replaceFirst("otp-mfa", "otp-mfb"), code).status)
            assertTrue(authCodes.all().isEmpty())
        }

    @Test
    fun `verify-otp refuses when the workspace requires MFA the user lacks`() =
        testApplication {
            val acme = tenants.findBySlug("acme")!!
            tenants.update(acme.copy(securityConfig = acme.securityConfig.copy(mfaPolicy = "required")))
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }

            val verify = verifyEmailCode()

            assertEquals(HttpStatusCode.Forbidden, verify.status)
            assertTrue("mfa_enrollment_required" in verify.bodyAsText())
            assertTrue(authCodes.all().isEmpty())
        }

    @Test
    fun `without a signing key a user who owes MFA is refused, not let through`() =
        testApplication {
            aliceWithTotp()
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter(), encryptionService = null) }

            val verify = verifyEmailCode()

            assertEquals(HttpStatusCode.ServiceUnavailable, verify.status)
            assertTrue(authCodes.all().isEmpty())
        }

    // -- Passkey as the second factor (ADR-34) --------------------------------

    private fun requireMfa() {
        val acme = tenants.findBySlug("acme")!!
        tenants.update(acme.copy(securityConfig = acme.securityConfig.copy(mfaPolicy = "required")))
    }

    private fun userWithPasskey(name: String): com.kauth.domain.model.User {
        val tenantId = tenants.findBySlug("acme")!!.id
        val user =
            users.add(
                com.kauth.domain.model.User(
                    tenantId = tenantId,
                    username = name,
                    email = "$name@acme.test",
                    fullName = name,
                    passwordHash = "",
                    emailVerified = true,
                ),
            )
        passkeys.save(
            com.kauth.domain.model.WebAuthnCredential(
                userId = user.id!!,
                tenantId = tenantId,
                credentialId = FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID + name,
                publicKeyCose = ByteArray(4),
                signCounter = 0,
                aaguid = null,
                transports = emptyList(),
                name = "Phone",
                backupEligible = true,
                backupState = true,
                createdAt =
                    java.time.Instant
                        .now()
                        .minusSeconds(3600),
                lastUsedAt = null,
            ),
        )
        return user
    }

    /** Signs [name] in with an email code and returns the `mfaToken` the second factor needs. */
    private suspend fun ApplicationTestBuilder.mfaTokenFor(name: String): String {
        client.post("/t/acme/api/v1/auth/send-otp") {
            bearerAuth(sendKey)
            contentType(ContentType.Application.Json)
            setBody("""{"email":"$name@acme.test","originatingClientId":"acme-bff"}""")
        }
        val verify =
            client.post("/t/acme/api/v1/auth/verify-otp") {
                bearerAuth(verifyKey)
                contentType(ContentType.Application.Json)
                setBody(
                    """{"challengeId":"${challenges.all().last().challengeId}","otp":"${email.otps.last().code}"}""",
                )
            }
        assertEquals(HttpStatusCode.Forbidden, verify.status, verify.bodyAsText())
        return mfaTokenFrom(verify.bodyAsText())
    }

    private suspend fun ApplicationTestBuilder.startPasskey(token: String) =
        client.post("/t/acme/api/v1/auth/mfa/passkey/start") {
            bearerAuth(verifyKey)
            contentType(ContentType.Application.Json)
            setBody("""{"mfaToken":"$token"}""")
        }

    /** An assertion whose clientDataJSON signs [challenge], the fake relying party's by default. */
    private suspend fun ApplicationTestBuilder.finishPasskey(
        token: String,
        challenge: String = FakeRelyingPartyAdapter.CANNED_CHALLENGE,
    ): HttpResponse {
        val clientData =
            java.util.Base64
                .getUrlEncoder()
                .withoutPadding()
                .encodeToString("""{"type":"webauthn.get","challenge":"$challenge"}""".toByteArray())
        val id = FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID
        return client.post("/t/acme/api/v1/auth/mfa/passkey/finish") {
            bearerAuth(verifyKey)
            contentType(ContentType.Application.Json)
            setBody("""{"mfaToken":"$token","credential":{"id":"$id","response":{"clientDataJSON":"$clientData"}}}""")
        }
    }

    private fun queueAssertionFor(
        name: String,
        signCounter: Long = 1,
    ) = relyingParty.queueAssertion(
        FakeRelyingPartyAdapter.DEFAULT_ASSERTION_RESULT.copy(
            credentialId = FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID + name,
            newSignCounter = signCounter,
        ),
    )

    @Test
    fun `a passkey-only user on a required workspace gets mfa_required with passkey instead of enrollment_required`() =
        testApplication {
            requireMfa()
            userWithPasskey("alice")
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }

            val verify = verifyEmailCode()

            assertEquals(HttpStatusCode.Forbidden, verify.status)
            val body = verify.bodyAsText()
            assertTrue(""""error":"mfa_required"""" in body, body)
            assertTrue(""""mfaRequirements":["passkey"]""" in body, body)
            assertTrue(authCodes.all().isEmpty())
        }

    @Test
    fun `a passkey-only user holding recovery codes is offered them too`() =
        testApplication {
            requireMfa()
            val alice = userWithPasskey("alice")
            mfaRepository.replaceRecoveryCodes(
                alice.id!!,
                listOf(
                    com.kauth.domain.model.MfaRecoveryCode(
                        userId = alice.id,
                        tenantId = alice.tenantId,
                        codeHash =
                            com.kauth.fakes
                                .FakePasswordHasher()
                                .hash("recovery-code-one"),
                    ),
                ),
            )
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }

            val body = verifyEmailCode().bodyAsText()

            assertTrue(""""mfaRequirements":["passkey","recovery-code"]""" in body, body)
        }

    @Test
    fun `a user with both factors is offered the code and the passkey`() =
        testApplication {
            val alice = aliceWithTotp()
            passkeys.save(
                com.kauth.domain.model.WebAuthnCredential(
                    userId = alice.id!!,
                    tenantId = alice.tenantId,
                    credentialId = FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID,
                    publicKeyCose = ByteArray(4),
                    signCounter = 0,
                    aaguid = null,
                    transports = emptyList(),
                    name = "Phone",
                    backupEligible = false,
                    backupState = false,
                    createdAt = java.time.Instant.now(),
                    lastUsedAt = null,
                ),
            )
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }

            val body = verifyEmailCode().bodyAsText()

            assertTrue(""""mfaRequirements":["otp","passkey","recovery-code"]""" in body, body)
        }

    @Test
    fun `start then finish issues a code with amr containing mfa`() =
        testApplication {
            requireMfa()
            userWithPasskey("alice")
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            val token = mfaTokenFor("alice")

            val start = startPasskey(token)
            assertEquals(HttpStatusCode.OK, start.status, start.bodyAsText())
            assertTrue(""""publicKey"""" in start.bodyAsText())
            assertTrue(""""userVerification":"required"""" in start.bodyAsText())
            val held = webAuthnChallenges.all.single()
            assertEquals("api:${challenges.all().last().challengeId}", held.binding)

            queueAssertionFor("alice")
            val finish = finishPasskey(token)

            assertEquals(HttpStatusCode.OK, finish.status, finish.bodyAsText())
            assertTrue(""""authorizationCode"""" in finish.bodyAsText())
            assertEquals(listOf("otp", "swk", "mfa"), authCodes.all().single().amr)
        }

    @Test
    fun `an mfaToken for another user or workspace is refused and consumes nothing`() =
        testApplication {
            requireMfa()
            val alice = userWithPasskey("alice")
            userWithPasskey("bob")
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            val aliceToken = mfaTokenFor("alice")
            val aliceChallengeId = challenges.all().last().challengeId
            assertEquals(HttpStatusCode.OK, startPasskey(aliceToken).status)
            val bobToken = mfaTokenFor("bob")
            val otherWorkspace =
                signer.signCookie(
                    "otp-mfa|${tenants.findBySlug("acme")!!.id.value + 1}|${alice.id!!.value}|$aliceChallengeId|" +
                        "${java.time.Instant.now().plusSeconds(300).epochSecond}",
                )

            val foreign = finishPasskey(otherWorkspace)
            assertEquals(HttpStatusCode.Unauthorized, foreign.status)
            assertTrue("invalid_mfa_token" in foreign.bodyAsText())
            assertEquals(HttpStatusCode.Unauthorized, startPasskey(otherWorkspace).status)

            queueAssertionFor("alice")
            val asBob = finishPasskey(bobToken)
            assertEquals(HttpStatusCode.UnprocessableEntity, asBob.status, asBob.bodyAsText())
            assertTrue("invalid_passkey" in asBob.bodyAsText())

            assertTrue(authCodes.all().isEmpty())
            assertEquals(1, webAuthnChallenges.all.size, "Alice's challenge is still unanswered")
            queueAssertionFor("alice")
            assertEquals(HttpStatusCode.OK, finishPasskey(aliceToken).status)
        }

    @Test
    fun `a finish answer replayed is refused`() =
        testApplication {
            requireMfa()
            userWithPasskey("alice")
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            val token = mfaTokenFor("alice")
            startPasskey(token)
            relyingParty.throwOnFinishAssertion = "bad signature"
            assertEquals(HttpStatusCode.UnprocessableEntity, finishPasskey(token).status)
            relyingParty.throwOnFinishAssertion = null

            queueAssertionFor("alice")
            val replay = finishPasskey(token)

            assertEquals(HttpStatusCode.UnprocessableEntity, replay.status, replay.bodyAsText())
            assertTrue("invalid_passkey" in replay.bodyAsText())
            assertTrue(authCodes.all().isEmpty(), "The answered challenge answers nothing more")
        }

    @Test
    fun `an mfaToken is spent by the code it was exchanged for`() =
        testApplication {
            requireMfa()
            userWithPasskey("alice")
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            val token = mfaTokenFor("alice")
            startPasskey(token)
            queueAssertionFor("alice")
            assertEquals(HttpStatusCode.OK, finishPasskey(token).status)

            queueAssertionFor("alice", signCounter = 2)
            val again = finishPasskey(token)

            assertEquals(HttpStatusCode.Unauthorized, again.status, again.bodyAsText())
            assertTrue("invalid_mfa_token" in again.bodyAsText())
            assertEquals(1, authCodes.all().size, "No second code")
        }

    private fun recoveryCodeFor(user: com.kauth.domain.model.User) =
        mfaRepository.replaceRecoveryCodes(
            user.id!!,
            listOf(
                com.kauth.domain.model.MfaRecoveryCode(
                    userId = user.id!!,
                    tenantId = user.tenantId,
                    codeHash =
                        com.kauth.fakes
                            .FakePasswordHasher()
                            .hash("recovery-code-one"),
                ),
            ),
        )

    private fun mfaSuccesses() =
        audit.events.count { it.eventType == com.kauth.domain.model.AuditEventType.MFA_CHALLENGE_SUCCESS }

    @Test
    fun `a recovery code sent with a spent token is refused and stays unused`() =
        testApplication {
            val alice = aliceWithTotp()
            recoveryCodeFor(alice)
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            val token = mfaTokenFrom(verifyEmailCode().bodyAsText())
            val code =
                com.kauth.infrastructure.TotpUtil
                    .generateCode(totpSecret)
            assertEquals(HttpStatusCode.OK, verifyMfa(token, code).status)

            val again = verifyMfa(token, "recovery-code-one")

            assertEquals(HttpStatusCode.Unauthorized, again.status, again.bodyAsText())
            assertTrue("invalid_mfa_token" in again.bodyAsText())
            assertEquals(1, mfaRepository.countUnusedRecoveryCodes(alice.tenantId, alice.id!!))
        }

    @Test
    fun `a passkey finish with a spent token is refused before the assertion is checked`() =
        testApplication {
            requireMfa()
            userWithPasskey("alice")
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            val token = mfaTokenFor("alice")
            startPasskey(token)
            // A second challenge for the same sign-in, started before its token was spent.
            relyingParty.nextAssertionChallenges.addLast("c2Vjb25kLWNoYWxsZW5nZQ")
            startPasskey(token)
            queueAssertionFor("alice")
            assertEquals(HttpStatusCode.OK, finishPasskey(token).status)
            val successes = mfaSuccesses()

            queueAssertionFor("alice", signCounter = 2)
            val again = finishPasskey(token, challenge = "c2Vjb25kLWNoYWxsZW5nZQ")

            assertEquals(HttpStatusCode.Unauthorized, again.status, again.bodyAsText())
            assertTrue("invalid_mfa_token" in again.bodyAsText())
            assertEquals(successes, mfaSuccesses(), "No second factor was checked")
            assertEquals(1, webAuthnChallenges.all.size, "The second challenge is still held")
            assertEquals(1, authCodes.all().size)
        }

    @Test
    fun `a passkey start with a spent token is refused and stores no challenge`() =
        testApplication {
            requireMfa()
            userWithPasskey("alice")
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            val token = mfaTokenFor("alice")
            startPasskey(token)
            queueAssertionFor("alice")
            assertEquals(HttpStatusCode.OK, finishPasskey(token).status)

            val again = startPasskey(token)

            assertEquals(HttpStatusCode.Unauthorized, again.status, again.bodyAsText())
            assertTrue(webAuthnChallenges.all.isEmpty())
        }

    @Test
    fun `a sign-in whose email code was verified too long ago is gone and spends no factor`() =
        testApplication {
            val alice = aliceWithTotp()
            recoveryCodeFor(alice)
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            val token = mfaTokenFrom(verifyEmailCode().bodyAsText())
            val verified = challenges.all().single()
            challenges.markConsumed(
                verified.id!!,
                java.time.Instant
                    .now()
                    .minusSeconds(EmailOtpService.VERIFIED_CHALLENGE_TTL_SECONDS + 60),
            )

            val response = verifyMfa(token, "recovery-code-one")

            assertEquals(HttpStatusCode.Gone, response.status, response.bodyAsText())
            assertEquals(1, mfaRepository.countUnusedRecoveryCodes(alice.tenantId, alice.id!!))
            assertTrue(authCodes.all().isEmpty())
        }

    @Test
    fun `verify-mfa spends the mfaToken too`() =
        testApplication {
            val alice = aliceWithTotp()
            mfaRepository.replaceRecoveryCodes(
                alice.id!!,
                listOf(
                    com.kauth.domain.model.MfaRecoveryCode(
                        userId = alice.id,
                        tenantId = alice.tenantId,
                        codeHash =
                            com.kauth.fakes
                                .FakePasswordHasher()
                                .hash("recovery-code-one"),
                    ),
                ),
            )
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            val token = mfaTokenFrom(verifyEmailCode().bodyAsText())
            val code =
                com.kauth.infrastructure.TotpUtil
                    .generateCode(totpSecret)
            assertEquals(HttpStatusCode.OK, verifyMfa(token, code).status)

            val again = verifyMfa(token, "recovery-code-one")

            assertEquals(HttpStatusCode.Unauthorized, again.status, again.bodyAsText())
            assertTrue("invalid_mfa_token" in again.bodyAsText())
            assertEquals(1, authCodes.all().size, "No second code")
        }

    @Test
    fun `passkeys off answers passkey_not_allowed`() =
        testApplication {
            val alice = aliceWithTotp()
            passkeys.save(
                com.kauth.domain.model.WebAuthnCredential(
                    userId = alice.id!!,
                    tenantId = alice.tenantId,
                    credentialId = FakeRelyingPartyAdapter.CANNED_CREDENTIAL_ID,
                    publicKeyCose = ByteArray(4),
                    signCounter = 0,
                    aaguid = null,
                    transports = emptyList(),
                    name = "Phone",
                    backupEligible = true,
                    backupState = true,
                    createdAt = java.time.Instant.now(),
                    lastUsedAt = null,
                ),
            )
            val acme = tenants.findBySlug("acme")!!
            tenants.update(acme.copy(passkeysEnabled = false))
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            val verify = verifyEmailCode().bodyAsText()
            assertTrue(""""mfaRequirements":["otp","recovery-code"]""" in verify, verify)
            val token = mfaTokenFrom(verify)

            val start = startPasskey(token)
            assertEquals(HttpStatusCode.Forbidden, start.status)
            assertTrue("passkey_not_allowed" in start.bodyAsText())
            val finish = finishPasskey(token)
            assertEquals(HttpStatusCode.Forbidden, finish.status)
            assertTrue("passkey_not_allowed" in finish.bodyAsText())
            assertTrue(webAuthnChallenges.all.isEmpty())
            assertTrue(authCodes.all().isEmpty())
        }

    @Test
    fun `a user without a passkey answers passkey_not_allowed`() =
        testApplication {
            aliceWithTotp()
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter()) }
            val token = mfaTokenFrom(verifyEmailCode().bodyAsText())

            val start = startPasskey(token)

            assertEquals(HttpStatusCode.Forbidden, start.status)
            assertTrue("passkey_not_allowed" in start.bodyAsText())
        }

    @Test
    fun `a passkey answer past the per-user MFA budget answers 429 and spends nothing`() =
        testApplication {
            requireMfa()
            userWithPasskey("alice")
            val spent =
                object : RateLimiterPort {
                    override val maxRequests = 0
                    override val windowSeconds = 60L

                    override fun isAllowed(key: String) = !key.startsWith("mfa:api:")

                    override fun remaining(key: String) = 0

                    override fun reset(key: String) = Unit
                }
            application { installApp(AlwaysAllowLimiter(), AlwaysAllowLimiter(), mfaLimiter = spent) }
            val token = mfaTokenFor("alice")

            assertEquals(HttpStatusCode.OK, startPasskey(token).status)
            queueAssertionFor("alice")
            assertEquals(HttpStatusCode.TooManyRequests, finishPasskey(token).status)
            assertEquals(1, webAuthnChallenges.all.size, "The challenge is still unanswered")
            assertTrue(authCodes.all().isEmpty())
        }

    private fun stubSelfService(audit: com.kauth.fakes.FakeAuditLogPort) =
        com.kauth.domain.service.CredentialFlowService(
            userRepository = users,
            tenantRepository = tenants,
            sessionRepository = com.kauth.fakes.FakeSessionRepository(),
            passwordHasher = com.kauth.fakes.FakePasswordHasher(),
            auditLog = audit,
            evTokenRepo = com.kauth.fakes.FakeEmailVerificationTokenRepository(),
            prTokenRepo = com.kauth.fakes.FakePasswordResetTokenRepository(),
            emailPort = com.kauth.fakes.FakeEmailPort(),
            emailScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined),
        )

    private fun stubAdminUserService(
        tenants: com.kauth.fakes.FakeTenantRepository,
        users: com.kauth.fakes.FakeUserRepository,
        audit: com.kauth.fakes.FakeAuditLogPort,
    ) = com.kauth.domain.service.AdminUserService(
        tenantRepository = tenants,
        userRepository = users,
        sessionRepository = com.kauth.fakes.FakeSessionRepository(),
        passwordHasher = com.kauth.fakes.FakePasswordHasher(),
        auditLog = audit,
        credentialFlowService = stubSelfService(audit),
        collisionCheck =
            com.kauth.domain.service
                .IdentifierCollisionCheck(users),
        usernameGenerator =
            com.kauth.domain.service
                .UsernameGenerator(users),
    )

    private fun stubMfaService(
        tenants: com.kauth.fakes.FakeTenantRepository,
        users: com.kauth.fakes.FakeUserRepository,
        audit: com.kauth.fakes.FakeAuditLogPort,
    ) = com.kauth.domain.service.MfaService(
        mfaRepository = mfaRepository,
        userRepository = users,
        tenantRepository = tenants,
        passwordHasher = com.kauth.fakes.FakePasswordHasher(),
        auditLog = audit,
        passkeys = passkeys,
    )

    private fun io.ktor.server.application.Application.installApp(
        emailLimiter: RateLimiterPort,
        ipLimiter: RateLimiterPort,
        encryptionService: com.kauth.infrastructure.EncryptionService? = signer,
        mfaLimiter: RateLimiterPort = AlwaysAllowLimiter(),
    ) {
        install(ContentNegotiation) { json() }
        install(Authentication) {
            bearer("api-key") {
                realm = "KotAuth REST API"
                authenticate { creds ->
                    if (creds.token.startsWith("kauth_")) ApiKeyPrincipal(rawToken = creds.token) else null
                }
            }
        }
        routing {
            apiRoutes(
                apiKeyService = apiKeyService,
                tenantRepository = tenants,
                roleRepository = roles,
                groupRepository = com.kauth.fakes.FakeGroupRepository(),
                applicationRepository = apps,
                sessionRepository = com.kauth.fakes.FakeSessionRepository(),
                auditLogRepository = com.kauth.fakes.FakeAuditLogRepository(),
                roleGroupService =
                    com.kauth.domain.service.RoleGroupService(
                        roleRepository = roles,
                        groupRepository = com.kauth.fakes.FakeGroupRepository(),
                        tenantRepository = tenants,
                        userRepository = users,
                        applicationRepository = apps,
                        auditLog = audit,
                    ),
                accountService =
                    com.kauth.domain.service.AdminAccountService(
                        tenantRepository = tenants,
                        userRepository = users,
                        auditLog = audit,
                        credentialFlowService = stubSelfService(audit),
                    ),
                adminUserService = stubAdminUserService(tenants, users, audit),
                mfaService = stubMfaService(tenants, users, audit),
                applicationManagementService =
                    com.kauth.domain.service.ApplicationManagementService(
                        applicationRepository = apps,
                        tenantRepository = tenants,
                        passwordHasher = com.kauth.fakes.FakePasswordHasher(),
                        auditLog = audit,
                    ),
                userAttributeService =
                    com.kauth.domain.service.UserAttributeService(
                        userAttributeRepository = com.kauth.fakes.FakeUserAttributeRepository(),
                        userRepository = users,
                    ),
                claimMapperService =
                    com.kauth.infrastructure.CachingClaimMapperService(
                        mapperRepository = com.kauth.fakes.FakeTenantClaimMapperRepository(),
                    ),
                emailOtpService = otpService,
                otpEmailRateLimiter = emailLimiter,
                otpIpRateLimiter = ipLimiter,
                apiWriteRateLimiter = AlwaysAllowLimiter(),
                apiReadRateLimiter = AlwaysAllowLimiter(),
                webhookService =
                    WebhookService(
                        FakeWebhookEndpointRepository(),
                        FakeWebhookDeliveryRepository(),
                        FakeWebhookSender(),
                    ),
                resourceServerService = ResourceServerService(FakeResourceServerRepository(), FakeAuditLogPort()),
                webAuthnService =
                    WebAuthnService(
                        recoveryCodes = com.kauth.fakes.fakeRecoveryCodes(),
                        secondFactorStartLimiter =
                            com.kauth.infrastructure.InMemoryRateLimiter(maxRequests = 1000, windowSeconds = 60),
                        startLimiter =
                            com.kauth.infrastructure.InMemoryRateLimiter(
                                maxRequests = 1000,
                                windowSeconds = 60,
                            ),
                        challenges = webAuthnChallenges,
                        credentialRepository = passkeys,
                        relyingParty = relyingParty,
                        secretKey = "test-secret-key-32chars-long-xxxx",
                        auditLog = audit,
                        userRepository = users,
                    ),
                webAuthnCredentialRepository = passkeys,
                userRepository = users,
                transactionRunner = com.kauth.fakes.FakeTransactionRunner(),
                encryptionService = encryptionService,
                mfaRateLimiter = mfaLimiter,
            )
        }
    }
}
