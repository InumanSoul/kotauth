package com.kauth.domain.service

import com.kauth.domain.model.AccessType
import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationBackup
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.BackupExportV1
import com.kauth.domain.model.BotCheckConfig
import com.kauth.domain.model.DEFAULT_OIDC_SCOPES
import com.kauth.domain.model.GrantType
import com.kauth.domain.model.Group
import com.kauth.domain.model.GroupBackup
import com.kauth.domain.model.GroupId
import com.kauth.domain.model.IdentityProvider
import com.kauth.domain.model.LoginLayout
import com.kauth.domain.model.ProviderKey
import com.kauth.domain.model.ProviderKind
import com.kauth.domain.model.PublicBaseUrl
import com.kauth.domain.model.RequiredAction
import com.kauth.domain.model.ResourceServerId
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleId
import com.kauth.domain.model.RoleScope
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.model.TenantClaimMapper
import com.kauth.domain.model.TenantKey
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.model.User
import com.kauth.domain.model.UserAttribute
import com.kauth.domain.model.UserBackup
import com.kauth.domain.model.UserId
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.AssetStore
import com.kauth.domain.port.AuditLogPort
import com.kauth.domain.port.GroupRepository
import com.kauth.domain.port.IdentityProviderRepository
import com.kauth.domain.port.ImageProcessor
import com.kauth.domain.port.PortalConfigRepository
import com.kauth.domain.port.ResourceServerRepository
import com.kauth.domain.port.RoleRepository
import com.kauth.domain.port.TenantClaimMapperRepository
import com.kauth.domain.port.TenantEmailBrandingRepository
import com.kauth.domain.port.TenantKeyRepository
import com.kauth.domain.port.TenantProvisioningPort
import com.kauth.domain.port.TenantRepository
import com.kauth.domain.port.ThemeRepository
import com.kauth.domain.port.TransactionRunner
import com.kauth.domain.port.UserAttributeRepository
import com.kauth.domain.port.UserRepository
import com.kauth.domain.util.validateSignInBranding
import com.kauth.domain.util.validateTenantTheme
import java.time.Instant

/**
 * Domain service that materialises a [BackupExportV1] as a fresh tenant on this
 * deployment. Always creates a NEW tenant — in-place restore is deferred to v1.10.x.
 *
 * **Atomicity.** All writes happen inside a single [TransactionRunner.runInTransaction]
 * block. Any exception triggers a full rollback; partial imports are impossible.
 *
 * **ID remapping.** The export carries no database IDs; entities reference each
 * other by natural keys (slug, username, role name, group path, clientId). The
 * importer builds in-memory name→ID lookups as it inserts each row, then resolves
 * cross-entity references in dependency order:
 *
 *   1. Tenant (slug, settings, security config, theme, portal config)
 *   2. Signing keys from [BackupExportV1.signingKeys], when the export carried them
 *   3. Applications (need tenant id; provide clientId → newAppPk lookup)
 *   4. Roles, two passes:
 *        a. Insert all roles (no composite links yet)
 *        b. Apply parent→child mappings using the now-complete name→id lookup
 *   5. Groups, topologically sorted by parent path so parents exist before children
 *   6. Group→role assignments
 *   7. Users
 *   8. User attributes
 *   9. User→role assignments
 *  10. User→group memberships
 *  11. Claim mappers
 *  12. Identity providers (clientSecret intentionally left blank, enabled=false —
 *      operator re-enters secret in admin UI before re-enabling)
 *  13. Audit log (append-only)
 *  14. [TenantProvisioningPort]: an active signing key when none was imported, and the
 *      built-in clients pointed at this deployment, so the tenant works without a restart
 */
class BackupImporterService(
    private val tenantRepository: TenantRepository,
    private val userRepository: UserRepository,
    private val applicationRepository: ApplicationRepository,
    private val roleRepository: RoleRepository,
    private val groupRepository: GroupRepository,
    private val claimMapperRepository: TenantClaimMapperRepository,
    private val identityProviderRepository: IdentityProviderRepository,
    private val tenantKeyRepository: TenantKeyRepository,
    private val themeRepository: ThemeRepository,
    private val portalConfigRepository: PortalConfigRepository,
    private val userAttributeRepository: UserAttributeRepository,
    private val emailBrandingRepository: TenantEmailBrandingRepository,
    private val auditLogPort: AuditLogPort?,
    // Optional, mirroring the exporter: a deployment can run without resource servers wired.
    private val resourceServerRepository: ResourceServerRepository? = null,
    private val transactionRunner: TransactionRunner,
    private val tenantProvisioning: TenantProvisioningPort? = null,
    assetStore: AssetStore? = null,
    imageProcessor: ImageProcessor? = null,
) {
    private val backupAssets = BackupAssets(assetStore, imageProcessor)

    /**
     * @param export decoded payload to import
     * @param newSlug destination tenant slug — must not already exist
     * @param currentSchemaVersion Flyway head V-number on the destination
     */
    fun import(
        export: BackupExportV1,
        newSlug: String,
        currentSchemaVersion: Int,
    ): BackupResult<ImportSummary> {
        when (val compat = BackupCompatibilityMatrix.check(export.schemaVersion, currentSchemaVersion)) {
            is CompatibilityResult.RejectBreaking ->
                return BackupResult.Failure(
                    BackupError.SchemaTooNew(compat.exportSchemaVersion, compat.currentSchemaVersion),
                )
            else -> Unit
        }

        if (tenantRepository.existsBySlug(newSlug)) {
            return BackupResult.Failure(BackupError.SlugConflict(newSlug))
        }

        val check = checkBackup(export)
        if (check.refused.isNotEmpty()) {
            return BackupResult.Failure(BackupError.Refused(check.refused))
        }

        return try {
            val summary = transactionRunner.runInTransaction { performImport(export, newSlug) }
            BackupResult.Success(summary.copy(kept = check.kept))
        } catch (e: IllegalStateException) {
            BackupResult.Failure(BackupError.InvalidPayload(e.message ?: "invalid backup payload"))
        }
    }

    private fun performImport(
        export: BackupExportV1,
        newSlug: String,
    ): ImportSummary {
        val tb = export.tenant

        val createdTenant =
            tenantRepository.create(
                slug = newSlug,
                displayName = tb.displayName,
                issuerUrl = tb.issuerUrl,
            )

        val fullTenant =
            createdTenant.copy(
                publicBaseUrl =
                    tb.publicBaseUrl?.let {
                        (PublicBaseUrl.parse(it) as? PublicBaseUrl.Result.Valid)?.origin
                            ?: error(
                                "Backup import rejected: the workspace's public domain '$it' is not a valid origin.",
                            )
                    },
                tokenExpirySeconds = tb.tokenExpirySeconds,
                refreshTokenExpirySeconds = tb.refreshTokenExpirySeconds,
                registrationEnabled = tb.registrationEnabled,
                emailVerificationRequired = tb.emailVerificationRequired,
                nameFormat = tb.nameFormat,
                maxConcurrentSessions = tb.maxConcurrentSessions,
                securityConfig =
                    with(tb.securityConfig) {
                        SecurityConfig(
                            passwordMinLength = passwordMinLength,
                            passwordRequireSpecial = passwordRequireSpecial,
                            passwordRequireUppercase = passwordRequireUppercase,
                            passwordRequireNumber = passwordRequireNumber,
                            passwordHistoryCount = passwordHistoryCount,
                            passwordMaxAgeDays = passwordMaxAgeDays,
                            passwordBlacklistEnabled = passwordBlacklistEnabled,
                            mfaPolicy = mfaPolicy,
                            lockoutMaxAttempts = lockoutMaxAttempts,
                            lockoutDurationMinutes = lockoutDurationMinutes,
                            corsAllowCredentials = corsAllowCredentials,
                            hibpCheckEnabled = hibpCheckEnabled,
                            magicLinkEnabled = magicLinkEnabled,
                            magicLinkTokenTtlMinutes = magicLinkTokenTtlMinutes,
                            passwordLoginEnabled = passwordLoginEnabled,
                            emailOtpSignupEnabled = emailOtpSignupEnabled,
                            emailOtpLockoutThreshold = emailOtpLockoutThreshold,
                            emailOtpLoginEnabled = emailOtpLoginEnabled,
                            loginIdentifierMode = loginIdentifierMode,
                            usernameChangeEnabled = usernameChangeEnabled,
                            signInFlow = signInFlow,
                        )
                    },
                smtpHost = tb.smtp.host,
                smtpPort = tb.smtp.port,
                smtpUsername = tb.smtp.username,
                smtpPassword = null,
                smtpFromAddress = tb.smtp.fromAddress,
                smtpFromName = tb.smtp.fromName,
                smtpTlsEnabled = tb.smtp.tlsEnabled,
                smtpEnabled = false,
                // Off until an operator re-enters the secret key, which a backup never carries.
                botCheck =
                    tb.botCheck?.let {
                        BotCheckConfig(
                            enabled = false,
                            provider = it.provider,
                            siteKey = it.siteKey,
                            failOpen = it.failOpen,
                        )
                    } ?: BotCheckConfig(),
            )
        tenantRepository.update(fullTenant)
        val images = backupAssets.prepareImport(tb.assets, tb.slug, createdTenant)

        val importedTheme =
            with(tb.theme) {
                TenantTheme(
                    accentColor = accentColor,
                    accentHoverColor = accentHoverColor,
                    accentForeground = accentForeground,
                    bgDeep = bgDeep,
                    surface = surface,
                    bgInput = bgInput,
                    borderColor = borderColor,
                    borderRadius = borderRadius,
                    textPrimary = textPrimary,
                    textMuted = textMuted,
                    fontFamily = fontFamily,
                    logoUrl = images.rewrite(logoUrl, "theme logoUrl"),
                    faviconUrl = images.rewrite(faviconUrl, "theme faviconUrl"),
                    defaultLocale = defaultLocale,
                    loginLayout =
                        runCatching { LoginLayout.valueOf(loginLayout) }
                            .getOrDefault(LoginLayout.CENTERED),
                    loginBackgroundUrl = images.rewrite(loginBackgroundUrl, "theme loginBackgroundUrl"),
                    loginTagline = loginTagline,
                    errorColor = errorColor,
                    successColor = successColor,
                    showSignInApp = showSignInApp,
                )
            }
        validateTenantTheme(importedTheme)?.let { error("theme: $it") }
        themeRepository.upsert(createdTenant.id, importedTheme)
        images.storeWorkspaceImages()

        portalConfigRepository.upsert(
            createdTenant.id,
            com.kauth.domain.model.PortalConfig(
                layout =
                    runCatching {
                        com.kauth.domain.model.PortalLayout
                            .valueOf(tb.portalConfig.layout)
                    }.getOrDefault(com.kauth.domain.model.PortalLayout.SIDEBAR),
            ),
        )

        tb.emailBranding?.let { eb ->
            emailBrandingRepository.upsert(
                com.kauth.domain.model.TenantEmailBranding(
                    tenantId = createdTenant.id,
                    brandName = eb.brandName,
                    brandColorHex = eb.brandColorHex,
                    brandLogoUrl = images.clearAssetPath(eb.brandLogoUrl, "email brandLogoUrl"),
                    supportEmail = eb.supportEmail,
                    fromDisplayName = eb.fromDisplayName,
                ),
            )
        }

        export.signingKeys?.forEach { keyBackup ->
            tenantKeyRepository.save(
                TenantKey(
                    id = null,
                    tenantId = createdTenant.id,
                    keyId = keyBackup.keyId,
                    algorithm = keyBackup.algorithm,
                    publicKeyPem = keyBackup.publicKeyPem,
                    privateKeyPem = keyBackup.privateKeyPem,
                    enabled = keyBackup.enabled,
                    active = keyBackup.active,
                    createdAt = keyBackup.createdAt?.let(Instant::ofEpochSecond),
                ),
            )
        }

        // Created before applications: an authorization is a link from a client to a resource
        // server, so the resource server has to have a primary key before the client can name it.
        val resourceServerPkByIdentifier: MutableMap<String, ResourceServerId> = mutableMapOf()
        if (resourceServerRepository != null) {
            export.resourceServers.forEach { rsb ->
                val created =
                    resourceServerRepository.create(
                        tenantId = createdTenant.id,
                        identifier = rsb.identifier,
                        name = rsb.name,
                        description = rsb.description,
                        scopes = rsb.scopes,
                        scopeDescriptions = rsb.scopeDescriptions,
                    )
                if (!rsb.enabled) {
                    created.id?.let { resourceServerRepository.setEnabled(createdTenant.id, it, false) }
                }
                created.id?.let { resourceServerPkByIdentifier[rsb.identifier] = it }
            }
        }

        val appPkByClientId: MutableMap<String, ApplicationId> = mutableMapOf()
        export.applications.forEach { ab ->
            val accessType = AccessType.fromValue(ab.accessType)
            // Backups written before grant types existed carry no grantTypes field; derive
            // the same defaults an in-place upgrade would have assigned for this access type.
            // An explicit list is trusted as-is — silently dropping an unrecognized value would
            // restore a client with fewer grants than the backup recorded.
            val grants =
                if (ab.grantTypes != null) {
                    val unknown = ab.grantTypes.filter { GrantType.fromValue(it) == null }
                    if (unknown.isNotEmpty()) {
                        error(
                            "Application '${ab.clientId}' has unrecognized grant type(s): " +
                                unknown.joinToString(", "),
                        )
                    }
                    ab.grantTypes.mapNotNull { GrantType.fromValue(it) }.toSet()
                } else {
                    GrantType.defaultsFor(accessType)
                }
            validateSignInBranding(ab.loginTagline, ab.brandColor)?.let {
                error("Application '${ab.clientId}': $it")
            }
            val saved =
                applicationRepository.create(
                    tenantId = createdTenant.id,
                    clientId = ab.clientId,
                    name = ab.name,
                    description = ab.description,
                    accessType = accessType.value,
                    redirectUris = ab.redirectUris,
                    grantTypes = grants,
                    clientSecretHash = null,
                    audience = ab.audience,
                    consentRequired = ab.consentRequired,
                    loginTagline = ab.loginTagline,
                    brandColor = ab.brandColor,
                )
            val finalApp =
                if (!ab.enabled) {
                    applicationRepository.setEnabled(saved.id, false)
                    saved.copy(enabled = false)
                } else {
                    saved
                }
            appPkByClientId[finalApp.clientId] = finalApp.id
            restoreLauncherFields(
                finalApp,
                ab.copy(iconUrl = images.rewrite(ab.iconUrl, "application '${ab.clientId}' iconUrl")),
            )
            restoreAuthorizedResources(finalApp.id, ab, resourceServerPkByIdentifier)
        }

        images.storeApplicationIcons(appPkByClientId)

        val rolePkByName: MutableMap<RoleScopedKey, RoleId> = mutableMapOf()
        export.roles.forEach { rb ->
            val scope = RoleScope.fromValue(rb.scope)
            val clientPk =
                rb.clientId?.let { appPkByClientId[it] }
                    ?: if (scope == RoleScope.CLIENT) {
                        error(
                            "Role '${rb.name}' is CLIENT-scoped but referenced clientId '${rb.clientId}' was not exported",
                        )
                    } else {
                        null
                    }
            val saved =
                roleRepository.save(
                    Role(
                        id = null,
                        tenantId = createdTenant.id,
                        name = rb.name,
                        description = rb.description,
                        scope = scope,
                        clientId = clientPk,
                    ),
                )
            val savedId = saved.id ?: error("RoleRepository.save returned a role with null id for '${rb.name}'")
            rolePkByName[RoleScopedKey(rb.name, scope, rb.clientId)] = savedId
        }

        export.roles.forEach { rb ->
            if (rb.childRoleNames.isEmpty()) return@forEach
            val parentScope = RoleScope.fromValue(rb.scope)
            val parentId =
                rolePkByName[RoleScopedKey(rb.name, parentScope, rb.clientId)]
                    ?: error("Parent role '${rb.name}' missing from name→id lookup")
            rb.childRoleNames.forEach { childName ->
                val childId =
                    rolePkByName.entries.firstOrNull { it.key.name == childName }?.value
                        ?: error("Child role '$childName' (parent '${rb.name}') was not in this export")
                roleRepository.addChildRole(parentId, childId)
            }
        }

        val groupPkByPath: MutableMap<String, GroupId> = mutableMapOf()
        topologicalGroups(export.groups).forEach { gb ->
            val parentPk = gb.parentGroupPath?.let { groupPkByPath[it] }
            if (gb.parentGroupPath != null && parentPk == null) {
                error("Group '${gb.name}' references missing parent path '${gb.parentGroupPath}'")
            }
            val saved =
                groupRepository.save(
                    Group(
                        id = null,
                        tenantId = createdTenant.id,
                        name = gb.name,
                        description = gb.description,
                        parentGroupId = parentPk,
                        attributes = gb.attributes,
                        externalId = gb.externalId,
                    ),
                )
            val savedId = saved.id ?: error("GroupRepository.save returned a group with null id for '${gb.name}'")
            val ownPath = if (gb.parentGroupPath == null) gb.name else "${gb.parentGroupPath}/${gb.name}"
            groupPkByPath[ownPath] = savedId

            gb.roleNames.forEach { roleName ->
                val roleId = lookupRoleId(roleName, rolePkByName)
                groupRepository.assignRoleToGroup(savedId, roleId)
            }
        }

        // Backups predating v1.24.0 carry usernames the format rule now forbids ("John Doe").
        // Migration V66 rewrites exactly those rows in place on the upgrade path; this applies
        // the same rewrite on the restore path, so a supported import is not a dead end. Every
        // change is reported in the ImportSummary — the objection to rewriting identifiers is
        // that it happens silently, and this does not.
        //
        // Two cases V66 aborts on abort here too, because neither is a cosmetic difference:
        // a username that collapses to nothing leaves a user who can never sign in by username,
        // and two that collapse together would merge or drop an identity row.
        val usernameRewrites =
            export.users.mapNotNull { ub ->
                val rewritten = UsernamePolicy.rewriteLegacy(ub.username)
                if (rewritten == ub.username) null else UsernameRewrite(ub.username, rewritten, ub.email)
            }

        val unrewritable =
            export.users.mapNotNull { ub ->
                val rewritten = UsernamePolicy.rewriteLegacy(ub.username)
                when (UsernamePolicy.validate(rewritten)) {
                    null -> null
                    UsernamePolicy.Violation.TOO_LONG ->
                        "user record for email '${ub.email}' has a username of " +
                            "${rewritten.length} characters, over the ${UsernamePolicy.MAX_LENGTH} limit"
                    UsernamePolicy.Violation.INVALID_FORMAT ->
                        "user record for email '${ub.email}' has username '${clip(ub.username)}', which " +
                            "rewrites to '${clip(rewritten)}' — usually a username made entirely of " +
                            "characters outside ${UsernamePolicy.USERNAME_PATTERN.pattern}, such " +
                            "as a non-Latin script"
                }
            }
        if (unrewritable.isNotEmpty()) {
            error(
                "Backup import rejected: ${unrewritable.size} user record(s) have usernames that " +
                    "cannot be rewritten into a valid one. Rename these users on the source " +
                    "deployment and export again. Offending records: ${listForError(unrewritable)}.",
            )
        }

        val collisions =
            export.users
                .groupBy { UsernamePolicy.rewriteLegacy(it.username) }
                .filterValues { it.size > 1 }
                .map { (rewritten, records) ->
                    "'${clip(rewritten)}' would be produced by ${records.size} records: " +
                        records.joinToString(", ") { "'${clip(it.username)}' (${it.email})" }
                }
        if (collisions.isNotEmpty()) {
            error(
                "Backup import rejected: ${collisions.size} username(s) would collide after " +
                    "rewriting. Merging or dropping identity rows is not an acceptable restore " +
                    "outcome, so these must be de-duplicated on the source deployment and " +
                    "exported again. Collisions: ${listForError(collisions)}.",
            )
        }

        val badSubjects = invalidSubjects(export.users)
        if (badSubjects.isNotEmpty()) {
            error(
                "Backup import rejected: ${badSubjects.size} user record(s) carry a subject that is blank, " +
                    "too long or shared with another record. Offending records: ${listForError(badSubjects)}.",
            )
        }

        val crossNamespace = crossNamespaceCollisions(export.users)
        if (crossNamespace.isNotEmpty()) {
            error(
                "Backup import rejected: ${crossNamespace.size} username(s) are another user's email address. " +
                    "A workspace keeps usernames and emails in one namespace, so rename these users on the " +
                    "source deployment and export again. Collisions: ${listForError(crossNamespace)}.",
            )
        }

        val userPkByUsername: MutableMap<String, UserId> = mutableMapOf()
        export.users.forEach { ub ->
            val normalizedUsername = UsernamePolicy.rewriteLegacy(ub.username)
            val saved =
                userRepository.save(
                    User(
                        id = null,
                        tenantId = createdTenant.id,
                        username = normalizedUsername,
                        email = ub.email,
                        fullName = ub.fullName,
                        passwordHash = ub.passwordHash,
                        emailVerified = ub.emailVerified,
                        enabled = ub.enabled,
                        requiredActions = ub.requiredActions.mapNotNull { parseRequiredAction(it) }.toSet(),
                        lastPasswordChangeAt = ub.lastPasswordChangeAt?.let(Instant::ofEpochSecond),
                        mfaEnabled = false,
                        createdAt = ub.createdAt?.let(Instant::ofEpochSecond),
                        externalId = ub.externalId,
                        givenName = ub.givenName,
                        familyName = ub.familyName,
                        subject = ub.subject,
                    ),
                )
            val savedId =
                saved.id ?: error("UserRepository.save returned a user with null id for '$normalizedUsername'")
            // Audit events reference the ORIGINAL exported username (pre-normalization), so a
            // legacy backup with mixed-case usernames must resolve under that key too. Keying on
            // the original first (see lookup below) avoids two different original usernames that
            // normalize to the same value from clobbering each other's resolution.
            userPkByUsername[normalizedUsername] = savedId
            userPkByUsername[ub.username] = savedId

            ub.customAttributes.forEach { (key, value) ->
                userAttributeRepository.upsert(
                    UserAttribute(
                        userId = savedId,
                        tenantId = createdTenant.id,
                        key = key,
                        value = value,
                        updatedAt = Instant.now(),
                    ),
                )
            }

            ub.roleNames.forEach { roleName ->
                roleRepository.assignRoleToUser(savedId, lookupRoleId(roleName, rolePkByName))
            }

            ub.groupPaths.forEach { path ->
                val groupId =
                    groupPkByPath[path]
                        ?: error("User '${ub.username}' references missing group path '$path'")
                groupRepository.addUserToGroup(savedId, groupId)
            }
        }

        export.claimMappers.forEach { cm ->
            claimMapperRepository.upsert(
                TenantClaimMapper(
                    tenantId = createdTenant.id,
                    attributeKey = cm.attributeKey,
                    claimName = cm.claimName,
                    includeInAccess = cm.includeInAccess,
                    includeInId = cm.includeInId,
                ),
            )
        }

        export.socialProviders.forEach { sp ->
            // Only the compiled-in adapters can be imported. A key with no adapter would persist a
            // row that no admin page lists and no delete route accepts — an orphan re-exported forever.
            val provider = ProviderKey.of(sp.provider)?.takeIf { it in ProviderKey.RESERVED } ?: return@forEach
            identityProviderRepository.save(
                IdentityProvider(
                    id = null,
                    tenantId = createdTenant.id,
                    provider = provider,
                    clientId = sp.clientId,
                    clientSecret = "",
                    // Stays disabled regardless of what the backup recorded: the secret is never
                    // exported, and an enabled provider with no secret fails at the first login
                    // rather than at configuration time. The operator re-enables it after
                    // supplying the secret, which is also when the rest of this becomes live.
                    enabled = false,
                    kind =
                        sp.kind?.let { k -> ProviderKind.entries.firstOrNull { it.name == k } } ?: ProviderKind.OAUTH2,
                    displayName = sp.displayName,
                    issuer = sp.issuer,
                    authorizationEndpoint = sp.authorizationEndpoint,
                    tokenEndpoint = sp.tokenEndpoint,
                    jwksUri = sp.jwksUri,
                    scopes = sp.scopes ?: DEFAULT_OIDC_SCOPES,
                    jitEnabled = sp.jitEnabled,
                    jitAllowedDomains = sp.jitAllowedDomains,
                    trustEmailClaim = sp.trustEmailClaim,
                ),
            )
        }

        export.auditLog?.forEach { ev ->
            auditLogPort?.record(
                AuditEvent(
                    tenantId = createdTenant.id,
                    userId =
                        ev.username?.let { userPkByUsername[it] ?: userPkByUsername[UsernamePolicy.normalize(it)] },
                    clientId = ev.clientId?.let { appPkByClientId[it] },
                    eventType =
                        runCatching { AuditEventType.valueOf(ev.eventType) }
                            .getOrNull()
                            ?.takeIf { it != AuditEventType.UNKNOWN } ?: return@forEach,
                    ipAddress = ev.ipAddress,
                    userAgent = ev.userAgent,
                    details = ev.details,
                    createdAt = Instant.ofEpochSecond(ev.createdAt),
                ),
            )
        }

        tenantProvisioning?.provision(createdTenant)

        return ImportSummary(
            newTenantSlug = newSlug,
            users = export.users.size,
            applications = export.applications.size,
            roles = export.roles.size,
            groups = export.groups.size,
            claimMappers = export.claimMappers.size,
            socialProviders = export.socialProviders.size,
            resourceServers = if (resourceServerRepository != null) export.resourceServers.size else 0,
            signingKeys = export.signingKeys?.size ?: 0,
            auditEvents = export.auditLog?.size ?: 0,
            usernameRewrites = usernameRewrites,
            usersWithNewSubject = export.users.count { it.subject == null },
            clearedImageUrls = images.clearedImageUrls,
        )
    }

    private fun lookupRoleId(
        name: String,
        rolePkByName: Map<RoleScopedKey, RoleId>,
    ): RoleId {
        val (clientId, plainName) =
            if (name.contains('/')) {
                val parts = name.split('/', limit = 2)
                parts[0] to parts[1]
            } else {
                null to name
            }
        return rolePkByName.entries
            .firstOrNull {
                it.key.name == plainName && it.key.clientId == clientId
            }?.value
            ?: error("Role reference '$name' could not be resolved within this export")
    }

    private fun parseRequiredAction(raw: String): RequiredAction? =
        runCatching { RequiredAction.valueOf(raw) }.getOrNull()

    /**
     * Returns groups in an order that guarantees every parent is processed before
     * its children. Catches cycles and missing parents up front so the inner write
     * loop never has to recover.
     */
    private fun topologicalGroups(groups: List<GroupBackup>): List<GroupBackup> {
        val byPath: Map<String, GroupBackup> =
            groups.associateBy { gb ->
                if (gb.parentGroupPath == null) gb.name else "${gb.parentGroupPath}/${gb.name}"
            }
        val visited = mutableSetOf<String>()
        val result = mutableListOf<GroupBackup>()

        fun visit(
            path: String,
            stack: Set<String>,
        ) {
            if (path in visited) return
            check(path !in stack) { "Group hierarchy contains a cycle including '$path'" }
            val gb = byPath[path] ?: error("Group path '$path' referenced but not present in export")
            val parentPath = gb.parentGroupPath
            if (parentPath != null) visit(parentPath, stack + path)
            visited += path
            result += gb
        }
        byPath.keys.forEach { visit(it, emptySet()) }
        return result
    }

    private data class RoleScopedKey(
        val name: String,
        val scope: RoleScope,
        val clientId: String?,
    )

    /**
     * `create` cannot set the launcher fields or the token lifetime, so anything non-default needs a
     * follow-up `update`. Skipped entirely when the backup carries only defaults, which keeps
     * pre-1.26 restores to the same single insert they always did.
     */
    private fun restoreLauncherFields(
        app: Application,
        ab: ApplicationBackup,
    ) {
        val hasLauncherConfig =
            ab.launcherUrl != null ||
                ab.iconUrl != null ||
                !ab.launcherVisible ||
                ab.launcherDisplayOrder != 0 ||
                ab.tokenExpiryOverride != null
        if (!hasLauncherConfig) return
        applicationRepository.update(
            appId = app.id,
            name = app.name,
            description = app.description,
            accessType = app.accessType.value,
            redirectUris = app.redirectUris,
            grantTypes = app.grantTypes,
            launcherUrl = ab.launcherUrl,
            iconUrl = ab.iconUrl,
            launcherVisible = ab.launcherVisible,
            launcherDisplayOrder = ab.launcherDisplayOrder,
            audience = ab.audience,
            tokenExpiryOverride = ab.tokenExpiryOverride,
            consentRequired = app.consentRequired,
            loginTagline = app.loginTagline,
            brandColor = app.brandColor,
        )
    }

    /**
     * Rebuilds which APIs a client may request tokens for and which scopes it holds on each.
     *
     * An identifier the backup names but this export never carried is skipped rather than
     * failing the restore: the resource server list is new in 1.26, so a client authorization
     * can legitimately outlive the API it points at in a hand-assembled or partial payload.
     */
    private fun restoreAuthorizedResources(
        appPk: ApplicationId,
        ab: ApplicationBackup,
        resourceServerPkByIdentifier: Map<String, ResourceServerId>,
    ) {
        val repo = resourceServerRepository ?: return
        if (ab.authorizedResources.isEmpty()) return
        val resolved =
            ab.authorizedResources.mapNotNull { ar ->
                resourceServerPkByIdentifier[ar.resourceIdentifier]?.let { ar to it }
            }
        if (resolved.isEmpty()) return

        repo.setAuthorizedResources(appPk, resolved.map { it.second })?.let {
            error("Application '${ab.clientId}' could not be authorized against its APIs: $it")
        }
        // Authorizing grants every scope the resource server declares, so this narrowing is not
        // optional: swallowing a failure here would restore the client with MORE scopes than the
        // backup recorded, which is precisely the over-granting ADR-23 exists to prevent.
        resolved.forEach { (ar, rsPk) ->
            repo.setAllowedScopes(appPk, rsPk, ar.scopes.toSet())?.let {
                error(
                    "Application '${ab.clientId}' could not be restricted to its recorded scopes " +
                        "on API '${ar.resourceIdentifier}': $it",
                )
            }
        }
    }
}

/**
 * Lightweight summary returned after a successful import. The CLI prints it,
 * the route layer renders it in the admin UI confirmation page, and the future
 * MCP tool will return it as the structured response.
 */
data class ImportSummary(
    val newTenantSlug: String,
    val users: Int,
    val applications: Int,
    val roles: Int,
    val groups: Int,
    val claimMappers: Int,
    val socialProviders: Int,
    /** Zero when no resource-server repository is wired, whatever the backup carried. */
    val resourceServers: Int = 0,
    val signingKeys: Int,
    val auditEvents: Int,
    /**
     * Usernames the restore had to rewrite to satisfy the format rule, one entry per changed
     * record. Empty for any backup taken from v1.24.0 onward. An operator reads this to find
     * out which stored references on their side now point at a username that no longer exists.
     */
    val usernameRewrites: List<UsernameRewrite> = emptyList(),
    /**
     * Users the backup carried no `sub` for (taken before v1.31.0), who therefore got a new one.
     * A relying party that keys records on `sub` must relink these users.
     */
    val usersWithNewSubject: Int = 0,
    /** Image URLs pointing at an upload the backup did not carry, cleared on restore; `field: url` each. */
    val clearedImageUrls: List<String> = emptyList(),
    /** Legacy values the restore kept as they were, one line each; the current rules would not accept them. */
    val kept: List<String> = emptyList(),
)

/** One username the importer rewrote, with the email that identifies whose record it was. */
data class UsernameRewrite(
    val from: String,
    val to: String,
    val email: String,
)

private const val MAX_LISTED_OFFENDERS = 20
private const val MAX_QUOTED_USERNAME = 64

/** Keeps a restore error readable when a backup has hundreds of bad or very long usernames. */
private fun listForError(items: List<String>): String {
    val listed = items.take(MAX_LISTED_OFFENDERS).joinToString("; ")
    val rest = items.size - MAX_LISTED_OFFENDERS
    return if (rest > 0) "$listed; and $rest more" else listed
}

private fun clip(username: String): String =
    if (username.length <= MAX_QUOTED_USERNAME) username else username.take(MAX_QUOTED_USERNAME) + "…"

/** Usernames, as the import will write them, that are another record's email address. */
private fun crossNamespaceCollisions(users: List<UserBackup>): List<String> {
    val byEmail = users.groupBy { it.email.trim().lowercase() }
    return users.mapNotNull { ub ->
        val username = UsernamePolicy.rewriteLegacy(ub.username)
        byEmail[username].orEmpty().firstOrNull { it !== ub }?.let {
            "'${clip(username)}' is the username of the record for '${ub.email}' and the email of another record"
        }
    }
}

/** Subjects a restore can't write: against [com.kauth.domain.model.UserSubject], or carried by two records. */
private fun invalidSubjects(users: List<UserBackup>): List<String> {
    val counts = users.mapNotNull { it.subject }.groupingBy { it }.eachCount()
    return users.mapNotNull { ub ->
        val subject = ub.subject ?: return@mapNotNull null
        com.kauth.domain.model.UserSubject.problemWith(subject)?.let {
            return@mapNotNull "user record for email '${ub.email}': $it"
        }
        if ((counts[subject] ?: 0) > 1) {
            "user record for email '${ub.email}' shares subject '${clip(subject)}' with another record"
        } else {
            null
        }
    }
}
