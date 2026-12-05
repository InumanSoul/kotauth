package com.kauth.domain.service

import com.kauth.domain.model.Application
import com.kauth.domain.model.ApplicationId
import com.kauth.domain.model.AuditActor
import com.kauth.domain.model.AuditEvent
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.RequiredAction
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.domain.model.UserStatusFilter
import com.kauth.domain.model.UserSubject
import com.kauth.domain.model.by
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.AuditLogPort
import com.kauth.domain.port.EmailPort
import com.kauth.domain.port.PasswordHasher
import com.kauth.domain.port.PasswordPolicyPort
import com.kauth.domain.port.SessionRepository
import com.kauth.domain.port.TenantRepository
import com.kauth.domain.port.UserRepository
import com.kauth.domain.util.isHttpUrl

class AdminUserService(
    private val tenantRepository: TenantRepository,
    private val userRepository: UserRepository,
    private val sessionRepository: SessionRepository,
    private val passwordHasher: PasswordHasher,
    private val auditLog: AuditLogPort,
    private val credentialFlowService: CredentialFlowService,
    private val collisionCheck: IdentifierCollisionCheck,
    private val usernameGenerator: UsernameGenerator,
    private val passwordPolicy: PasswordPolicyPort? = null,
    private val emailPort: EmailPort? = null,
    private val applicationRepository: ApplicationRepository? = null,
) {
    private val usernameRules = UsernameRules(userRepository, collisionCheck)

    /** Revoking sessions from the console. */
    val sessions = AdminSessionService(sessionRepository, auditLog)

    /** The user whose `sub` is exactly [subject] in [tenantId], or null. */
    fun findBySubject(
        tenantId: TenantId,
        subject: String,
    ): User? = userRepository.findBySubject(tenantId, subject)

    fun createUser(
        tenantId: TenantId,
        username: String,
        email: String,
        fullName: String,
        password: String? = null,
        sendInvite: Boolean = false,
        baseUrl: String = "",
        externalId: String? = null,
        givenName: String? = null,
        familyName: String? = null,
        // A `sub` the caller chooses (seeds, migrations from another IdP); null assigns a UUID.
        subject: String? = null,
        // False lets a caller that holds this create inside its own DB transaction (SCIM's
        // create-then-enable/disable pair) defer the SMTP round-trip until after it commits,
        // via dispatchPendingInvite. Every other caller keeps the send-inline default.
        dispatchInvite: Boolean = true,
        // The application the invitee returns to after accepting; null sends them to the account portal.
        inviteApplicationId: ApplicationId? = null,
        actor: AuditActor? = null,
    ): AdminResult<User> {
        val tenant =
            tenantRepository.findById(tenantId)
                ?: return AdminResult.Failure(AdminError.NotFound("Workspace not found."))
        inviteApplicationProblem(inviteApplicationId, tenantId)?.let { return AdminResult.Failure(it) }

        if (!looksLikeEmail(email)) {
            return AdminResult.Failure(AdminError.Validation("A valid email address is required."))
        }
        val resolvedEmail = email.trim().lowercase()

        val resolvedUsername =
            when (val r = resolveNewUsername(tenantId, username, givenName, resolvedEmail)) {
                is AdminResult.Success -> r.value
                is AdminResult.Failure -> return r
            }
        val credentials =
            when (val r = initialCredentials(tenant, password, sendInvite)) {
                is AdminResult.Success -> r.value
                is AdminResult.Failure -> return r
            }
        newUserConflict(tenantId, resolvedUsername, resolvedEmail, subject)?.let { return AdminResult.Failure(it) }

        val user =
            userRepository.save(
                User(
                    tenantId = tenantId,
                    username = resolvedUsername,
                    email = resolvedEmail,
                    fullName = fullName.trim(),
                    passwordHash = credentials.passwordHash,
                    emailVerified = !sendInvite,
                    enabled = true,
                    requiredActions = credentials.requiredActions,
                    externalId = externalId,
                    givenName = givenName,
                    familyName = familyName,
                    subject = subject,
                ),
            )

        if (!sendInvite && passwordPolicy != null && tenant.passwordPolicyHistoryCount > 0) {
            passwordPolicy.recordPasswordHistory(user.id!!, tenantId, credentials.passwordHash)
        }

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = user.id,
                clientId = null,
                eventType = AuditEventType.ADMIN_USER_CREATED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("username" to resolvedUsername, "invite" to sendInvite.toString()),
            ).by(actor),
        )

        if (sendInvite && dispatchInvite && tenant.isSmtpReady) {
            dispatchInviteEmail(user, tenant, baseUrl, inviteApplicationId, actor)
        }

        return AdminResult.Success(user)
    }

    /** The username a new user gets: [username] normalized, or one generated when it is blank. */
    private fun resolveNewUsername(
        tenantId: TenantId,
        username: String,
        givenName: String?,
        email: String,
    ): AdminResult<String> {
        val resolved =
            if (username.isBlank()) {
                usernameGenerator.generate(tenantId, givenName, email)
            } else {
                UsernamePolicy.normalize(username)
            }
        val problem =
            when (UsernamePolicy.validate(resolved)) {
                UsernamePolicy.Violation.INVALID_FORMAT ->
                    "Username may only contain letters, digits, dots, underscores, hyphens, @, and +."
                UsernamePolicy.Violation.TOO_LONG ->
                    "Username must be ${UsernamePolicy.MAX_LENGTH} characters or fewer."
                null -> collisionCheck.check(tenantId, resolved, email)
            }
        return problem?.let { AdminResult.Failure(AdminError.Validation(it)) } ?: AdminResult.Success(resolved)
    }

    private data class InitialCredentials(
        val passwordHash: String,
        val requiredActions: Set<RequiredAction>,
    )

    /** An invitee gets the sentinel hash and sets their own password; anyone else gets [password]. */
    private fun initialCredentials(
        tenant: Tenant,
        password: String?,
        sendInvite: Boolean,
    ): AdminResult<InitialCredentials> {
        if (sendInvite) {
            return AdminResult.Success(
                InitialCredentials(User.SENTINEL_PASSWORD_HASH, setOf(RequiredAction.SET_PASSWORD)),
            )
        }
        if (!tenant.securityConfig.passwordLoginEnabled) {
            return AdminResult.Failure(
                AdminError.Validation("Password sign-in is disabled for this workspace. Send an invite instead."),
            )
        }
        val pw = password ?: return AdminResult.Failure(AdminError.Validation("Password is required."))
        val policyError =
            passwordPolicy?.validate(pw, tenant)
                ?: "Password must be at least ${tenant.passwordPolicyMinLength} characters."
                    .takeIf { passwordPolicy == null && pw.length < tenant.passwordPolicyMinLength }
        if (policyError != null) return AdminResult.Failure(AdminError.Validation(policyError))
        return AdminResult.Success(InitialCredentials(passwordHasher.hash(pw), emptySet()))
    }

    private fun newUserConflict(
        tenantId: TenantId,
        username: String,
        email: String,
        subject: String?,
    ): AdminError? =
        when {
            userRepository.existsByUsername(tenantId, username) ->
                AdminError.Conflict("Username '$username' is already taken.")
            userRepository.existsByEmail(tenantId, email) ->
                AdminError.Conflict("Email '$email' is already registered.")
            subject == null -> null
            else ->
                UserSubject.problemWith(subject)?.let { AdminError.Validation(it) }
                    ?: AdminError
                        .Conflict("Another user in this workspace already has that subject.")
                        .takeIf { userRepository.findBySubject(tenantId, subject) != null }
        }

    /**
     * Sends the invite email [createUser] would otherwise send inline, for a user created with
     * `dispatchInvite = false`. Exists so a caller holding a DB transaction across create — e.g.
     * SCIM provisioning, which must also roll back an enable/disable failure — can commit first
     * and only then pay for the SMTP round-trip, instead of holding a pool connection across it.
     * A no-op (not a failure) when there's no pending invite or SMTP isn't configured, mirroring
     * [createUser]'s own silent skip in those cases. Succeeds with whether the invite email went out.
     */
    fun dispatchPendingInvite(
        userId: UserId,
        tenantId: TenantId,
        baseUrl: String,
        applicationId: ApplicationId? = null,
    ): AdminResult<Boolean> {
        val tenant =
            tenantRepository.findById(tenantId)
                ?: return AdminResult.Failure(AdminError.NotFound("Workspace not found."))
        val user =
            userRepository.findById(userId, tenantId)
                ?: return AdminResult.Failure(AdminError.NotFound("User ${userId.value} not found."))

        val sent =
            RequiredAction.SET_PASSWORD in user.requiredActions &&
                tenant.isSmtpReady &&
                dispatchInviteEmail(user, tenant, baseUrl, applicationId)
        return AdminResult.Success(sent)
    }

    /** Every application in the workspace, to name the ones a user's sessions and roles belong to. */
    fun applications(tenantId: TenantId): List<Application> = applicationRepository?.findByTenantId(tenantId).orEmpty()

    /** Applications an invite can return the user to: enabled, with an http(s) launcher URL. */
    fun inviteApplications(tenantId: TenantId): List<Application> =
        applicationRepository
            ?.findByTenantId(tenantId)
            .orEmpty()
            .filter { it.enabled && it.launcherUrl?.let(::isHttpUrl) == true }
            .sortedBy { it.name.lowercase() }

    /** Maps an invite's `clientId` to its application in this workspace; a null client means no application. */
    fun resolveInviteApplication(
        tenantId: TenantId,
        clientId: String?,
    ): AdminResult<ApplicationId?> {
        if (clientId.isNullOrBlank()) return AdminResult.Success(null)
        val app =
            applicationRepository?.findByClientId(tenantId, clientId.trim())
                ?: return AdminResult.Failure(AdminError.Validation("Application not found in this workspace."))
        return AdminResult.Success(app.id)
    }

    private fun inviteApplicationProblem(
        applicationId: ApplicationId?,
        tenantId: TenantId,
    ): AdminError? {
        if (applicationId == null) return null
        val app = applicationRepository?.findById(applicationId)
        if (app?.tenantId == tenantId) return null
        return AdminError.Validation("Application not found in this workspace.")
    }

    private fun dispatchInviteEmail(
        user: User,
        tenant: Tenant,
        baseUrl: String,
        applicationId: ApplicationId? = null,
        actor: AuditActor? = null,
    ): Boolean =
        when (credentialFlowService.initiateInvite(user, tenant, baseUrl, applicationId)) {
            is SelfServiceResult.Success -> {
                auditLog.record(
                    AuditEvent(
                        tenantId = tenant.id,
                        userId = user.id,
                        clientId = null,
                        eventType = AuditEventType.USER_INVITE_SENT,
                        ipAddress = null,
                        userAgent = null,
                        details = mapOf("username" to user.username),
                    ).by(actor),
                )
                true
            }
            is SelfServiceResult.Failure -> false
        }

    fun resendInvite(
        userId: UserId,
        tenantId: TenantId,
        baseUrl: String,
        // Null keeps the application the previous invite carried.
        applicationId: ApplicationId? = null,
        actor: AuditActor? = null,
    ): AdminResult<Unit> {
        val tenant =
            tenantRepository.findById(tenantId)
                ?: return AdminResult.Failure(AdminError.NotFound("Workspace not found."))
        inviteApplicationProblem(applicationId, tenantId)?.let { return AdminResult.Failure(it) }
        val user =
            userRepository.findById(userId, tenantId)
                ?: return AdminResult.Failure(AdminError.NotFound("User ${userId.value} not found."))

        if (RequiredAction.SET_PASSWORD !in user.requiredActions) {
            return AdminResult.Failure(AdminError.Validation("This user does not have a pending invite."))
        }
        if (!tenant.isSmtpReady) {
            return AdminResult.Failure(AdminError.Validation("SMTP is not configured."))
        }

        return when (val result = credentialFlowService.initiateInvite(user, tenant, baseUrl, applicationId)) {
            is SelfServiceResult.Success -> {
                auditLog.record(
                    AuditEvent(
                        tenantId = tenantId,
                        userId = userId,
                        clientId = null,
                        eventType = AuditEventType.USER_INVITE_SENT,
                        ipAddress = null,
                        userAgent = null,
                        details = mapOf("username" to user.username, "action" to "resend"),
                    ).by(actor),
                )
                AdminResult.Success(Unit)
            }
            is SelfServiceResult.Failure ->
                AdminResult.Failure(AdminError.Validation(result.error.message))
        }
    }

    fun getUser(
        userId: UserId,
        tenantId: TenantId,
    ): AdminResult<User> =
        userRepository
            .findById(userId, tenantId)
            ?.let { AdminResult.Success(it) }
            ?: AdminResult.Failure(AdminError.NotFound("User ${userId.value} not found."))

    fun listUsers(
        tenantId: TenantId,
        search: String? = null,
        limit: Int = Int.MAX_VALUE,
        offset: Int = 0,
        status: UserStatusFilter? = null,
    ): List<User> = userRepository.findByTenantId(tenantId, search, limit, offset, status)

    /** Tenant-scoped username lookup — the indexed fast path for SCIM's `userName eq` filter. */
    fun findByUsername(
        tenantId: TenantId,
        username: String,
    ): User? = userRepository.findByUsername(tenantId, username)

    /**
     * Case-insensitive tenant-scoped username lookup — the indexed fast path for SCIM's
     * `userName eq` filter. Storage is always lowercase (see [UsernamePolicy]), but a connector
     * may resend the mixed-case value it originally submitted (e.g. an Okta/Entra UPN like
     * `Dave.Smith@corp.com`), and a case-sensitive lookup would tell it that user doesn't exist.
     */
    fun findByUsernameIgnoreCase(
        tenantId: TenantId,
        username: String,
    ): User? = userRepository.findByUsernameIgnoreCase(tenantId, username)

    /** Tenant-scoped external-id lookup — the indexed fast path for SCIM's `externalId eq` filter. */
    fun findByExternalId(
        tenantId: TenantId,
        externalId: String,
    ): User? = userRepository.findByExternalId(tenantId, externalId)

    fun countUsers(
        tenantId: TenantId,
        search: String? = null,
        status: UserStatusFilter? = null,
    ): Long = userRepository.countByTenantId(tenantId, search, status)

    fun toggleUserEnabled(
        userId: UserId,
        tenantId: TenantId,
        actor: AuditActor? = null,
    ): AdminResult<Unit> {
        val user =
            userRepository.findById(userId, tenantId)
                ?: return AdminResult.Failure(AdminError.NotFound("User ${userId.value} not found."))
        return setUserEnabled(userId, tenantId, !user.enabled, actor)
    }

    fun sendTestEmail(
        tenantId: TenantId,
        recipientEmail: String,
        actor: AuditActor? = null,
    ): AdminResult<Unit> {
        val tenant =
            tenantRepository.findById(tenantId)
                ?: return AdminResult.Failure(AdminError.NotFound("Workspace not found."))
        if (!tenant.isSmtpReady) {
            return AdminResult.Failure(AdminError.Validation("SMTP is not configured for this workspace."))
        }
        val port =
            emailPort
                ?: return AdminResult.Failure(AdminError.Validation("Email delivery is not available."))
        return try {
            port.sendTestEmail(
                to = recipientEmail,
                workspaceName = tenant.displayName,
                tenant = tenant,
            )
            auditLog.record(
                AuditEvent(
                    tenantId = tenantId,
                    userId = null,
                    clientId = null,
                    eventType = AuditEventType.ADMIN_SMTP_TEST,
                    ipAddress = null,
                    userAgent = null,
                    details = mapOf("recipient" to recipientEmail),
                ).by(actor),
            )
            AdminResult.Success(Unit)
        } catch (e: Exception) {
            AdminResult.Failure(AdminError.Validation("Failed to send test email: ${e.message}"))
        }
    }

    fun updateUser(
        userId: UserId,
        tenantId: TenantId,
        email: String? = null,
        fullName: String? = null,
        username: String? = null,
        actor: AuditActor? = null,
    ): AdminResult<User> {
        val user =
            userRepository.findById(userId, tenantId)
                ?: return AdminResult.Failure(AdminError.NotFound("User ${userId.value} not found."))

        val resolvedEmail = email?.trim()?.lowercase() ?: user.email
        val resolvedFullName = fullName?.trim() ?: user.fullName

        if (resolvedEmail.isBlank() || !resolvedEmail.contains('@')) {
            return AdminResult.Failure(AdminError.Validation("A valid email address is required."))
        }
        if (resolvedEmail != user.email && userRepository.existsByEmail(tenantId, resolvedEmail)) {
            return AdminResult.Failure(AdminError.Conflict("Email '$resolvedEmail' is already registered."))
        }

        val resolvedUsername =
            when (val r = resolveUsername(tenantId, userId, user, username, resolvedEmail)) {
                is AdminResult.Failure -> return r
                is AdminResult.Success -> r.value
            }

        val updated =
            userRepository.update(
                user.copy(email = resolvedEmail, fullName = resolvedFullName, username = resolvedUsername),
            )

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = userId,
                clientId = null,
                eventType = AuditEventType.ADMIN_USER_UPDATED,
                ipAddress = null,
                userAgent = null,
                details = usernameChangeAuditDetails(user, resolvedUsername),
            ).by(actor),
        )

        return AdminResult.Success(updated)
    }

    /**
     * Replaces the full mutable profile in one write. Unlike [updateUser], `email`, `fullName`,
     * `externalId`, `givenName`, and `familyName` are all authoritative — a null clears the field.
     * `username` alone keeps [updateUser]'s null-means-unchanged convention, since SCIM never
     * supplies it (`userName` stays immutable over the SCIM protocol surface — see
     * ScimDiscoveryRoutes) and only the admin UI's profile form does, alongside the rest of the
     * profile, so a rename cannot land as two separate writes with two different failure windows.
     */
    fun replaceUserProfile(
        userId: UserId,
        tenantId: TenantId,
        email: String,
        fullName: String,
        externalId: String?,
        givenName: String?,
        familyName: String?,
        username: String? = null,
        actor: AuditActor? = null,
    ): AdminResult<User> {
        val user =
            userRepository.findById(userId, tenantId)
                ?: return AdminResult.Failure(AdminError.NotFound("User ${userId.value} not found."))

        val resolvedEmail = email.trim().lowercase()
        if (resolvedEmail.isBlank() || !resolvedEmail.contains('@')) {
            return AdminResult.Failure(AdminError.Validation("A valid email address is required."))
        }
        if (resolvedEmail != user.email && userRepository.existsByEmail(tenantId, resolvedEmail)) {
            return AdminResult.Failure(AdminError.Conflict("Email '$resolvedEmail' is already registered."))
        }

        val resolvedUsername =
            when (val r = resolveUsername(tenantId, userId, user, username, resolvedEmail)) {
                is AdminResult.Failure -> return r
                is AdminResult.Success -> r.value
            }

        val updated =
            userRepository.update(
                user.copy(
                    email = resolvedEmail,
                    fullName = fullName.trim(),
                    externalId = externalId,
                    givenName = givenName,
                    familyName = familyName,
                    username = resolvedUsername,
                ),
            )

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = userId,
                clientId = null,
                eventType = AuditEventType.ADMIN_USER_UPDATED,
                ipAddress = null,
                userAgent = null,
                details = usernameChangeAuditDetails(user, resolvedUsername),
            ).by(actor),
        )

        return AdminResult.Success(updated)
    }

    /**
     * Shared by [updateUser] and [replaceUserProfile]: resolves an optional username edit
     * (null means unchanged), validates format, and rejects a collision with another user's
     * username or email — the two call sites cannot drift apart on what a rename is allowed to do.
     *
     * Format and collision checks on the username itself only run when a rename is actually
     * requested. Every write path now normalizes and validates (see [UsernamePolicy]), but a
     * stored username can still predate that guarantee on a database that has not yet run the
     * V66 normalization migration, so re-validating it on every unrelated field update would make
     * such a user permanently un-editable until then. The email→username collision direction is
     * independent of that: it runs whenever the email is actually changing, rename or not — a
     * user whose stored email happens to equal a different user's username must still be able to
     * update unrelated fields, but a NEWLY set email is always checked.
     */
    private fun resolveUsername(
        tenantId: TenantId,
        userId: UserId,
        user: User,
        username: String?,
        resolvedEmail: String,
    ): AdminResult<String> {
        val normalized = username?.let { UsernamePolicy.normalize(it) }
        val renaming = normalized != null && normalized != user.username

        if (!renaming) {
            if (resolvedEmail != user.email) {
                collisionCheck
                    .checkEmailOnly(tenantId, email = resolvedEmail, excludingUserId = userId)
                    ?.let { return AdminResult.Failure(AdminError.Validation(it)) }
            }
            return AdminResult.Success(user.username)
        }

        return when (val check = usernameRules.checkRename(tenantId, userId, normalized, resolvedEmail)) {
            is UsernameRules.Check.Ok -> AdminResult.Success(check.username)
            is UsernameRules.Check.Invalid -> AdminResult.Failure(AdminError.Validation(check.message))
            is UsernameRules.Check.Taken -> AdminResult.Failure(AdminError.Conflict(check.message))
        }
    }

    /**
     * The pre-rename username always identifies which row was touched. When a rename actually
     * happened, the new value is added alongside it so an investigator can tell a username changed
     * — and to what — without diffing database snapshots.
     */
    private fun usernameChangeAuditDetails(
        user: User,
        resolvedUsername: String,
    ): Map<String, String> =
        if (resolvedUsername != user.username) {
            mapOf("username" to user.username, "newUsername" to resolvedUsername)
        } else {
            mapOf("username" to user.username)
        }

    fun setUserEnabled(
        userId: UserId,
        tenantId: TenantId,
        enabled: Boolean,
        actor: AuditActor? = null,
    ): AdminResult<Unit> {
        val user =
            userRepository.findById(userId, tenantId)
                ?: return AdminResult.Failure(AdminError.NotFound("User ${userId.value} not found."))

        userRepository.update(user.copy(enabled = enabled))

        auditLog.record(
            AuditEvent(
                tenantId = tenantId,
                userId = userId,
                clientId = null,
                eventType = if (enabled) AuditEventType.ADMIN_USER_ENABLED else AuditEventType.ADMIN_USER_DISABLED,
                ipAddress = null,
                userAgent = null,
                details = mapOf("username" to user.username, "enabled" to enabled.toString()),
            ).by(actor),
        )

        return AdminResult.Success(Unit)
    }
}

/** The only shape check a user's email gets: present, with an '@'. */
internal fun looksLikeEmail(email: String): Boolean = email.isNotBlank() && email.contains('@')
