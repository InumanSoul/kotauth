package com.kauth.domain.service

import com.kauth.config.StaticSocialProviderResolver
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.IdentityProvider
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.NameFormat
import com.kauth.domain.model.ProviderKey
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.port.SocialUserProfile
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeIdentityProviderRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakeSessionRepository
import com.kauth.fakes.FakeSocialAccountRepository
import com.kauth.fakes.FakeSocialProviderPort
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeTokenPort
import com.kauth.fakes.FakeUserRepository
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Unit tests for [SocialLoginService].
 *
 * Covers: buildRedirectUrl, handleCallback, completeSocialRegistration.
 * All provider HTTP calls replaced by FakeSocialProviderPort.
 */
class SocialLoginServiceTest {
    private val idpRepo = FakeIdentityProviderRepository()
    private val socialAccounts = FakeSocialAccountRepository()
    private val users = FakeUserRepository()
    private val tenants = FakeTenantRepository()
    private val sessions = FakeSessionRepository()
    private val tokens = FakeTokenPort()
    private val hasher = FakePasswordHasher()
    private val auditLog = FakeAuditLogPort()
    private val googleAdapter = FakeSocialProviderPort(ProviderKey.GOOGLE)
    private val githubAdapter = FakeSocialProviderPort(ProviderKey.GITHUB)

    private val svc =
        SocialLoginService(
            identityProviderRepository = idpRepo,
            socialAccountRepository = socialAccounts,
            userRepository = users,
            tenantRepository = tenants,
            passwordHasher = hasher,
            auditLog = auditLog,
            providerResolver =
                StaticSocialProviderResolver(
                    mapOf(
                        ProviderKey.GOOGLE to googleAdapter,
                        ProviderKey.GITHUB to githubAdapter,
                    ),
                ),
            collisionCheck = IdentifierCollisionCheck(users),
        )

    private val tenant =
        Tenant(
            id = TenantId(1),
            slug = "acme",
            displayName = "Acme Corp",
            issuerUrl = null,
            registrationEnabled = true,
        )

    private val googleIdp =
        IdentityProvider(
            tenantId = TenantId(1),
            provider = ProviderKey.GOOGLE,
            clientId = "google-client-id",
            clientSecret = "google-secret",
            enabled = true,
        )

    private val alice
        get() =
            User(
                id = UserId(10),
                tenantId = TenantId(1),
                username = "alice",
                email = "alice@example.com",
                fullName = "Alice Test",
                passwordHash = hasher.hash("pass"),
                emailVerified = true,
                enabled = true,
            )

    private val disabledUser
        get() =
            User(
                id = UserId(11),
                tenantId = TenantId(1),
                username = "disabled",
                email = "disabled@example.com",
                fullName = "Disabled",
                passwordHash = hasher.hash("pass"),
                enabled = false,
            )

    private val googleProfile =
        SocialUserProfile(
            providerUserId = "google-uid-123",
            email = "alice@example.com",
            name = "Alice Google",
            emailVerified = true,
            avatarUrl = "https://avatar.example.com/alice.jpg",
        )

    @BeforeTest
    fun setup() {
        idpRepo.clear()
        socialAccounts.clear()
        users.clear()
        tenants.clear()
        sessions.clear()
        tokens.reset()
        auditLog.clear()
        googleAdapter.clear()
        githubAdapter.clear()
        tenants.add(tenant)
        idpRepo.add(googleIdp)
        users.add(alice)
        users.add(disabledUser)
        googleAdapter.profileToReturn = googleProfile
    }

    // =========================================================================
    // buildRedirectUrl
    // =========================================================================

    @Test
    fun `buildRedirectUrl - tenant not found`() {
        val result = svc.buildRedirectUrl("unknown", ProviderKey.GOOGLE, "state123", "http://localhost")
        assertIs<SocialLoginResult.Failure>(result)
        assertEquals(SocialLoginError.TenantNotFound, result.error)
    }

    @Test
    fun `buildRedirectUrl - provider not configured for tenant`() {
        val result = svc.buildRedirectUrl("acme", ProviderKey.GITHUB, "state123", "http://localhost")
        assertIs<SocialLoginResult.Failure>(result)
        assertEquals(SocialLoginError.ProviderNotConfigured, result.error)
    }

    @Test
    fun `buildRedirectUrl - disabled provider`() {
        idpRepo.add(
            IdentityProvider(
                tenantId = TenantId(1),
                provider = ProviderKey.GITHUB,
                clientId = "gh-id",
                clientSecret = "gh-secret",
                enabled = false,
            ),
        )
        val result = svc.buildRedirectUrl("acme", ProviderKey.GITHUB, "state123", "http://localhost")
        assertIs<SocialLoginResult.Failure>(result)
        assertEquals(SocialLoginError.ProviderNotConfigured, result.error)
    }

    @Test
    fun `buildRedirectUrl - success returns authorization URL`() {
        val result = svc.buildRedirectUrl("acme", ProviderKey.GOOGLE, "state123", "http://localhost")
        assertIs<SocialLoginResult.Success<String>>(result)
        assertTrue(result.value.contains("client_id=google-client-id"))
        assertTrue(result.value.contains("state=state123"))
        assertTrue(result.value.contains("/t/acme/auth/social/google/callback"))
    }

    // =========================================================================
    // handleCallback
    // =========================================================================

    @Test
    fun `handleCallback - tenant not found`() {
        val result = svc.handleCallback("unknown", ProviderKey.GOOGLE, "code", "http://localhost")
        assertIs<SocialLoginResult.Failure>(result)
        assertEquals(SocialLoginError.TenantNotFound, result.error)
    }

    @Test
    fun `handleCallback - provider not configured`() {
        val result = svc.handleCallback("acme", ProviderKey.GITHUB, "code", "http://localhost")
        assertIs<SocialLoginResult.Failure>(result)
        assertEquals(SocialLoginError.ProviderNotConfigured, result.error)
    }

    @Test
    fun `handleCallback - provider exchange fails`() {
        googleAdapter.shouldFail = true
        val result = svc.handleCallback("acme", ProviderKey.GOOGLE, "bad-code", "http://localhost")
        assertIs<SocialLoginResult.Failure>(result)
        assertIs<SocialLoginError.ProviderError>(result.error)
    }

    @Test
    fun `handleCallback - provider returns no email`() {
        googleAdapter.profileToReturn = googleProfile.copy(email = null)
        val result = svc.handleCallback("acme", ProviderKey.GOOGLE, "code", "http://localhost")
        assertIs<SocialLoginResult.Failure>(result)
        assertEquals(SocialLoginError.EmailNotProvided, result.error)
    }

    @Test
    fun `handleCallback - existing user via email match auto-links and signs in without opening a session`() {
        val result = svc.handleCallback("acme", ProviderKey.GOOGLE, "code", "http://localhost", "1.2.3.4")
        assertIs<SocialLoginResult.Success<SocialLoginSuccess>>(result)
        assertEquals("alice", result.value.user.username)
        assertEquals(1, socialAccounts.all().size, "Social account should be auto-linked")
        assertEquals(0, sessions.all().size, "No session before the second factor; the code exchange opens it")
        assertTrue(auditLog.hasEvent(AuditEventType.LOGIN_SUCCESS))
    }

    @Test
    fun `handleCallback - existing user via social account link`() {
        socialAccounts.save(
            com.kauth.domain.model.SocialAccount(
                userId = UserId(10),
                tenantId = TenantId(1),
                provider = ProviderKey.GOOGLE,
                providerUserId = "google-uid-123",
                providerEmail = "alice@example.com",
                providerName = "Alice",
            ),
        )
        val result = svc.handleCallback("acme", ProviderKey.GOOGLE, "code", "http://localhost")
        assertIs<SocialLoginResult.Success<SocialLoginSuccess>>(result)
        assertEquals("alice", result.value.user.username)
    }

    @Test
    fun `handleCallback - disabled user returns UserDisabled`() {
        googleAdapter.profileToReturn =
            googleProfile.copy(email = "disabled@example.com", providerUserId = "google-disabled")
        val result = svc.handleCallback("acme", ProviderKey.GOOGLE, "code", "http://localhost")
        assertIs<SocialLoginResult.Failure>(result)
        assertEquals(SocialLoginError.UserDisabled, result.error)
        assertTrue(auditLog.hasEvent(AuditEventType.LOGIN_FAILED))
    }

    @Test
    fun `handleCallback - no existing user returns NeedsRegistration`() {
        googleAdapter.profileToReturn =
            SocialUserProfile(
                providerUserId = "new-google-uid",
                email = "newuser@example.com",
                name = "New User",
                emailVerified = true,
            )
        val result = svc.handleCallback("acme", ProviderKey.GOOGLE, "code", "http://localhost")
        assertIs<SocialLoginResult.NeedsRegistration>(result)
        assertEquals("newuser@example.com", result.data.email)
        assertEquals("new-google-uid", result.data.providerUserId)
        assertEquals(ProviderKey.GOOGLE, result.data.provider)
    }

    // =========================================================================
    // completeSocialRegistration
    // =========================================================================

    @Test
    fun `completeSocialRegistration - tenant not found`() {
        val result =
            svc.completeSocialRegistration(
                tenantSlug = "unknown",
                provider = ProviderKey.GOOGLE,
                providerUserId = "uid",
                email = "new@example.com",
                providerName = "New",
                avatarUrl = null,
                emailVerified = true,
                chosenUsername = "newuser",
            )
        assertIs<SocialLoginResult.Failure>(result)
        assertEquals(SocialLoginError.TenantNotFound, result.error)
    }

    @Test
    fun `completeSocialRegistration - registration disabled`() {
        tenants.clear()
        tenants.add(tenant.copy(registrationEnabled = false))
        val result =
            svc.completeSocialRegistration(
                tenantSlug = "acme",
                provider = ProviderKey.GOOGLE,
                providerUserId = "uid",
                email = "new@example.com",
                providerName = "New",
                avatarUrl = null,
                emailVerified = true,
                chosenUsername = "newuser",
            )
        assertIs<SocialLoginResult.Failure>(result)
        assertEquals(SocialLoginError.RegistrationDisabled, result.error)
    }

    @Test
    fun `completeSocialRegistration - username too short`() {
        val result =
            svc.completeSocialRegistration(
                tenantSlug = "acme",
                provider = ProviderKey.GOOGLE,
                providerUserId = "uid",
                email = "new@example.com",
                providerName = "New",
                avatarUrl = null,
                emailVerified = true,
                chosenUsername = "ab",
            )
        assertIs<SocialLoginResult.Failure>(result)
        assertIs<SocialLoginError.InvalidUsername>(result.error)
    }

    @Test
    fun `completeSocialRegistration - username with invalid characters`() {
        val result =
            svc.completeSocialRegistration(
                tenantSlug = "acme",
                provider = ProviderKey.GOOGLE,
                providerUserId = "uid",
                email = "new@example.com",
                providerName = "New",
                avatarUrl = null,
                emailVerified = true,
                chosenUsername = "bad user!",
            )
        assertIs<SocialLoginResult.Failure>(result)
        assertIs<SocialLoginError.InvalidUsername>(result.error)
    }

    @Test
    fun `completeSocialRegistration - race condition existing link reuses user`() {
        socialAccounts.save(
            com.kauth.domain.model.SocialAccount(
                userId = UserId(10),
                tenantId = TenantId(1),
                provider = ProviderKey.GOOGLE,
                providerUserId = "race-uid",
                providerEmail = "alice@example.com",
                providerName = "Alice",
            ),
        )
        val result =
            svc.completeSocialRegistration(
                tenantSlug = "acme",
                provider = ProviderKey.GOOGLE,
                providerUserId = "race-uid",
                email = "alice@example.com",
                providerName = "Alice",
                avatarUrl = null,
                emailVerified = true,
                chosenUsername = "newname",
            )
        assertIs<SocialLoginResult.Success<SocialLoginSuccess>>(result)
        assertEquals("alice", result.value.user.username, "Should reuse existing user, not create new")
    }

    @Test
    fun `completeSocialRegistration - race condition email match auto-links`() {
        val result =
            svc.completeSocialRegistration(
                tenantSlug = "acme",
                provider = ProviderKey.GOOGLE,
                providerUserId = "new-uid",
                email = "alice@example.com",
                providerName = "Alice",
                avatarUrl = null,
                emailVerified = true,
                chosenUsername = "newname",
            )
        assertIs<SocialLoginResult.Success<SocialLoginSuccess>>(result)
        assertEquals("alice", result.value.user.username, "Should auto-link to existing user by email")
        assertEquals(1, socialAccounts.all().size)
    }

    @Test
    fun `completeSocialRegistration - username conflict`() {
        val result =
            svc.completeSocialRegistration(
                tenantSlug = "acme",
                provider = ProviderKey.GOOGLE,
                providerUserId = "brand-new-uid",
                email = "brand-new@example.com",
                providerName = "Brand New",
                avatarUrl = null,
                emailVerified = true,
                chosenUsername = "alice", // already taken
            )
        assertIs<SocialLoginResult.Failure>(result)
        assertEquals(SocialLoginError.UsernameConflict, result.error)
    }

    @Test
    fun `completeSocialRegistration - chosen username equal to a different user's email is rejected`() {
        val result =
            svc.completeSocialRegistration(
                tenantSlug = "acme",
                provider = ProviderKey.GOOGLE,
                providerUserId = "brand-new-uid",
                email = "brand-new@example.com",
                providerName = "Brand New",
                avatarUrl = null,
                emailVerified = true,
                // Collides with alice's email, not her username.
                chosenUsername = "alice@example.com",
            )
        assertIs<SocialLoginResult.Failure>(result)
        assertIs<SocialLoginError.InvalidUsername>(result.error)
        assertEquals(null, users.findByEmail(TenantId(1), "brand-new@example.com"), "No account should be created")
    }

    @Test
    fun `completeSocialRegistration - email equal to a different user's username is rejected`() {
        val result =
            svc.completeSocialRegistration(
                tenantSlug = "acme",
                provider = ProviderKey.GOOGLE,
                providerUserId = "brand-new-uid",
                // "alice" is an existing user's username, not their email.
                email = "alice",
                providerName = "Brand New",
                avatarUrl = null,
                emailVerified = true,
                chosenUsername = "brandnewname",
            )
        assertIs<SocialLoginResult.Failure>(result)
        assertIs<SocialLoginError.InvalidUsername>(result.error)
        assertEquals(false, users.existsByUsername(TenantId(1), "brandnewname"), "No account should be created")
    }

    @Test
    fun `completeSocialRegistration - success creates user and social link`() {
        val result =
            svc.completeSocialRegistration(
                tenantSlug = "acme",
                provider = ProviderKey.GOOGLE,
                providerUserId = "new-uid-999",
                email = "brand-new@example.com",
                providerName = "Brand New User",
                avatarUrl = "https://avatar.example.com/new.jpg",
                emailVerified = true,
                chosenUsername = "brandnew",
                ipAddress = "1.2.3.4",
                userAgent = "TestAgent",
            )
        assertIs<SocialLoginResult.Success<SocialLoginSuccess>>(result)
        assertTrue(result.value.isNewUser)
        assertEquals("brandnew", result.value.user.username)
        assertEquals("brand-new@example.com", result.value.user.email)
        assertEquals(true, result.value.user.emailVerified, "Provider-verified email should be trusted")
        val newSocialAccount = socialAccounts.all().find { it.providerUserId == "new-uid-999" }
        assertNotNull(newSocialAccount, "Social account link should be created")
        assertEquals("brandnew", users.findById(newSocialAccount.userId, TenantId(1))?.username)
        assertTrue(auditLog.hasEvent(AuditEventType.LOGIN_SUCCESS))
        assertEquals(0, sessions.all().size, "No session before the second factor; the code exchange opens it")
    }

    private fun completeAs(
        chosenUsername: String = "",
        givenName: String? = null,
        familyName: String? = null,
    ) = svc.completeSocialRegistration(
        tenantSlug = "acme",
        provider = ProviderKey.GOOGLE,
        providerUserId = "named-uid",
        email = "grace@example.com",
        providerName = "Grace H",
        avatarUrl = null,
        emailVerified = true,
        chosenUsername = chosenUsername,
        givenName = givenName,
        familyName = familyName,
    )

    @Test
    fun `completeSocialRegistration - an email workspace assigns an opaque username`() {
        tenants.add(tenant.copy(securityConfig = SecurityConfig(loginIdentifierMode = LoginIdentifierMode.EMAIL)))

        val user = assertIs<SocialLoginResult.Success<SocialLoginSuccess>>(completeAs()).value.user
        assertTrue(Regex("user\\.[a-z2-9]{12}").matches(user.username), user.username)
        assertEquals("Grace H", user.fullName, "the provider's name stands when none is typed")
    }

    @Test
    fun `completeSocialRegistration - first and last name take both parts or neither`() {
        tenants.add(tenant.copy(nameFormat = NameFormat.GIVEN_FAMILY))

        val half = completeAs("grace", givenName = "Grace", familyName = " ")
        assertIs<SocialLoginError.InvalidName>(assertIs<SocialLoginResult.Failure>(half).error)

        val user =
            assertIs<SocialLoginResult.Success<SocialLoginSuccess>>(
                completeAs("grace", "Grace", "Hopper"),
            ).value.user
        assertEquals("Grace Hopper", user.fullName)
        assertEquals("Hopper", user.familyName)
    }

    @Test
    fun `completeSocialRegistration - normalizes a mixed-case chosen username to lowercase`() {
        val result =
            svc.completeSocialRegistration(
                tenantSlug = "acme",
                provider = ProviderKey.GOOGLE,
                providerUserId = "new-uid-1000",
                email = "another-new@example.com",
                providerName = "Another New User",
                avatarUrl = null,
                emailVerified = true,
                chosenUsername = "BrandNew",
                ipAddress = "1.2.3.4",
                userAgent = "TestAgent",
            )
        assertIs<SocialLoginResult.Success<SocialLoginSuccess>>(result)
        assertEquals("brandnew", result.value.user.username)
    }

    @Test
    fun `handleCallback - email matches existing user but provider says unverified rejects link`() {
        googleAdapter.profileToReturn = googleProfile.copy(emailVerified = false, providerUserId = "imposter-uid")
        val result = svc.handleCallback("acme", ProviderKey.GOOGLE, "code", "http://localhost")
        assertIs<SocialLoginResult.Failure>(result)
        assertEquals(SocialLoginError.LinkRequiresEmailVerification, result.error)
        assertEquals(0, socialAccounts.all().size, "No link must be created when provider has not verified the email")
        assertEquals(0, sessions.all().size, "No session must be issued for unverified email collisions")
    }

    @Test
    fun `handleCallback - existing social link still works even if provider reports unverified`() {
        socialAccounts.save(
            com.kauth.domain.model.SocialAccount(
                userId = UserId(10),
                tenantId = TenantId(1),
                provider = ProviderKey.GOOGLE,
                providerUserId = "google-uid-123",
                providerEmail = "alice@example.com",
                providerName = "Alice",
            ),
        )
        googleAdapter.profileToReturn = googleProfile.copy(emailVerified = false)
        val result = svc.handleCallback("acme", ProviderKey.GOOGLE, "code", "http://localhost")
        assertIs<SocialLoginResult.Success<SocialLoginSuccess>>(result)
        assertEquals("alice", result.value.user.username)
    }

    @Test
    fun `completeSocialRegistration - email matches existing user but emailVerified is false rejects link`() {
        val result =
            svc.completeSocialRegistration(
                tenantSlug = "acme",
                provider = ProviderKey.GOOGLE,
                providerUserId = "imposter-uid",
                email = "alice@example.com",
                providerName = "Imposter",
                avatarUrl = null,
                emailVerified = false,
                chosenUsername = "imposter",
            )
        assertIs<SocialLoginResult.Failure>(result)
        assertEquals(SocialLoginError.LinkRequiresEmailVerification, result.error)
        assertEquals(0, socialAccounts.all().size, "No link must be created for unverified email collisions")
    }

    @Test
    fun `completeSocialRegistration - unverified email propagated`() {
        val result =
            svc.completeSocialRegistration(
                tenantSlug = "acme",
                provider = ProviderKey.GOOGLE,
                providerUserId = "unverified-uid",
                email = "unverified@example.com",
                providerName = "Unverified",
                avatarUrl = null,
                emailVerified = false,
                chosenUsername = "unverified_user",
            )
        assertIs<SocialLoginResult.Success<SocialLoginSuccess>>(result)
        assertEquals(false, result.value.user.emailVerified, "Unverified email should not be marked as verified")
    }
}
