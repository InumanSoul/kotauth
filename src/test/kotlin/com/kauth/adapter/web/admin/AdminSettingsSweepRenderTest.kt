package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.ApiKey
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantClaimMapper
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.TenantKey
import kotlinx.html.HTML
import kotlinx.html.html
import kotlinx.html.stream.createHTML
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Signing keys, API keys, Claim mappers and Backup follow the global rules: no inline style, confirm dialogs, links. */
class AdminSettingsSweepRenderTest {
    private fun render(page: HTML.() -> Unit): String = createHTML().html { page() }

    private val workspace = Tenant(id = TenantId(1), slug = "acme", displayName = "Acme Corp", issuerUrl = null)

    private val keys =
        listOf(
            TenantKey(tenantId = TenantId(1), keyId = "k-active", publicKeyPem = "", privateKeyPem = "", active = true),
            TenantKey(tenantId = TenantId(1), keyId = "k-old", publicKeyPem = "", privateKeyPem = "", enabled = true),
            TenantKey(tenantId = TenantId(1), keyId = "k-gone", publicKeyPem = "", privateKeyPem = "", enabled = false),
        )

    private fun apiKey(
        id: Int,
        enabled: Boolean,
        bootstrap: String? = null,
    ) = ApiKey(
        id = id,
        tenantId = TenantId(1),
        name = "key-$id",
        keyPrefix = "kauth_ab",
        keyHash = "h$id",
        scopes = listOf("users:read"),
        enabled = enabled,
        bootstrapName = bootstrap,
        createdAt = Instant.parse("2026-01-01T00:00:00Z"),
    )

    private val mapper = TenantClaimMapper(TenantId(1), "department", "custom:department")

    @Test
    fun `no swept page carries an inline style`() {
        val pages =
            listOf(
                render(keyManagementPageImpl(workspace, emptyList(), "admin", keys)),
                render(apiKeysListPageImpl(workspace, listOf(apiKey(1, true), apiKey(2, false)), emptyList(), "admin")),
                render(createApiKeyPageImpl(workspace, emptyList(), "admin")),
                render(claimMappersListPageImpl(workspace, emptyList(), "admin", listOf(mapper))),
                render(claimMapperFormPageImpl(workspace, emptyList(), "admin")),
                render(workspaceBackupPageImpl(workspace, emptyList(), "admin")),
                render(importTenantPageImpl(emptyList(), "admin")),
            )
        pages.forEach { assertFalse(it.contains(" style="), "inline style found") }
    }

    @Test
    fun `retiring a signing key goes through the confirm dialog and is red text`() {
        val html = render(keyManagementPageImpl(workspace, emptyList(), "admin", keys))

        assertEquals(1, Regex("""/signing-keys/k-old/retire""").findAll(html).count())
        assertFalse(html.contains("/signing-keys/k-active/retire"))
        assertContains(html, """data-confirm="${EnglishStrings.SIGNING_KEYS_RETIRE_CONFIRM}"""")
        assertContains(html, "btn btn--danger-text")
        assertContains(html, EnglishStrings.SIGNING_KEYS_VERIFICATION_ONLY)
    }

    @Test
    fun `api key revoke and delete use the confirm dialog and the toast shows`() {
        val html =
            render(
                apiKeysListPageImpl(
                    workspace,
                    listOf(apiKey(1, true), apiKey(2, false), apiKey(3, true, bootstrap = "ci")),
                    emptyList(),
                    "admin",
                    toastMessage = EnglishStrings.TOAST_API_KEY_REVOKED,
                ),
            )

        assertContains(html, """data-confirm="${EnglishStrings.API_KEYS_REVOKE_CONFIRM}"""")
        assertContains(html, """data-confirm="${EnglishStrings.API_KEYS_DELETE_CONFIRM}"""")
        assertContains(html, "/api-keys/1/revoke")
        assertContains(html, "/api-keys/2/delete")
        assertFalse(html.contains("/api-keys/3/revoke"), "a bootstrapped key is managed by its env var")
        assertContains(html, EnglishStrings.API_KEYS_ENV_MANAGED)
        assertContains(html, EnglishStrings.TOAST_API_KEY_REVOKED)
    }

    @Test
    fun `a claim mapper row is one link to its edit page`() {
        val html = render(claimMappersListPageImpl(workspace, emptyList(), "admin", listOf(mapper)))

        assertContains(html, """href="/admin/workspaces/acme/settings/claim-mappers/department/edit"""")
        assertContains(html, "data-table__name")
        assertContains(html, "data-confirm=\"Delete the mapper for")
        assertContains(html, "/claim-mappers/department/delete")
        assertContains(html, EnglishStrings.CLAIM_MAPPERS_COL_ACCESS)
    }

    @Test
    fun `backup and import section labels come from the strings`() {
        val backup = render(workspaceBackupPageImpl(workspace, emptyList(), "admin"))
        val import = render(importTenantPageImpl(emptyList(), "admin"))

        assertContains(backup, EnglishStrings.BACKUP_OPTIONAL_SECTION)
        assertContains(backup, EnglishStrings.BACKUP_SLUG_LABEL)
        assertTrue(import.contains(EnglishStrings.IMPORT_SOURCE_SECTION))
        assertTrue(import.contains(EnglishStrings.IMPORT_DESTINATION_SECTION))
    }
}
