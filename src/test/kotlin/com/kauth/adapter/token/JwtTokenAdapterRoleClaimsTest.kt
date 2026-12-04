package com.kauth.adapter.token

import com.auth0.jwt.JWT
import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleId
import com.kauth.domain.model.RoleScope
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantKey
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.fakes.FakeTenantKeyRepository
import com.kauth.infrastructure.KeyGenerator
import java.util.Base64
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

/** `realm_access` carries workspace roles; `resource_access` only the issuing application's own roles. */
class JwtTokenAdapterRoleClaimsTest {
    private val keyRepo = FakeTenantKeyRepository()
    private val adapter = JwtTokenAdapter(baseUrl = "http://localhost:8080", tenantKeyRepository = keyRepo)
    private val keyPair = KeyGenerator.generateRsaKeyPair("roles-key")
    private val tenant = Tenant(id = TenantId(1), slug = "acme", displayName = "Acme", issuerUrl = null)

    private val user =
        User(
            id = UserId(7),
            tenantId = TenantId(1),
            username = "alice",
            email = "alice@acme.test",
            fullName = "Alice",
            passwordHash = "x",
        )

    private fun app(
        id: Int,
        clientId: String,
    ) = Application(
        id = ApplicationId(id),
        tenantId = TenantId(1),
        clientId = clientId,
        name = clientId,
        description = null,
        accessType = AccessType.PUBLIC,
        enabled = true,
        redirectUris = listOf("https://acme.test/cb"),
    )

    private val billing = app(3, "billing-web")
    private val reports = app(4, "reports-web")

    private fun role(
        id: Int,
        name: String,
        app: Application? = null,
    ) = Role(
        id = RoleId(id),
        tenantId = TenantId(1),
        name = name,
        scope = if (app == null) RoleScope.TENANT else RoleScope.CLIENT,
        clientId = app?.id,
    )

    private val roles =
        listOf(
            role(1, "admin"),
            role(2, "viewer"),
            role(3, "payer", billing),
            role(4, "refunder", billing),
            role(5, "reader", reports),
        )

    @BeforeTest
    fun setup() {
        keyRepo.clear()
        keyRepo.add(
            TenantKey(
                tenantId = TenantId(1),
                keyId = keyPair.keyId,
                publicKeyPem = keyPair.publicKeyPem,
                privateKeyPem = keyPair.privateKeyPem,
                enabled = true,
                active = true,
            ),
        )
        adapter.invalidateSigningKeyCache(TenantId(1))
    }

    private fun issue(client: Application?) =
        adapter.issueUserTokens(user, tenant, client, listOf("openid"), roles = roles)

    private fun payload(token: String) = String(Base64.getUrlDecoder().decode(token.split(".")[1]))

    @Suppress("UNCHECKED_CAST")
    private fun resourceAccess(token: String): Map<String, Any>? = JWT.decode(token).getClaim("resource_access").asMap()

    @Suppress("UNCHECKED_CAST")
    private fun realmRoles(token: String): List<String>? =
        JWT
            .decode(token)
            .getClaim("realm_access")
            .asMap()
            ?.get("roles") as List<String>?

    @Test
    fun `a token issued to an application carries only that application's roles, under its client id`() {
        val token = issue(billing).access_token

        val access = resourceAccess(token)!!
        assertEquals(setOf("billing-web"), access.keys)
        @Suppress("UNCHECKED_CAST")
        assertEquals(listOf("payer", "refunder"), (access["billing-web"] as Map<String, Any>)["roles"])
        assertFalse(payload(token).contains("reader"), "another application's roles stay out")
        assertFalse(payload(token).contains("ApplicationId("), "no internal ids in claims")
    }

    @Test
    fun `workspace roles are carried whatever the client`() {
        assertEquals(listOf("admin", "viewer"), realmRoles(issue(billing).access_token))
        assertEquals(listOf("admin", "viewer"), realmRoles(issue(reports).access_token))
        assertEquals(listOf("admin", "viewer"), realmRoles(issue(null).access_token))
    }

    @Test
    fun `an application with no roles of its own gets no resource_access`() {
        val token = issue(app(9, "plain-web")).access_token

        assertNull(resourceAccess(token))
        assertFalse(payload(token).contains("resource_access"))
    }

    @Test
    fun `a token with no client application carries no resource_access`() {
        val token = issue(null).access_token

        assertNull(resourceAccess(token))
        assertFalse(payload(token).contains("ApplicationId("))
    }

    @Test
    fun `the ID token carries no roles`() {
        val idToken = issue(billing).id_token!!

        assertFalse(payload(idToken).contains("realm_access"))
        assertFalse(payload(idToken).contains("resource_access"))
    }

    @Test
    fun `decoding reads back only the issuing application's roles`() {
        val token = issue(billing).access_token

        val claims = adapter.decodeAccessToken(token, adapter.issuerFor(tenant))!!

        assertEquals(mapOf("billing-web" to listOf("payer", "refunder")), claims.resourceRoles)
        assertEquals(listOf("admin", "viewer"), claims.realmRoles)
    }

    @Test
    fun `client credentials tokens carry no roles`() {
        val token = adapter.issueClientCredentialsToken(tenant, billing, listOf("read"), listOf("api"))

        assertFalse(payload(token).contains("realm_access"))
        assertFalse(payload(token).contains("resource_access"))
    }
}
