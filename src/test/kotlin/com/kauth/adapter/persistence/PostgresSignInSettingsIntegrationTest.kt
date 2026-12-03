package com.kauth.adapter.persistence

import com.kauth.domain.model.BotCheckConfig
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.SignInFlow
import com.kauth.infrastructure.DatabaseFactory
import com.kauth.infrastructure.EncryptionService
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestInstance
import org.testcontainers.containers.PostgreSQLContainer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** V78 and V79 against a real database, plus the application create path for icon and launcher URLs. */
@Tag("postgres")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PostgresSignInSettingsIntegrationTest {
    private lateinit var postgres: PostgreSQLContainer<*>
    private val encryption = EncryptionService("test-secret-key-for-sign-in-settings-it")
    private val tenants = PostgresTenantRepository(encryption)
    private val applications = PostgresApplicationRepository()

    @BeforeAll
    fun startDb() {
        postgres = PostgreSQLContainer("postgres:15-alpine")
        postgres.start()
        DatabaseFactory.init(url = postgres.jdbcUrl, user = postgres.username, password = postgres.password)
    }

    @AfterAll
    fun stopDb() {
        postgres.stop()
    }

    @Test
    fun `a new workspace has identifier-first sign-in and the bot check off`() {
        val tenant = tenants.create("defaults-ws", "Defaults")

        assertEquals(SignInFlow.SINGLE_PAGE, tenant.securityConfig.signInFlow)
        assertEquals(BotCheckConfig(), tenant.botCheck)
    }

    @Test
    fun `identifier-first sign-in and the bot check round-trip, with the secret stored encrypted`() {
        val created = tenants.create("signin-ws", "Sign-in")
        val botCheck =
            BotCheckConfig(enabled = true, siteKey = "site-key-123", secretKey = "secret-456", failOpen = true)

        tenants.update(
            created.copy(
                securityConfig = created.securityConfig.copy(signInFlow = SignInFlow.IDENTIFIER_FIRST),
                botCheck = botCheck,
            ),
        )

        val reloaded = tenants.findBySlug("signin-ws")!!
        assertEquals(SignInFlow.IDENTIFIER_FIRST, reloaded.securityConfig.signInFlow)
        assertEquals(botCheck, reloaded.botCheck)

        val storedSecret =
            transaction {
                TenantsTable
                    .selectAll()
                    .where { TenantsTable.slug eq "signin-ws" }
                    .single()[TenantsTable.botCheckSecretKey]
            }
        assertNotNull(storedSecret)
        assertNotEquals("secret-456", storedSecret)
        assertFalse(storedSecret.contains("secret-456"))
    }

    @Test
    fun `a secret this key can't decrypt reads as unreadable, and saving other settings keeps it`() {
        val created = tenants.create("rotated-ws", "Rotated")
        tenants.update(
            created.copy(botCheck = BotCheckConfig(enabled = true, siteKey = "site", secretKey = "secret-456")),
        )
        // As after KAUTH_SECRET_KEY changed: the stored ciphertext is from another key.
        val foreign = EncryptionService("another-secret-key-for-sign-in-settings").encrypt("secret-456")
        transaction {
            TenantsTable.update({ TenantsTable.slug eq "rotated-ws" }) { it[botCheckSecretKey] = foreign }
        }

        val reloaded = tenants.findBySlug("rotated-ws")!!
        assertNull(reloaded.botCheck.secretKey)
        assertTrue(reloaded.botCheck.secretUnreadable)

        tenants.update(reloaded.copy(displayName = "Rotated again"))
        val stored =
            transaction {
                TenantsTable
                    .selectAll()
                    .where { TenantsTable.slug eq "rotated-ws" }
                    .single()[TenantsTable.botCheckSecretKey]
            }
        assertEquals(foreign, stored, "an unrelated save must not wipe the secret an operator can still recover")
    }

    @Test
    fun `an application created with icon and launcher URLs keeps them`() {
        val master = tenants.findBySlug("master")!!

        val app =
            applications.create(
                tenantId = master.id,
                clientId = "launcher-it-app",
                name = "Launcher",
                description = null,
                accessType = "public",
                redirectUris = listOf("https://app.example.com/cb"),
                grantTypes = setOf(GrantType.AUTHORIZATION_CODE),
                clientSecretHash = null,
                audience = null,
                launcherUrl = "https://app.example.com/",
                iconUrl = "https://cdn.example.com/icon.svg",
            )

        val reloaded = applications.findById(app.id)!!
        assertEquals("https://app.example.com/", reloaded.launcherUrl)
        assertEquals("https://cdn.example.com/icon.svg", reloaded.iconUrl)
    }
}
