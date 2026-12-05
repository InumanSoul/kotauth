package com.kauth.domain.service

import com.kauth.domain.model.SocialProviderBackup
import com.kauth.fakes.FakeApplicationRepository
import com.kauth.fakes.FakeGroupRepository
import com.kauth.fakes.FakeIdentityProviderRepository
import com.kauth.fakes.FakePortalConfigRepository
import com.kauth.fakes.FakeRoleRepository
import com.kauth.fakes.FakeTenantClaimMapperRepository
import com.kauth.fakes.FakeTenantEmailBrandingRepository
import com.kauth.fakes.FakeTenantKeyRepository
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeThemeRepository
import com.kauth.fakes.FakeTransactionRunner
import com.kauth.fakes.FakeUserAttributeRepository
import com.kauth.fakes.FakeUserRepository
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull

class BackupImporterServiceTest {
    private val tenants = FakeTenantRepository()
    private val users = FakeUserRepository()

    private fun importer() =
        BackupImporterService(
            tenantRepository = tenants,
            userRepository = users,
            applicationRepository = FakeApplicationRepository(),
            roleRepository = FakeRoleRepository(),
            groupRepository = FakeGroupRepository(),
            claimMapperRepository = FakeTenantClaimMapperRepository(),
            identityProviderRepository = FakeIdentityProviderRepository(),
            tenantKeyRepository = FakeTenantKeyRepository(),
            themeRepository = FakeThemeRepository(),
            portalConfigRepository = FakePortalConfigRepository(),
            userAttributeRepository = FakeUserAttributeRepository(),
            emailBrandingRepository = FakeTenantEmailBrandingRepository(),
            auditLogPort = null,
            transactionRunner = FakeTransactionRunner(users, FakeGroupRepository()),
        )

    @Test
    fun `a 1_35 style backup with legacy redirect URIs and equal lifetimes imports and lists both as kept`() {
        val backup =
            cleanBackup()
                .withTenant { it.copy(tokenExpirySeconds = 3600, refreshTokenExpirySeconds = 3600) }
                .copy(applications = listOf(app(redirectUris = listOf("myapp://cb"))))

        val result = importer().import(backup, "acme-restored", currentSchemaVersion = 1)

        val summary = assertIs<BackupResult.Success<ImportSummary>>(result).value
        assertEquals(2, summary.kept.size, summary.kept.toString())
        assertContains(summary.kept, "Application 'web': redirect URI 'myapp://cb' does not meet the current rules")
        assertNotNull(tenants.findBySlug("acme-restored"))
    }

    @Test
    fun `an access lifetime of 30 and an http identity provider issuer are refused together and nothing is written`() {
        val backup =
            cleanBackup()
                .withTenant { it.copy(tokenExpirySeconds = 30, refreshTokenExpirySeconds = 9000) }
                .copy(
                    socialProviders =
                        listOf(SocialProviderBackup("okta", "c", enabled = true, issuer = "http://idp.example.com")),
                )

        val result = importer().import(backup, "acme-restored", currentSchemaVersion = 1)

        val failure = assertIs<BackupResult.Failure>(result)
        val refused = assertIs<BackupError.Refused>(failure.error)
        assertEquals(2, refused.problems.size, refused.problems.toString())
        assertContains(refused.problems[0], "access token lifetime of 30")
        assertContains(refused.problems[1], "Identity provider 'okta'")
        assertContains(refused.message, "The backup has values this version refuses: ")
        assertFalse(tenants.existsBySlug("acme-restored"))
    }

    @Test
    fun `a v1_35 style backup with a short password minimum and loose lockout imports unchanged`() {
        val backup =
            cleanBackup()
                .withSecurity { it.copy(passwordMinLength = 6, lockoutMaxAttempts = 500) }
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

        val result = importer().import(backup, "acme-restored", currentSchemaVersion = 1)

        val summary = assertIs<BackupResult.Success<ImportSummary>>(result).value
        assertContains(summary.kept, "Workspace: password minimum length 6 is under the current minimum of 8")
        assertContains(summary.kept, "Workspace: lockout attempt limit 500 is over the current maximum of 100")
        assertContains(summary.kept, "Application 'm2m': the authorization code grant has no redirect URI")
        val stored = assertNotNull(tenants.findBySlug("acme-restored")).securityConfig
        assertEquals(6, stored.passwordMinLength)
        assertEquals(500, stored.lockoutMaxAttempts)
    }
}
