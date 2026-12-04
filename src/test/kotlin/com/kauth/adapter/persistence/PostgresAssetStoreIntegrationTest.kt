package com.kauth.adapter.persistence

import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.Asset
import com.kauth.domain.model.AssetFormat
import com.kauth.domain.model.AssetSlot
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.TenantId
import com.kauth.infrastructure.DatabaseFactory
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.TestInstance
import org.testcontainers.containers.PostgreSQLContainer
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@Tag("postgres")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PostgresAssetStoreIntegrationTest {
    private lateinit var postgres: PostgreSQLContainer<*>
    private val store = PostgresAssetStore()
    private val apps = PostgresApplicationRepository()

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

    private fun newTenant(): TenantId {
        val slug = "assets-" + UUID.randomUUID().toString().take(8)
        val id =
            transaction {
                TenantsTable.insert {
                    it[TenantsTable.slug] = slug
                    it[TenantsTable.displayName] = slug
                }[TenantsTable.id]
            }
        return TenantId(id)
    }

    private fun newApp(tenant: TenantId): ApplicationId =
        apps
            .create(
                tenantId = tenant,
                clientId = "app-" + UUID.randomUUID().toString().take(8),
                name = "App",
                description = null,
                accessType = "public",
                redirectUris = listOf("https://a.example.com/cb"),
                grantTypes = setOf(GrantType.AUTHORIZATION_CODE),
                clientSecretHash = null,
                audience = null,
            ).id

    private fun asset(
        tenant: TenantId,
        slot: AssetSlot,
        app: ApplicationId? = null,
        hash: String = "a".repeat(64),
        bytes: ByteArray = byteArrayOf(1, 2, 3),
        format: AssetFormat = AssetFormat.PNG,
    ) = Asset(
        tenantId = tenant,
        applicationId = app,
        slot = slot,
        format = format,
        sha256 = hash,
        bytes = bytes,
        width = 10,
        height = 20,
        createdAt = Instant.parse("2026-12-03T10:00:00Z"),
    )

    @Test
    fun `replace then findCurrent returns the new image and the old row is gone`() {
        val t = newTenant()
        store.replace(asset(t, AssetSlot.LOGO, hash = "1".repeat(64), bytes = byteArrayOf(1)))
        val saved =
            store.replace(
                asset(t, AssetSlot.LOGO, hash = "2".repeat(64), bytes = byteArrayOf(9, 8), format = AssetFormat.JPEG),
            )
        assertNotNull(saved.id)

        val current = assertNotNull(store.findCurrent(t, AssetSlot.LOGO, null))
        assertEquals("2".repeat(64), current.sha256)
        assertEquals(AssetFormat.JPEG, current.format)
        assertContentEquals(byteArrayOf(9, 8), current.bytes)
        assertEquals(10, current.width)
        assertEquals(20, current.height)
        assertEquals(1, store.listForTenant(t).size)
        assertNull(store.findByHash(t, "1".repeat(64)))
    }

    @Test
    fun `findByHash is scoped to its workspace`() {
        val a = newTenant()
        val b = newTenant()
        store.replace(asset(a, AssetSlot.LOGO, hash = "c".repeat(64)))
        assertNotNull(store.findByHash(a, "c".repeat(64)))
        assertNull(store.findByHash(b, "c".repeat(64)))
    }

    @Test
    fun `the same image on two apps survives removing one`() {
        val t = newTenant()
        val one = newApp(t)
        val two = newApp(t)
        store.replace(asset(t, AssetSlot.APP_ICON, one, hash = "d".repeat(64)))
        store.replace(asset(t, AssetSlot.APP_ICON, two, hash = "d".repeat(64)))

        store.deleteCurrent(t, AssetSlot.APP_ICON, one)

        assertNull(store.findCurrent(t, AssetSlot.APP_ICON, one))
        assertEquals(two, store.findByHash(t, "d".repeat(64))?.applicationId)
    }

    @Test
    fun `workspace and app slots don't collide`() {
        val t = newTenant()
        val app = newApp(t)
        store.replace(asset(t, AssetSlot.LOGO, hash = "e".repeat(64)))
        store.replace(asset(t, AssetSlot.APP_ICON, app, hash = "f".repeat(64)))

        assertEquals("e".repeat(64), store.findCurrent(t, AssetSlot.LOGO, null)?.sha256)
        assertEquals("f".repeat(64), store.findCurrent(t, AssetSlot.APP_ICON, app)?.sha256)
        assertEquals(2, store.listForTenant(t).size)
    }

    @Test
    fun `deleting the application deletes its icon`() {
        val t = newTenant()
        val app = newApp(t)
        store.replace(asset(t, AssetSlot.APP_ICON, app, hash = "b".repeat(64)))

        transaction { ClientsTable.deleteWhere { ClientsTable.id eq app.value } }

        assertNull(store.findCurrent(t, AssetSlot.APP_ICON, app))
        assertEquals(
            0,
            transaction { AssetsTable.selectAll().where { AssetsTable.tenantId eq t.value }.count() }.toInt(),
        )
    }
}
