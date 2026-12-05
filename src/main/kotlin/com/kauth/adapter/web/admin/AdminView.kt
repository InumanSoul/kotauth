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
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantKey
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.UserStatusFilter
import com.kauth.domain.model.WebhookDelivery
import com.kauth.domain.model.WebhookEndpoint
import com.kauth.domain.model.WorkspaceSettingsUpdate
import com.kauth.domain.service.MfaPolicyImpact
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
        typedLifetimes: Pair<String, String>? = null,
        deleteTyped: String? = null,
        lifetimeError: Pair<String, String>? = null,
    ): HTML.() -> Unit =
        workspaceSettingsPageImpl(
            workspace,
            allWorkspaces,
            loggedInAs,
            values,
            error,
            saved,
            typedLifetimes,
            deleteTyped,
            lifetimeError,
        )

    fun signUpPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        values: WorkspaceSettingsUpdate = WorkspaceSettingsUpdate.from(workspace),
        error: String? = null,
        saved: Boolean = false,
        botCheck: BotCheckFormValues = BotCheckFormValues.from(workspace.botCheck),
    ): HTML.() -> Unit =
        signUpPageImpl(workspace, allWorkspaces, loggedInAs, values, error, saved, botCheck)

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

    fun signInMethodsPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        rows: List<com.kauth.domain.model.AuthMethodRow>,
        providers: List<IdentityProvider>,
        failures: Map<com.kauth.domain.model.ProviderKey, List<SignInFailureRow>>,
        values: WorkspaceSettingsUpdate = WorkspaceSettingsUpdate.from(workspace),
        error: String? = null,
        saved: Boolean = false,
        toastMessage: String? = null,
        passkeyOff: PasskeyOffWarning? = null,
    ): HTML.() -> Unit =
        signInMethodsPageImpl(
            workspace,
            allWorkspaces,
            loggedInAs,
            rows,
            providers,
            failures,
            values,
            error,
            saved,
            toastMessage,
            passkeyOff,
        )

    internal fun mfaPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        impact: MfaPolicyImpact,
        baseUrl: String,
        policy: String = workspace.mfaPolicy,
        filter: MfaUserFilter = MfaUserFilter.ALL,
        error: String? = null,
        saved: Boolean = false,
    ): HTML.() -> Unit =
        mfaPageImpl(workspace, allWorkspaces, loggedInAs, impact, baseUrl, policy, filter, error, saved)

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
        toastMessage: String? = null,
    ): HTML.() -> Unit = applicationsListPageImpl(workspace, allWorkspaces, apps, loggedInAs, toastMessage)

    fun applicationDetailPage(page: ApplicationDetailPage): HTML.() -> Unit = applicationDetailPageView(page)

    fun applicationDeletePage(page: ApplicationDeletePage): HTML.() -> Unit = applicationDeletePageView(page)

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
        storedIconUrl: String? = application.iconUrl,
    ): HTML.() -> Unit =
        editApplicationPageImpl(workspace, application, allWorkspaces, loggedInAs, error, storedIconUrl)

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
        status: UserStatusFilter? = null,
        passkeyUserIds: Set<UserId> = emptySet(),
    ): HTML.() -> Unit =
        userListPageImpl(
            workspace,
            users,
            allWorkspaces,
            loggedInAs,
            UserListPaging(search, status, page, totalPages, totalCount, pageSize),
            passkeyUserIds,
        )

    fun createUserPage(
        workspace: Tenant,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
        error: String? = null,
        prefill: UserPrefill = UserPrefill(),
        inviteApps: List<Application> = emptyList(),
    ): HTML.() -> Unit = createUserPageImpl(workspace, allWorkspaces, loggedInAs, error, prefill, inviteApps)

    fun userDetailPage(page: UserDetailPage): HTML.() -> Unit = userDetailPageView(page)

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
    ): String = renderFragment { userProfileReadFragment(user, successMessage) }

    /** Returns the edit profile form section as an HTML fragment string. */
    fun userProfileEditFragment(
        workspace: Tenant,
        user: User,
        editError: String? = null,
    ): String = renderFragment { userProfileEditFragment(workspace, user, editError) }

    // ── Sessions & Audit ────────────────────────────────────────────────

    fun activeSessionsPage(
        page: SessionsPage,
        allWorkspaces: List<WorkspaceStub>,
        loggedInAs: String,
    ): HTML.() -> Unit = activeSessionsPageImpl(page, allWorkspaces, loggedInAs)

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
        values: SmtpFormValues = SmtpFormValues.from(workspace),
    ): HTML.() -> Unit = smtpSettingsPageImpl(workspace, allWorkspaces, loggedInAs, error, savedParam, values)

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

    fun roleDetailPage(page: RoleDetailPage): HTML.() -> Unit = roleDetailPageView(page)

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
        parentId: com.kauth.domain.model.GroupId? = null,
    ): HTML.() -> Unit = createGroupPageImpl(workspace, groups, allWorkspaces, loggedInAs, error, parentId)

    fun groupDetailPage(page: GroupDetailPage): HTML.() -> Unit = groupDetailPageView(page)

    // ── Security ────────────────────────────────────────────────────────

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
        toastMessage: String? = null,
    ): HTML.() -> Unit =
        apiKeysListPageImpl(workspace, apiKeys, allWorkspaces, loggedInAs, newKeyRaw, error, toastMessage)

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
        keyForm: ScimKeyForm = ScimKeyForm(),
    ): HTML.() -> Unit =
        scimProvisioningPageImpl(
            workspace,
            scimKeys,
            endpointUrl,
            allWorkspaces,
            loggedInAs,
            toastMessage,
            keyForm,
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
        usedBy: Map<com.kauth.domain.model.ResourceServerId, List<com.kauth.domain.model.AuthorizedApplication>>,
        toastMessage: String? = null,
    ): HTML.() -> Unit = resourceServersListPageImpl(workspace, allWorkspaces, loggedInAs, resources, usedBy, toastMessage)

    fun resourceServerFormPage(page: ApiFormPage): HTML.() -> Unit = apiFormPageView(page)

    fun resourceServerDeletePage(page: ApiDeletePage): HTML.() -> Unit = apiDeletePageView(page)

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
