package com.kauth.adapter.persistence

import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.PasswordResetToken
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TokenPurpose
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.infrastructure.DatabaseFactory
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestInstance
import org.testcontainers.containers.PostgreSQLContainer
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** V76 against a real database: the application an invite token was sent for. */
@Tag("postgres")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PostgresPasswordResetTokenRepositoryIntegrationTest {
    private lateinit var postgres: PostgreSQLContainer<*>
    private val tokens = PostgresPasswordResetTokenRepository()
    private val apps = PostgresApplicationRepository()
    private val users = PostgresUserRepository()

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

    private fun master(): TenantId =
        TenantId(
            transaction {
                TenantsTable.selectAll().where { TenantsTable.slug eq "master" }.single()[TenantsTable.id]
            },
        )

    private fun app(clientId: String): ApplicationId =
        apps
            .create(
                tenantId = master(),
                clientId = clientId,
                name = clientId,
                description = null,
                accessType = "public",
                redirectUris = listOf("https://$clientId.example.com/cb"),
                grantTypes = setOf(GrantType.AUTHORIZATION_CODE),
                clientSecretHash = null,
                audience = null,
            ).id

    private fun user(name: String): UserId =
        users
            .save(
                User(
                    tenantId = master(),
                    username = name,
                    email = "$name@example.com",
                    fullName = name,
                    passwordHash = "x",
                ),
            ).id!!

    private fun invite(
        userId: UserId,
        hash: String,
        applicationId: ApplicationId?,
        createdAt: Instant = Instant.now(),
        expiresAt: Instant = Instant.now().plusSeconds(3600),
    ) = tokens.create(
        PasswordResetToken(
            userId = userId,
            tenantId = master(),
            tokenHash = hash,
            expiresAt = expiresAt,
            purpose = TokenPurpose.INVITE,
            applicationId = applicationId,
            createdAt = createdAt,
        ),
    )

    @Test
    fun `an invite token keeps the application it was sent for`() {
        val appId = app("invite-app")
        val userId = user("invite-app-user")
        invite(userId, "a".repeat(64), appId)

        assertEquals(appId, tokens.findByTokenHash("a".repeat(64))!!.applicationId)
    }

    @Test
    fun `the newest invite is found per user, expired or not`() {
        val appId = app("invite-active")
        val userId = user("invite-active-user")
        invite(userId, "b".repeat(64), null, createdAt = Instant.now().minusSeconds(60))
        invite(userId, "c".repeat(64), appId, expiresAt = Instant.now().minusSeconds(1))

        val latest = tokens.findLatestByUserAndPurpose(userId, master(), TokenPurpose.INVITE)!!
        assertEquals("c".repeat(64), latest.tokenHash)
        assertNull(tokens.findLatestByUserAndPurpose(userId, master(), TokenPurpose.PASSWORD_RESET))
        assertNull(tokens.findLatestByUserAndPurpose(userId, TenantId(999), TokenPurpose.INVITE))
    }

    @Test
    fun `deleting the application clears it from the invite`() {
        val appId = app("invite-deleted")
        val userId = user("invite-deleted-user")
        invite(userId, "d".repeat(64), appId)

        transaction { exec("DELETE FROM clients WHERE id = ${appId.value}") }

        assertNull(tokens.findByTokenHash("d".repeat(64))!!.applicationId)
    }
}
