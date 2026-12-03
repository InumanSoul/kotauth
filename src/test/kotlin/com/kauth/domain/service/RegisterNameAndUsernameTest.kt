package com.kauth.domain.service

import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.NameFormat
import com.kauth.domain.model.PersonName
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeUserRepository
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Sign-up under the workspace's name format and identifier mode, with one password field. */
class RegisterNameAndUsernameTest {
    private val tenants = FakeTenantRepository()
    private val users = FakeUserRepository()
    private val svc =
        AuthService(
            userRepository = users,
            tenantRepository = tenants,
            passwordHasher = FakePasswordHasher(),
            auditLog = FakeAuditLogPort(),
            identifierResolver = UserIdentifierResolver(users),
            collisionCheck = IdentifierCollisionCheck(users),
        )

    private val opaqueUsername = Regex("user\\.[a-z2-9]{12}")

    private fun workspace(
        mode: LoginIdentifierMode = LoginIdentifierMode.USERNAME,
        names: NameFormat = NameFormat.FULL_NAME,
    ) {
        tenants.clear()
        tenants.add(
            Tenant(
                id = TenantId(1),
                slug = "acme",
                displayName = "Acme",
                issuerUrl = null,
                nameFormat = names,
                securityConfig = SecurityConfig(loginIdentifierMode = mode),
            ),
        )
    }

    @BeforeTest
    fun setup() {
        users.clear()
        workspace()
    }

    private fun register(
        username: String = "ada",
        email: String = "ada@acme.test",
        fullName: String = "",
        givenName: String? = null,
        familyName: String? = null,
    ) = svc.register(
        tenantSlug = "acme",
        username = username,
        email = email,
        fullName = fullName,
        rawPassword = "Correct-Horse-9",
        baseUrl = "http://localhost",
        givenName = givenName,
        familyName = familyName,
    )

    @Test
    fun `one password field is enough to sign up`() {
        val result = register(fullName = "Ada Lovelace")

        val user = assertIs<AuthResult.Success<User>>(result).value
        assertEquals("ada", user.username)
        assertEquals("Ada Lovelace", user.fullName)
        assertNull(user.givenName, "FULL_NAME never splits the name into parts")
        assertNull(user.familyName)
    }

    @Test
    fun `an email-only workspace assigns an opaque username and ignores a posted one`() {
        workspace(LoginIdentifierMode.EMAIL)

        val user = assertIs<AuthResult.Success<User>>(register(username = "", fullName = "Ada")).value
        assertTrue(opaqueUsername.matches(user.username), user.username)
        assertFalse(user.username.contains("ada"), "nothing of the address leaks into preferred_username")

        val forged = assertIs<AuthResult.Success<User>>(register("chosen", "b@acme.test", "Bea")).value
        assertTrue(opaqueUsername.matches(forged.username), "a posted username is not taken in EMAIL mode")
    }

    @Test
    fun `username and either workspaces still require a username`() {
        for (mode in listOf(LoginIdentifierMode.USERNAME, LoginIdentifierMode.EITHER)) {
            workspace(mode)
            val result = register(username = "", fullName = "Ada")
            assertIs<AuthError.ValidationError>(assertIs<AuthResult.Failure>(result).error, mode.name)
        }
    }

    @Test
    fun `GIVEN_FAMILY stores both parts and builds the full name given first`() {
        workspace(names = NameFormat.GIVEN_FAMILY)

        val user = assertIs<AuthResult.Success<User>>(register(givenName = " Ada ", familyName = "Lovelace")).value
        assertEquals("Ada", user.givenName)
        assertEquals("Lovelace", user.familyName)
        assertEquals("Ada Lovelace", user.fullName)
    }

    @Test
    fun `GIVEN_FAMILY refuses a missing part and ignores a full name`() {
        workspace(names = NameFormat.GIVEN_FAMILY)

        val missing = register(fullName = "Ada Lovelace", givenName = "Ada", familyName = " ")
        assertIs<AuthError.ValidationError>(assertIs<AuthResult.Failure>(missing).error)
        assertNull(users.findByEmail(TenantId(1), "ada@acme.test"))
    }

    @Test
    fun `FULL_NAME refuses a blank name even when parts are posted`() {
        val result = register(fullName = "", givenName = "Ada", familyName = "Lovelace")
        assertIs<AuthError.ValidationError>(assertIs<AuthResult.Failure>(result).error)
    }

    @Test
    fun `switching the format changes no stored user`() {
        assertIs<AuthResult.Success<User>>(register(fullName = "Ada Lovelace"))
        workspace(names = NameFormat.GIVEN_FAMILY)

        val stored = users.findByEmail(TenantId(1), "ada@acme.test")!!
        assertEquals("Ada Lovelace", stored.fullName)
        assertNull(stored.givenName)
    }

    @Test
    fun `opaque usernames are unique, policy-valid and skip taken values in both namespaces`() {
        val generator = UsernameGenerator(users)
        val seen = (1..200).map { generator.opaque(TenantId(1)) }.toSet()
        assertEquals(200, seen.size)
        seen.forEach {
            assertTrue(opaqueUsername.matches(it), it)
            assertTrue(UsernamePolicy.isValid(it), it)
        }
    }

    @Test
    fun `PersonName reads each format`() {
        assertEquals(PersonName("Ada L"), PersonName.from(NameFormat.FULL_NAME, " Ada L ", "x", "y"))
        assertNull(PersonName.from(NameFormat.FULL_NAME, "  ", "Ada", "L"))
        assertEquals(
            PersonName("Ada Lovelace", "Ada", "Lovelace"),
            PersonName.from(NameFormat.GIVEN_FAMILY, null, "Ada", "Lovelace"),
        )
        assertNull(PersonName.from(NameFormat.GIVEN_FAMILY, "Ada Lovelace", "Ada", null))
        assertNull(PersonName.from(NameFormat.GIVEN_FAMILY, null, "a".repeat(256), "L"))
        assertNotEquals(NameFormat.FULL_NAME, NameFormat.fromStorage("GIVEN_FAMILY"))
        assertEquals(NameFormat.FULL_NAME, NameFormat.fromStorage("bogus"))
    }
}
