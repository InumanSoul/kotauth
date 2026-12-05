package com.kauth.domain.service

import com.kauth.domain.model.ApplicationBackup
import com.kauth.domain.model.BackupExportV1
import com.kauth.domain.model.ResourceServerBackup
import com.kauth.domain.model.RoleBackup
import com.kauth.domain.model.SocialProviderBackup
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeGroupRepository
import com.kauth.fakes.FakeIdentityProviderRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeTenantClaimMapperRepository
import com.kauth.fakes.FakeTenantKeyRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeUserAttributeRepository
import com.kauth.fakes.FakeUserRepository
import org.junit.jupiter.api.assertAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A clean one-user export, built the way a real one is, for tests to bend one value at a time. */
internal fun cleanBackup(): BackupExportV1 {
    val tenants = FakeTenantRepository()
    val users = FakeUserRepository()
    val tenant = tenants.add(Tenant(id = TenantId(0), slug = "acme", displayName = "Acme", issuerUrl = null))
    users.add(
        User(
            id = null,
            tenantId = tenant.id,
            username = "alice",
            email = "alice@acme.example.com",
            fullName = "Alice",
            passwordHash = "\$2a\$10\$AAAAAAAAAAAAAAAAAAAAAA",
        ),
    )
    val exporter =
        BackupExporterService(
            tenantRepository = tenants,
            userRepository = users,
            applicationRepository = FakeApplicationRepository(),
            roleRepository = FakeRoleRepository(),
            groupRepository = FakeGroupRepository(),
            claimMapperRepository = FakeTenantClaimMapperRepository(),
            identityProviderRepository = FakeIdentityProviderRepository(),
            tenantKeyRepository = FakeTenantKeyRepository(),
            userAttributeRepository = FakeUserAttributeRepository(),
            auditLogRepository = null,
        )
    return (
        exporter.export(
            "acme",
            ExportOptions(),
            kotauthVersion = "test",
            currentSchemaVersion = 1,
        ) as BackupResult.Success
    ).value
}

internal fun app(
    clientId: String = "web",
    accessType: String = "public",
    redirectUris: List<String> = listOf("https://app.example.com/cb"),
    grantTypes: List<String>? = listOf("authorization_code"),
    audience: String? = null,
    tokenExpiryOverride: Int? = null,
) = ApplicationBackup(
    clientId = clientId,
    name = clientId,
    description = null,
    accessType = accessType,
    enabled = true,
    redirectUris = redirectUris,
    tokenExpiryOverride = tokenExpiryOverride,
    grantTypes = grantTypes,
    audience = audience,
)

internal fun BackupExportV1.withTenant(
    change: (com.kauth.domain.model.TenantBackup) -> com.kauth.domain.model.TenantBackup,
) = copy(tenant = change(tenant))

internal fun BackupExportV1.withSecurity(
    change: (com.kauth.domain.model.SecurityConfigBackup) -> com.kauth.domain.model.SecurityConfigBackup,
) = withTenant { it.copy(securityConfig = change(it.securityConfig)) }

class BackupImportCheckTest {
    private val clean = cleanBackup()

    @Test
    fun `a clean backup has nothing refused and nothing kept`() {
        val check = checkBackup(clean)
        assertEquals(emptyList(), check.refused)
        assertEquals(emptyList(), check.kept)
    }

    private data class Case(
        val name: String,
        val backup: BackupExportV1,
        val expected: String,
    )

    private fun refusedCases(): List<Case> =
        listOf(
            Case(
                "access lifetime",
                clean.withTenant { it.copy(tokenExpirySeconds = 30, refreshTokenExpirySeconds = 9000) },
                "access token lifetime of 30",
            ),
            Case(
                "password length low",
                clean.withSecurity { it.copy(passwordMinLength = 3) },
                "password minimum length 3",
            ),
            Case(
                "password length high",
                clean.withSecurity { it.copy(passwordMinLength = 129) },
                "password minimum length 129",
            ),
            Case("mfa policy", clean.withSecurity { it.copy(mfaPolicy = "sometimes") }, "MFA policy 'sometimes'"),
            Case(
                "lockout attempts",
                clean.withSecurity { it.copy(lockoutMaxAttempts = -1) },
                "lockout attempt limit -1",
            ),
            Case(
                "lockout minutes",
                clean.withSecurity { it.copy(lockoutDurationMinutes = 0) },
                "lockout duration of 0",
            ),
            Case("sessions", clean.withTenant { it.copy(maxConcurrentSessions = 0) }, "limit of 0 sessions"),
            Case("smtp port", clean.withTenant { it.copy(smtp = it.smtp.copy(port = 70000)) }, "SMTP port 70000"),
            Case(
                "grant mismatch",
                clean.copy(
                    applications = listOf(app(accessType = "public", grantTypes = listOf("client_credentials"))),
                ),
                "Application 'web': The client credentials grant requires",
            ),
            Case(
                "bearer with grants",
                clean.copy(
                    applications = listOf(app(accessType = "bearer_only", grantTypes = listOf("authorization_code"))),
                ),
                "Bearer-only",
            ),
            Case(
                "empty grants",
                clean.copy(applications = listOf(app(grantTypes = emptyList()))),
                "Select at least one grant type",
            ),
            Case(
                "token override",
                clean.copy(applications = listOf(app(tokenExpiryOverride = 30))),
                "access token lifetime of 30 seconds is outside 60 to 86400",
            ),
            Case(
                "api identifier",
                clean.copy(resourceServers = listOf(ResourceServerBackup(identifier = "has space", name = "x"))),
                "API 'has space'",
            ),
            Case(
                "idp url",
                clean.copy(
                    socialProviders =
                        listOf(
                            SocialProviderBackup(
                                provider = "okta",
                                clientId = "c",
                                enabled = true,
                                issuer = "http://idp.example.com",
                            ),
                        ),
                ),
                "Identity provider 'okta'",
            ),
        )

    @Test
    fun `each value that would break at runtime is refused with a line naming it`() {
        assertAll(
            refusedCases().map { case ->
                {
                    val check = checkBackup(case.backup)
                    assertTrue(check.refused.any { case.expected in it }, "${case.name}: ${check.refused}")
                }
            },
        )
    }

    @Test
    fun `values an older version stored are kept with a line naming the value, never normalised`() {
        val backup =
            clean
                .withSecurity {
                    it.copy(
                        passwordMinLength = 6,
                        lockoutMaxAttempts = 500,
                        lockoutDurationMinutes = 2000,
                    )
                }.withTenant { it.copy(maxConcurrentSessions = 500) }
                .copy(
                    applications =
                        listOf(
                            app(
                                clientId = "m2m",
                                accessType = "confidential",
                                redirectUris = emptyList(),
                                grantTypes = listOf("authorization_code"),
                            ),
                        ),
                )
        val check = checkBackup(backup)
        assertEquals(emptyList(), check.refused)
        assertAll(
            listOf(
                "Workspace: password minimum length 6 is under the current minimum of 8",
                "Workspace: lockout attempt limit 500 is over the current maximum of 100",
                "Workspace: lockout duration of 2000 minutes is over the current maximum of 1440",
                "Workspace: the limit of 500 sessions per application is over the current maximum of 100",
                "Application 'm2m': the authorization code grant has no redirect URI",
            ).map { line -> { assertTrue(line in check.kept, "$line not in ${check.kept}") } },
        )
    }

    @Test
    fun `legacy values are kept and listed, never refused`() {
        val backup =
            clean
                .withTenant { it.copy(tokenExpirySeconds = 3600, refreshTokenExpirySeconds = 3600) }
                .copy(
                    applications = listOf(app(redirectUris = listOf("myapp://cb"))),
                    resourceServers =
                        listOf(
                            ResourceServerBackup(
                                identifier = "https://api.example.com",
                                name = "api",
                                scopes = listOf("read", "read", "bad scope"),
                            ),
                        ),
                    roles = listOf(RoleBackup("Admin Role", null, "REALM", null, emptyList())),
                    users = clean.users.map { it.copy(email = "not-an-email") },
                )
        val check = checkBackup(backup)
        assertEquals(emptyList(), check.refused)
        assertTrue(check.kept.contains("Application 'web': redirect URI 'myapp://cb' does not meet the current rules"))
        assertTrue(check.kept.any { "refresh token lifetime" in it })
        assertTrue(check.kept.any { "scope 'bad scope'" in it })
        assertTrue(check.kept.any { "scope 'read' is listed more than once" in it })
        assertTrue(check.kept.any { "Role 'Admin Role'" in it })
        assertTrue(check.kept.any { "'not-an-email'" in it })
    }

    @Test
    fun `an older backup with no grant list skips the grant check`() {
        val check = checkBackup(clean.copy(applications = listOf(app(grantTypes = null, redirectUris = emptyList()))))
        assertEquals(emptyList(), check.refused)
    }

    @Test
    fun `more than the allowed scopes per API is kept`() {
        val scopes = (1..101).map { "s$it" }
        val check =
            checkBackup(
                clean.copy(
                    resourceServers = listOf(ResourceServerBackup("https://api.example.com", "api", scopes = scopes)),
                ),
            )
        assertTrue(check.kept.any { "101 scopes" in it })
    }
}
