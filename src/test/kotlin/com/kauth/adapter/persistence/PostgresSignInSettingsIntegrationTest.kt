package com.kauth.adapter.persistence

import com.kauth.domain.model.BotCheckConfig
import com.kauth.domain.model.GrantType
import com.kauth.infrastructure.DatabaseFactory
import com.kauth.infrastructure.EncryptionService
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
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

        assertFalse(tenant.securityConfig.identifierFirstLogin)
        assertEquals(BotCheckConfig(), tenant.botCheck)
    }

    @Test
    fun `identifier-first sign-in and the bot check round-trip, with the secret stored encrypted`() {
        val created = tenants.create("signin-ws", "Sign-in")
        val botCheck =
            BotCheckConfig(enabled = true, siteKey = "site-key-123", secretKey = "secret-456", failOpen = true)

        tenants.update(
            created.copy(
                securityConfig = created.securityConfig.copy(identifierFirstLogin = true),
                botCheck = botCheck,
            ),
        )

        val reloaded = tenants.findBySlug("signin-ws")!!
        assertTrue(reloaded.securityConfig.identifierFirstLogin)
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
