package com.kauth.fakes

import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.ResourceServer
import com.kauth.domain.model.ResourceServerId
import com.kauth.domain.model.TenantId
import java.time.Instant
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FakeResourceServerRepositoryTest {
    private val tenantId = TenantId(1)
    private val repo = FakeResourceServerRepository()

    @BeforeTest
    fun reset() = repo.clear()

    @Test
    fun `scopes round-trip through seed and findByIdentifier`() {
        repo.seed(
            ResourceServer(
                id = ResourceServerId(1),
                tenantId = tenantId,
                identifier = "https://api.example.com",
                name = "Example API",
                description = null,
                enabled = true,
                scopes = listOf("read:invoices", "write:invoices"),
                createdAt = Instant.now(),
            ),
        )
        val fetched = repo.findByIdentifier(tenantId, "https://api.example.com")
        assertEquals(listOf("read:invoices", "write:invoices"), fetched?.scopes)
        assertEquals(ResourceServerId(1), fetched?.id)
    }

    @Test
    fun `an authorized API with no allowed scopes has no findAllowedScopes entry, as in Postgres`() {
        val client = ApplicationId(7)
        val bare = repo.seed(ResourceServer(tenantId = tenantId, identifier = "https://bare", name = "Bare"))
        val rs =
            repo.seed(
                ResourceServer(tenantId = tenantId, identifier = "https://rs", name = "Rs", scopes = listOf("a")),
            )
        repo.registerClient(client, tenantId)
        repo.setAuthorizedResources(client, listOf(bare.id!!, rs.id!!))
        repo.setAllowedScopes(client, rs.id!!, emptySet())

        val allowed = repo.findAllowedScopes(client)
        assertNull(allowed[bare.id!!])
        assertNull(allowed[rs.id!!])
    }
}
