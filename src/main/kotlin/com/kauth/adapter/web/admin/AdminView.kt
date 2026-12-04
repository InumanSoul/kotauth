package com.kauth.adapter.web.admin

import com.kauth.adapter.web.AppInfo
import com.kauth.domain.model.ApiKey
import com.kauth.domain.model.ApiScope
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.Group
import com.kauth.domain.model.PortalLayout
import com.kauth.domain.model.IdentityProvider
import com.kauth.domain.model.Role
import com.kauth.domain.model.Session
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantKey
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.model.WorkspaceSettingsUpdate
import kotlinx.html.*

/**
 * View layer for the admin console.
 *
 * Pure functions: data in → HTML out. No HTTP context, no service calls, no side effects.
 * Terminology (public-facing):
 *   Workspace   = internal Tenant  (what an org owns)
 *   Application = internal Client  (what authenticates against a workspace)
 *
 */

object AdminView {
    @Volatile
    internal var shellAppInfo: AppInfo = AppInfo()

    fun setShellAppInfo(appInfo: AppInfo) {
        shellAppInfo = appInfo
    }

    // ── Auth ────────────────────────────────────────────────────────────

    fun errorPage(
        message: String,
        retryUrl: String,
    ): HTML.() -> Unit =
        adminOAuthErrorPageImpl(message, retryUrl)

    fun adminErrorPage(
        allWorkspaces: List<WorkspaceStub> = emptyList(),
        loggedInAs: String = "—",
    ): HTML.() -> Unit = adminErrorPageImpl(allWorkspaces, loggedInAs)

    // ── Dashboard / redirect ────────────────────────────────────────────

    fun workspaceListPage(
        workspaces: List<Tenant>,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        toastMessage: String? = null,
    ): HTML.() -> Unit = workspaceListPageImpl(workspaces, allWorkspaces, loggedInAs, toastMessage)

    // ── Workspace ───────────────────────────────────────────────────────

    fun createWorkspacePage(
        loggedInAs: String,
        allWorkspaces: List<WorkspaceStub> = emptyList(),
        error: String? = null,
        prefill: WorkspacePrefill = WorkspacePrefill(),
    ): HTML.() -> Unit = createWorkspacePageImpl(loggedInAs, allWorkspaces, error, prefill)

    fun workspaceDetailPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        apps: List<Application> = emptyList(),
        loggedInAs: String,
        identityProviders: List<IdentityProvider> = emptyList(),
        toastMessage: String? = null,
    ): HTML.() -> Unit =
        workspaceDetailPageImpl(workspace, allWorkspaces, apps, loggedInAs, identityProviders, toastMessage)

    fun workspaceSettingsPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        values: WorkspaceSettingsUpdate = WorkspaceSettingsUpdate.from(workspace),
        error: String? = null,
        saved: Boolean = false,
    ): HTML.() -> Unit = workspaceSettingsPageImpl(workspace, allWorkspaces, loggedInAs, values, error, saved)

    fun signUpPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        values: WorkspaceSettingsUpdate = WorkspaceSettingsUpdate.from(workspace),
        error: String? = null,
        saved: Boolean = false,
        botCheckSaved: Boolean = false,
    ): HTML.() -> Unit =
        signUpPageImpl(workspace, allWorkspaces, loggedInAs, values, error, saved, botCheckSaved)

    fun passwordsPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        values: WorkspaceSettingsUpdate = WorkspaceSettingsUpdate.from(workspace),
        error: String? = null,
        saved: Boolean = false,
    ): HTML.() -> Unit = passwordsPageImpl(workspace, allWorkspaces, loggedInAs, values, error, saved)

    fun accountPortalPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        portalUrl: String,
        layout: PortalLayout = workspace.portalConfig.layout,
        usernameChange: Boolean = workspace.securityConfig.usernameChangeEnabled,
        error: String? = null,
        saved: Boolean = false,
    ): HTML.() -> Unit =
        accountPortalPageImpl(workspace, allWorkspaces, loggedInAs, portalUrl, layout, usernameChange, error, saved)

    fun securityPolicyPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        error: String? = null,
        savedParam: String? = null,
    ): HTML.() -> Unit =
        securityPolicyPageImpl(workspace, allWorkspaces, loggedInAs, error, savedParam)

    fun signInMethodsPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        rows: List<com.kauth.domain.model.AuthMethodRow>,
        toastMessage: String? = null,
        error: String? = null,
    ): HTML.() -> Unit = {
        signInMethodsAdminPage(workspace, allWorkspaces, loggedInAs, rows, toastMessage, error)
    }

    fun passkeysPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        userWithPasskey: List<Pair<com.kauth.domain.model.User, Boolean>> = emptyList(),
        baseUrl: String = "",
    ): HTML.() -> Unit = { passkeysAdminPage(workspace, allWorkspaces, loggedInAs, userWithPasskey, baseUrl) }

    fun brandingPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        availableLocales: Set<String> = setOf("en"),
        error: String? = null,
        saved: Boolean = false,
    ): HTML.() -> Unit =
        brandingPageImpl(workspace, allWorkspaces, loggedInAs, availableLocales, error, saved)

    // ── Application ─────────────────────────────────────────────────────

    fun applicationsListPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        apps: List<Application>,
        loggedInAs: String,
    ): HTML.() -> Unit = applicationsListPageImpl(workspace, allWorkspaces, apps, loggedInAs)

    fun createApplicationPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        error: String? = null,
        prefill: ApplicationPrefill = ApplicationPrefill(),
    ): HTML.() -> Unit = createApplicationPageImpl(workspace, allWorkspaces, loggedInAs, error, prefill)

    fun applicationDetailPage(
        workspace: Tenant,
        application: Application,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        newSecret: String? = null,
        defaultRoles: List<com.kauth.domain.model.Role> = emptyList(),
        availableDefaultRoles: List<com.kauth.domain.model.Role> = emptyList(),
        authorizedApis: List<com.kauth.domain.model.ResourceServer>? = null,
    ): HTML.() -> Unit =
        applicationDetailPageImpl(
            workspace,
            application,
            allWorkspaces,
            loggedInAs,
            newSecret,
            defaultRoles,
            availableDefaultRoles,
            authorizedApis,
        )

    fun editApplicationPage(
        workspace: Tenant,
        application: Application,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        error: String? = null,
    ): HTML.() -> Unit = editApplicationPageImpl(workspace, application, allWorkspaces, loggedInAs, error)

    // ── User ────────────────────────────────────────────────────────────

    fun userListPage(
        workspace: Tenant,
        users: List<User>,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        search: String? = null,
        page: Int = 1,
        totalPages: Int = 1,
        totalCount: Long = 0,
        pageSize: Int = DEFAULT_USER_PAGE_SIZE,
    ): HTML.() -> Unit =
        userListPageImpl(workspace, users, allWorkspaces, loggedInAs, search, page, totalPages, totalCount, pageSize)

    fun createUserPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        error: String? = null,
        prefill: UserPrefill = UserPrefill(),
        inviteApps: List<Application> = emptyList(),
    ): HTML.() -> Unit = createUserPageImpl(workspace, allWorkspaces, loggedInAs, error, prefill, inviteApps)

    fun userDetailPage(
        workspace: Tenant,
        user: User,
        sessions: List<Session>,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        successMessage: String? = null,
        editError: String? = null,
        roles: List<Role> = emptyList(),
        groups: List<Group> = emptyList(),
        userAttributes: Map<String, String> = emptyMap(),
        mappedKeys: Map<String, String> = emptyMap(),
        attributeError: String? = null,
        tempPasswordLink: String? = null,
        recentImpersonations: List<ImpersonationRecord> = emptyList(),
        recentOtpActivity: List<OtpActivityRecord> = emptyList(),
        passkeys: List<com.kauth.domain.model.WebAuthnCredential> = emptyList(),
        brokeredOrigin: Boolean = false,
        linkedIdentities: List<com.kauth.domain.model.SocialAccount> = emptyList(),
        appAccess: List<com.kauth.domain.service.ConsentedApplication>? = null,
        onlyWayIn: Set<com.kauth.domain.model.ProviderKey> = emptySet(),
        canUnlink: Boolean = false,
        activeImpersonation: ActiveImpersonation? = null,
        inviteApps: List<Application> = emptyList(),
    ): HTML.() -> Unit =
        userDetailPageImpl(
            workspace,
            user,
            sessions,
            allWorkspaces,
            loggedInAs,
            successMessage,
            editError,
            roles,
            groups,
            userAttributes,
            mappedKeys,
            attributeError,
            tempPasswordLink,
            recentImpersonations,
            recentOtpActivity,
            passkeys,
            brokeredOrigin,
            linkedIdentities = linkedIdentities,
            appAccess = appAccess,
            onlyWayIn = onlyWayIn,
            canUnlink = canUnlink,
            activeImpersonation = activeImpersonation,
            inviteApps = inviteApps,
        )

    fun userAttributeFormPage(
        workspace: Tenant,
        user: User,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        existingKey: String? = null,
        prefillKey: String = "",
        prefillValue: String = "",
        error: String? = null,
    ): HTML.() -> Unit =
        userAttributeFormPageImpl(
            workspace,
            user,
            allWorkspaces,
            loggedInAs,
            existingKey,
            prefillKey,
            prefillValue,
            error,
        )

    // ── User htmx fragments ──────────────────────────────────────────

    /** Returns the read-only profile section as an HTML fragment string. */
    fun userProfileReadFragment(
        user: User,
        successMessage: String? = null,
        roles: List<Role> = emptyList(),
        groups: List<Group> = emptyList(),
    ): String = renderFragment { userProfileReadFragment(user, successMessage, roles, groups) }

    /** Returns the edit profile form section as an HTML fragment string. */
    fun userProfileEditFragment(
        workspace: Tenant,
        user: User,
        editError: String? = null,
        roles: List<Role> = emptyList(),
        groups: List<Group> = emptyList(),
    ): String = renderFragment { userProfileEditFragment(workspace, user, editError, roles, groups) }

    // ── Sessions & Audit ────────────────────────────────────────────────

    fun activeSessionsPage(
        workspace: Tenant,
        sessions: List<Session>,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        userMap: Map<UserId, String> = emptyMap(),
        clientMap: Map<ApplicationId, String> = emptyMap(),
        savedParam: String? = null,
        totalCount: Int = 0,
        limitValue: String = workspace.maxConcurrentSessions?.toString().orEmpty(),
        limitError: String? = null,
    ): HTML.() -> Unit =
        activeSessionsPageImpl(
            workspace,
            sessions,
            allWorkspaces,
            loggedInAs,
            userMap,
            clientMap,
            savedParam,
            totalCount,
            limitValue,
            limitError,
        )

    fun auditLogPage(
        workspace: Tenant,
        events: List<AuditEvent>,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        page: Int = 1,
        totalPages: Int = 1,
        eventTypeFilter: String? = null,
        userMap: Map<UserId, String> = emptyMap(),
        clientMap: Map<ApplicationId, String> = emptyMap(),
        clientLinks: Map<ApplicationId, ClientDisplayInfo> = emptyMap(),
    ): HTML.() -> Unit = auditLogPageImpl(workspace, events, allWorkspaces, loggedInAs, page, totalPages, eventTypeFilter, userMap, clientMap, clientLinks)

    // ── Settings ────────────────────────────────────────────────────────

    // ── Backup / Restore (v1.9.0) ──────────────────────────────────────

    fun workspaceBackupPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        error: String? = null,
    ): HTML.() -> Unit = workspaceBackupPageImpl(workspace, allWorkspaces, loggedInAs, error)

    fun importTenantPage(
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        error: String? = null,
        prefillSlug: String? = null,
    ): HTML.() -> Unit = importTenantPageImpl(allWorkspaces, loggedInAs, error, prefillSlug)

    // ── (alphabetical-by-feature handle continues below)

    fun smtpSettingsPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        error: String? = null,
        savedParam: String? = null,
    ): HTML.() -> Unit = smtpSettingsPageImpl(workspace, allWorkspaces, loggedInAs, error, savedParam)

    // ── RBAC ────────────────────────────────────────────────────────────

    fun rolesListPage(
        workspace: Tenant,
        roles: List<Role>,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
    ): HTML.() -> Unit = rolesListPageImpl(workspace, roles, allWorkspaces, loggedInAs)

    fun createRolePage(
        workspace: Tenant,
        apps: List<Application>,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        error: String? = null,
    ): HTML.() -> Unit = createRolePageImpl(workspace, apps, allWorkspaces, loggedInAs, error)

    fun roleDetailPage(
        workspace: Tenant,
        role: Role,
        allRoles: List<Role>,
        assignedUsers: List<User> = emptyList(),
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        toastMessage: String? = null,
    ): HTML.() -> Unit =
        roleDetailPageImpl(workspace, role, allRoles, assignedUsers, allWorkspaces, loggedInAs, toastMessage)

    fun groupsListPage(
        workspace: Tenant,
        groups: List<Group>,
        roles: List<Role>,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
    ): HTML.() -> Unit = groupsListPageImpl(workspace, groups, roles, allWorkspaces, loggedInAs)

    fun createGroupPage(
        workspace: Tenant,
        groups: List<Group>,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        error: String? = null,
    ): HTML.() -> Unit = createGroupPageImpl(workspace, groups, allWorkspaces, loggedInAs, error)

    fun groupDetailPage(
        workspace: Tenant,
        group: Group,
        allGroups: List<Group>,
        allRoles: List<Role>,
        members: List<User>,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        toastMessage: String? = null,
        error: String? = null,
    ): HTML.() -> Unit =
        groupDetailPageImpl(
            workspace,
            group,
            allGroups,
            allRoles,
            members,
            allWorkspaces,
            loggedInAs,
            toastMessage,
            error,
        )

    // ── Security ────────────────────────────────────────────────────────

    fun mfaSettingsPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        totalUsers: Int = 0,
        enrolledUsers: Int = 0,
        enrolledUserList: List<User> = emptyList(),
        notEnrolledUserList: List<User> = emptyList(),
        baseUrl: String = "",
    ): HTML.() -> Unit =
        mfaSettingsPageImpl(
            workspace,
            allWorkspaces,
            loggedInAs,
            totalUsers,
            enrolledUsers,
            enrolledUserList,
            notEnrolledUserList,
            baseUrl,
        )

    @Suppress("LongParameterList")
    fun identityProvidersIndexPage(
        workspace: Tenant,
        providers: List<IdentityProvider>,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        error: String? = null,
        saved: Boolean = false,
        deleted: Boolean = false,
        failures: Map<com.kauth.domain.model.ProviderKey, List<SignInFailureRow>> = emptyMap(),
    ): HTML.() -> Unit =
        identityProvidersIndexPageImpl(
            workspace = workspace,
            providers = providers,
            allWorkspaces = allWorkspaces,
            loggedInAs = loggedInAs,
            error = error,
            saved = saved,
            deleted = deleted,
            failures = failures,
        )

    fun identityProviderDetailPage(
        workspace: Tenant,
        provider: com.kauth.domain.model.ProviderKey?,
        existing: IdentityProvider?,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        error: String? = null,
        saved: Boolean = false,
        failures: List<SignInFailureRow> = emptyList(),
        baseUrl: String = "",
        probe: com.kauth.domain.service.AdminResult<com.kauth.domain.service.DiscoveryProbe>? = null,
    ): HTML.() -> Unit =
        identityProviderDetailPageImpl(
            workspace = workspace,
            provider = provider,
            existing = existing,
            allWorkspaces = allWorkspaces,
            loggedInAs = loggedInAs,
            error = error,
            saved = saved,
            failures = failures,
            baseUrl = baseUrl,
            probe = probe,
        )


    fun apiKeysListPage(
        workspace: Tenant,
        apiKeys: List<ApiKey>,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        newKeyRaw: String? = null,
        error: String? = null,
    ): HTML.() -> Unit = apiKeysListPageImpl(workspace, apiKeys, allWorkspaces, loggedInAs, newKeyRaw, error)

    fun createApiKeyPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        error: String? = null,
        scopes: List<String> = ApiScope.ALL,
        preselectedScopes: Set<String> = emptySet(),
        selectedDialect: String = ApiKey.DEFAULT_SCIM_DIALECT,
    ): HTML.() -> Unit =
        createApiKeyPageImpl(
            workspace,
            allWorkspaces,
            loggedInAs,
            error,
            scopes,
            preselectedScopes,
            selectedDialect,
        )

    // ── Provisioning (SCIM) ─────────────────────────────────────────────

    fun scimProvisioningPage(
        workspace: Tenant,
        scimKeys: List<ApiKey>,
        endpointUrl: String,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        toastMessage: String? = null,
    ): HTML.() -> Unit =
        scimProvisioningPageImpl(
            workspace,
            scimKeys,
            endpointUrl,
            allWorkspaces,
            loggedInAs,
            toastMessage,
        )

    // ── Webhooks ────────────────────────────────────────────────────────

    fun webhooksListPage(
        workspace: Tenant,
        endpoints: List<WebhookEndpoint>,
        deliveries: List<WebhookDelivery>,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        newSecret: String? = null,
        error: String? = null,
    ): HTML.() -> Unit = webhooksListPageImpl(workspace, endpoints, deliveries, allWorkspaces, loggedInAs, newSecret, error)

    fun createWebhookPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        error: String? = null,
    ): HTML.() -> Unit = createWebhookPageImpl(workspace, allWorkspaces, loggedInAs, error)

    // ── Signing Keys ────────────────────────────────────────────────────

    fun keyManagementPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        keys: List<TenantKey>,
        error: String? = null,
        toastMessage: String? = null,
    ): HTML.() -> Unit = keyManagementPageImpl(workspace, allWorkspaces, loggedInAs, keys, error, toastMessage)

    // ── Claim Mappers ───────────────────────────────────────────────────

    fun claimMappersListPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        mappers: List<com.kauth.domain.model.TenantClaimMapper>,
        error: String? = null,
        toastMessage: String? = null,
    ): HTML.() -> Unit =
        claimMappersListPageImpl(workspace, allWorkspaces, loggedInAs, mappers, error, toastMessage)

    fun claimMapperFormPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        prefill: com.kauth.domain.model.TenantClaimMapper? = null,
        error: String? = null,
    ): HTML.() -> Unit =
        claimMapperFormPageImpl(workspace, allWorkspaces, loggedInAs, prefill, error)

    fun resourceServersListPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        resources: List<com.kauth.domain.model.ResourceServer>,
        error: String? = null,
        toastMessage: String? = null,
    ): HTML.() -> Unit =
        resourceServersListPageImpl(workspace, allWorkspaces, loggedInAs, resources, error, toastMessage)

    fun resourceServerFormPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        prefill: com.kauth.domain.model.ResourceServer? = null,
        error: String? = null,
    ): HTML.() -> Unit =
        resourceServerFormPageImpl(workspace, allWorkspaces, loggedInAs, prefill, error)

    fun clientAuthorizedApisPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        application: com.kauth.domain.model.Application,
        allResources: List<com.kauth.domain.model.ResourceServer>,
        authorizedIds: Set<Int>,
        allowedScopes: Map<Int, Set<String>> = emptyMap(),
        error: String? = null,
        toastMessage: String? = null,
    ): HTML.() -> Unit =
        clientAuthorizedApisPageImpl(
            workspace,
            allWorkspaces,
            loggedInAs,
            application,
            allResources,
            authorizedIds,
            allowedScopes,
            error,
            toastMessage,
        )
}
