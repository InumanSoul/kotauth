package com.kauth.domain.service

import com.kauth.domain.model.ApiKey
import com.kauth.domain.model.ApiScope
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.fakes.FakeApiKeyRepository
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeTenantRepository
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ApiKeyBootstrapServiceTest {
    private val apiKeys = FakeApiKeyRepository()
    private val tenants = FakeTenantRepository()
    private val audit = FakeAuditLogPort()
    private val service = ApiKeyBootstrapService(apiKeys, tenants, audit)

    // Named from the registry rather than spelled out: the vendor ids live in one package.
    private val nonDefaultDialect =
        com.kauth.adapter.web.scim.scimDialects
            .last()
            .id

    private lateinit var tenant: Tenant

    @BeforeTest
    fun setUp() {
        apiKeys.clear()
        tenants.clear()
        tenant = tenants.add(Tenant(id = TenantId(0), slug = "zion", displayName = "Zion", issuerUrl = null))
    }

    @Test
    fun `creates a new key when none exists for the (tenant, name) pair`() {
        val result =
            service.ensureBootstrapped(
                listOf(
                    ApiKeyBootstrapService.Entry(
                        tenantSlug = "zion",
                        name = "zion-public-bff",
                        scopes = listOf(ApiScope.AUTH_SEND_OTP, ApiScope.AUTH_VERIFY_OTP),
                        keyHash = "hash-v1",
                    ),
                ),
            )

        assertTrue(result is ApiKeyBootstrapService.Result.Provisioned)
        assertEquals(ApiKeyBootstrapService.Action.CREATED, result.applied.single().action)
        val saved = apiKeys.findByTenantAndName(tenant.id, "zion-public-bff")!!
        assertEquals("hash-v1", saved.keyHash)
        assertEquals("zion-public-bff", saved.bootstrapName)
        assertTrue(saved.enabled)
    }

    @Test
    fun `re-running with the same hash is a no-op`() {
        val entry =
            ApiKeyBootstrapService.Entry(
                tenantSlug = "zion",
                name = "zion-public-bff",
                scopes = listOf(ApiScope.AUTH_SEND_OTP),
                keyHash = "hash-v1",
            )
        service.ensureBootstrapped(listOf(entry))
        val again = service.ensureBootstrapped(listOf(entry))

        assertTrue(again is ApiKeyBootstrapService.Result.Provisioned)
        assertEquals(ApiKeyBootstrapService.Action.UNCHANGED, again.applied.single().action)
    }

    @Test
    fun `rotates the hash in place when value changes`() {
        service.ensureBootstrapped(
            listOf(
                ApiKeyBootstrapService.Entry(
                    tenantSlug = "zion",
                    name = "zion-public-bff",
                    scopes = listOf(ApiScope.AUTH_SEND_OTP),
                    keyHash = "hash-v1",
                ),
            ),
        )
        val rotated =
            service.ensureBootstrapped(
                listOf(
                    ApiKeyBootstrapService.Entry(
                        tenantSlug = "zion",
                        name = "zion-public-bff",
                        scopes = listOf(ApiScope.AUTH_SEND_OTP),
                        keyHash = "hash-v2",
                    ),
                ),
            )

        assertTrue(rotated is ApiKeyBootstrapService.Result.Provisioned)
        assertEquals(ApiKeyBootstrapService.Action.UPDATED, rotated.applied.single().action)
        assertEquals("hash-v2", apiKeys.findByTenantAndName(tenant.id, "zion-public-bff")!!.keyHash)
    }

    @Test
    fun `re-enables a previously revoked bootstrap key on rerun`() {
        val saved =
            apiKeys.save(
                ApiKey(
                    tenantId = tenant.id,
                    name = "zion-public-bff",
                    keyPrefix = "kauth_zion",
                    keyHash = "hash-v1",
                    scopes = listOf(ApiScope.AUTH_SEND_OTP),
                    enabled = false,
                    bootstrapName = "zion-public-bff",
                ),
            )
        val result =
            service.ensureBootstrapped(
                listOf(
                    ApiKeyBootstrapService.Entry(
                        tenantSlug = "zion",
                        name = "zion-public-bff",
                        scopes = listOf(ApiScope.AUTH_SEND_OTP),
                        keyHash = "hash-v1",
                    ),
                ),
            )

        assertTrue(result is ApiKeyBootstrapService.Result.Provisioned)
        assertEquals(ApiKeyBootstrapService.Action.UPDATED, result.applied.single().action)
        assertTrue(apiKeys.findById(saved.id!!, tenant.id)!!.enabled)
    }

    private fun awaiting(
        slug: String,
        name: String = "$slug-provisioner",
    ) = ApiKeyBootstrapService.Entry(
        tenantSlug = slug,
        name = name,
        scopes = listOf(ApiScope.WORKSPACE_WRITE),
        keyHash = "hash-$name",
        awaitTenant = true,
    )

    @Test
    fun `an awaitTenant entry for a missing workspace is held instead of failing`() {
        val result = service.ensureBootstrapped(listOf(awaiting("orders")))

        assertTrue(result is ApiKeyBootstrapService.Result.Provisioned)
        assertEquals(ApiKeyBootstrapService.Action.PENDING, result.applied.single().action)
        assertEquals(listOf("orders"), service.pendingEntries.map { it.tenantSlug })
    }

    @Test
    fun `an awaitTenant entry for an existing workspace is applied at once`() {
        val result = service.ensureBootstrapped(listOf(awaiting("zion")))

        assertTrue(result is ApiKeyBootstrapService.Result.Provisioned)
        assertEquals(ApiKeyBootstrapService.Action.CREATED, result.applied.single().action)
        assertTrue(service.pendingEntries.isEmpty())
    }

    @Test
    fun `held entries are applied when their workspace is created, and only theirs`() {
        service.ensureBootstrapped(listOf(awaiting("orders"), awaiting("billing")))
        val orders = tenants.create(slug = "orders", displayName = "Orders", issuerUrl = null)

        val outcomes = service.applyPendingFor(orders)

        assertEquals(listOf("orders-provisioner"), outcomes.map { it.name })
        assertEquals(ApiKeyBootstrapService.Action.CREATED, outcomes.single().action)
        val key = apiKeys.findByTenantAndName(orders.id, "orders-provisioner")!!
        assertEquals("hash-orders-provisioner", key.keyHash)
        assertEquals(listOf(ApiScope.WORKSPACE_WRITE), key.scopes)
        // Applying again is a no-op.
        assertEquals(ApiKeyBootstrapService.Action.UNCHANGED, service.applyPendingFor(orders).single().action)
    }

    @Test
    fun `a bad entry anywhere in the list fails before any key is written`() {
        val result =
            service.ensureBootstrapped(
                listOf(
                    ApiKeyBootstrapService.Entry("zion", "good", listOf(ApiScope.AUTH_SEND_OTP), "h1"),
                    ApiKeyBootstrapService.Entry("zion", "bad", listOf("not:a-scope"), "h2"),
                ),
            )

        assertTrue(result is ApiKeyBootstrapService.Result.Failure)
        assertEquals(null, apiKeys.findByTenantAndName(tenant.id, "good"))
    }

    @Test
    fun `fails fast on unknown tenant slug`() {
        val result =
            service.ensureBootstrapped(
                listOf(
                    ApiKeyBootstrapService.Entry(
                        tenantSlug = "unknown",
                        name = "x",
                        scopes = listOf(ApiScope.AUTH_SEND_OTP),
                        keyHash = "h",
                    ),
                ),
            )
        assertTrue(result is ApiKeyBootstrapService.Result.Failure)
    }

    @Test
    fun `default keyPrefix fits the 16-char column ceiling for any tenant slug`() {
        val veryLong = "very-long-brokerage-name-12345"
        tenants.add(Tenant(id = TenantId(0), slug = veryLong, displayName = "X", issuerUrl = null))
        val result =
            service.ensureBootstrapped(
                listOf(
                    ApiKeyBootstrapService.Entry(
                        tenantSlug = veryLong,
                        name = "bff",
                        scopes = listOf(ApiScope.AUTH_SEND_OTP),
                        keyHash = "h",
                    ),
                ),
            )
        assertTrue(result is ApiKeyBootstrapService.Result.Provisioned)
        val saved = apiKeys.findByTenantAndName(tenants.findBySlug(veryLong)!!.id, "bff")!!
        assertTrue(saved.keyPrefix.length <= 16, "keyPrefix '${saved.keyPrefix}' must fit varchar(16)")
    }

    @Test
    fun `fails fast on unknown scope`() {
        val result =
            service.ensureBootstrapped(
                listOf(
                    ApiKeyBootstrapService.Entry(
                        tenantSlug = "zion",
                        name = "x",
                        scopes = listOf("does-not-exist"),
                        keyHash = "h",
                    ),
                ),
            )
        assertTrue(result is ApiKeyBootstrapService.Result.Failure)
    }

    @Test
    fun `provisions a key with the SCIM dialect the entry names`() {
        service.ensureBootstrapped(
            listOf(
                ApiKeyBootstrapService.Entry(
                    tenantSlug = "zion",
                    name = "zion-scim",
                    scopes = listOf(ApiScope.SCIM),
                    keyHash = "hash-v1",
                    scimDialect = nonDefaultDialect,
                ),
            ),
        )

        assertEquals(nonDefaultDialect, apiKeys.findByTenantAndName(tenant.id, "zion-scim")!!.scimDialect)
    }

    @Test
    fun `an entry naming no dialect leaves the key on the RFC default`() {
        service.ensureBootstrapped(
            listOf(
                ApiKeyBootstrapService.Entry(
                    tenantSlug = "zion",
                    name = "zion-scim",
                    scopes = listOf(ApiScope.SCIM),
                    keyHash = "hash-v1",
                ),
            ),
        )

        assertEquals(ApiKey.DEFAULT_SCIM_DIALECT, apiKeys.findByTenantAndName(tenant.id, "zion-scim")!!.scimDialect)
    }

    @Test
    fun `a changed dialect is re-applied to an existing bootstrapped key`() {
        val entry =
            ApiKeyBootstrapService.Entry(
                tenantSlug = "zion",
                name = "zion-scim",
                scopes = listOf(ApiScope.SCIM),
                keyHash = "hash-v1",
            )
        service.ensureBootstrapped(listOf(entry))

        val restarted = service.ensureBootstrapped(listOf(entry.copy(scimDialect = nonDefaultDialect)))

        assertTrue(restarted is ApiKeyBootstrapService.Result.Provisioned)
        assertEquals(ApiKeyBootstrapService.Action.UPDATED, restarted.applied.single().action)
        assertEquals(nonDefaultDialect, apiKeys.findByTenantAndName(tenant.id, "zion-scim")!!.scimDialect)
    }

    @Test
    fun `dropping the dialect from the entry restores the default on the next boot`() {
        val entry =
            ApiKeyBootstrapService.Entry(
                tenantSlug = "zion",
                name = "zion-scim",
                scopes = listOf(ApiScope.SCIM),
                keyHash = "hash-v1",
                scimDialect = nonDefaultDialect,
            )
        service.ensureBootstrapped(listOf(entry))

        service.ensureBootstrapped(listOf(entry.copy(scimDialect = null)))

        assertEquals(ApiKey.DEFAULT_SCIM_DIALECT, apiKeys.findByTenantAndName(tenant.id, "zion-scim")!!.scimDialect)
    }

    private fun provisioner(hash: String = "hash-v1") =
        ApiKeyBootstrapService.Entry(
            tenantSlug = "zion",
            name = "tmp-provisioner",
            scopes = listOf(ApiScope.AUTH_SEND_OTP),
            keyHash = hash,
        )

    @Test
    fun `removing an entry revokes its key and hands it back to the console`() {
        service.ensureBootstrapped(listOf(provisioner()))

        val result = service.ensureBootstrapped(emptyList())

        assertTrue(result is ApiKeyBootstrapService.Result.Provisioned)
        val outcome = result.applied.single()
        assertEquals(ApiKeyBootstrapService.Action.REVOKED, outcome.action)
        assertEquals("zion" to "tmp-provisioner", outcome.tenantSlug to outcome.name)
        val key = apiKeys.findByTenantAndName(tenant.id, "tmp-provisioner")!!
        assertEquals(false, key.enabled)
        assertEquals(null, key.bootstrapName, "A key the env no longer manages must not stay env-locked")
    }

    @Test
    fun `a revoked key is reported once, not on every later start`() {
        service.ensureBootstrapped(listOf(provisioner()))
        service.ensureBootstrapped(emptyList())

        val again = service.ensureBootstrapped(emptyList())

        assertTrue(again is ApiKeyBootstrapService.Result.Provisioned)
        assertTrue(again.applied.isEmpty())
    }

    @Test
    fun `restoring a removed entry enables the key again`() {
        service.ensureBootstrapped(listOf(provisioner()))
        service.ensureBootstrapped(emptyList())

        val result = service.ensureBootstrapped(listOf(provisioner()))

        assertTrue(result is ApiKeyBootstrapService.Result.Provisioned)
        assertEquals(ApiKeyBootstrapService.Action.UPDATED, result.applied.single().action)
        val key = apiKeys.findByTenantAndName(tenant.id, "tmp-provisioner")!!
        assertTrue(key.enabled)
        assertEquals("tmp-provisioner", key.bootstrapName)
    }

    @Test
    fun `keys still listed, and keys created in the console, are left alone`() {
        val kept =
            ApiKeyBootstrapService.Entry(
                tenantSlug = "zion",
                name = "kept",
                scopes = listOf(ApiScope.AUTH_SEND_OTP),
                keyHash = "hash-kept",
            )
        service.ensureBootstrapped(listOf(kept, provisioner()))
        apiKeys.save(
            ApiKey(
                tenantId = tenant.id,
                name = "console-key",
                keyPrefix = "kauth_console",
                keyHash = "hash-console",
                scopes = listOf(ApiScope.AUTH_SEND_OTP),
                enabled = true,
            ),
        )

        val result = service.ensureBootstrapped(listOf(kept))

        assertTrue(result is ApiKeyBootstrapService.Result.Provisioned)
        assertEquals(
            mapOf(
                "kept" to ApiKeyBootstrapService.Action.UNCHANGED,
                "tmp-provisioner" to ApiKeyBootstrapService.Action.REVOKED,
            ),
            result.applied.associate { it.name to it.action },
        )
        assertTrue(apiKeys.findByTenantAndName(tenant.id, "kept")!!.enabled)
        assertTrue(apiKeys.findByTenantAndName(tenant.id, "console-key")!!.enabled)
    }

    @Test
    fun `an invalid list revokes nothing`() {
        service.ensureBootstrapped(listOf(provisioner()))

        val result = service.ensureBootstrapped(listOf(provisioner().copy(name = "typo", tenantSlug = "nope")))

        assertTrue(result is ApiKeyBootstrapService.Result.Failure)
        assertTrue(apiKeys.findByTenantAndName(tenant.id, "tmp-provisioner")!!.enabled)
    }

    @Test
    fun `boot-time create, rotate and removal are audited as bootstrap with no actor and no hash`() {
        val entry =
            ApiKeyBootstrapService.Entry(
                tenantSlug = "zion",
                name = "zion-bff",
                scopes = listOf(ApiScope.AUTH_SEND_OTP),
                keyHash = "hash-v1",
            )
        service.ensureBootstrapped(listOf(entry))
        service.ensureBootstrapped(listOf(entry))
        service.ensureBootstrapped(listOf(entry.copy(keyHash = "hash-v2")))
        service.ensureBootstrapped(emptyList())

        assertEquals(
            listOf(
                com.kauth.domain.model.AuditEventType.ADMIN_API_KEY_CREATED,
                com.kauth.domain.model.AuditEventType.ADMIN_API_KEY_UPDATED,
                com.kauth.domain.model.AuditEventType.ADMIN_API_KEY_REVOKED,
            ),
            audit.events.map { it.eventType },
        )
        val keyId = apiKeys.findByTenantAndName(tenant.id, "zion-bff")!!.id.toString()
        audit.events.forEach {
            assertEquals("bootstrap", it.details["source"])
            assertEquals("zion-bff", it.details["keyName"])
            assertEquals(keyId, it.details["keyId"], "${it.eventType}")
            assertTrue(it.details["apiKeyId"] == null && it.details["apiKeyName"] == null && it.userId == null)
            assertTrue(it.details.values.none { v -> v.contains("hash-v") })
        }
    }
}
