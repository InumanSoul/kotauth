package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.SessionId
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.port.AuditLogRepository
import com.kauth.domain.port.SessionRepository
import com.kauth.domain.port.SocialAccountRepository
import com.kauth.domain.port.UserRepository
import com.kauth.domain.service.AdminResult
import com.kauth.domain.service.AdminUserService
import com.kauth.domain.service.AttributeResult
import com.kauth.domain.service.ConsentService
import com.kauth.domain.service.LinkedIdentityService
import com.kauth.domain.service.RoleGroupService
import com.kauth.domain.service.UserAttributeService
import com.kauth.domain.service.WebAuthnService
import com.kauth.infrastructure.CachingClaimMapperService
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.html.respondHtml
import io.ktor.server.response.respond
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessions

/** `?saved=` values that end in a success toast on the user page. */
private val SAVED_TOASTS =
    mapOf(
        "true" to EnglishStrings.TOAST_PROFILE_SAVED,
        "reset_email_sent" to EnglishStrings.TOAST_RESET_EMAIL_SENT,
        "unlocked" to EnglishStrings.TOAST_UNLOCKED,
        "disabled" to EnglishStrings.TOAST_USER_DISABLED,
        "enabled" to EnglishStrings.TOAST_USER_ENABLED,
        "sessions_revoked" to EnglishStrings.TOAST_USER_SESSIONS_REVOKED,
        "verification_sent" to EnglishStrings.TOAST_VERIFICATION_SENT,
        "invite_sent" to EnglishStrings.TOAST_INVITE_SENT,
        "invite_resent" to EnglishStrings.TOAST_INVITE_RESENT,
        "attribute_saved" to EnglishStrings.TOAST_ATTRIBUTE_SAVED,
        "attribute_deleted" to EnglishStrings.TOAST_ATTRIBUTE_DELETED,
        "impersonation_ended" to EnglishStrings.TOAST_IMPERSONATION_ENDED,
        "passkey_revoked" to EnglishStrings.TOAST_PASSKEY_REVOKED,
        "identity_unlinked" to EnglishStrings.TOAST_IDENTITY_UNLINKED,
        "passkeys_reset" to EnglishStrings.TOAST_PASSKEYS_RESET,
        "mfa_reset" to EnglishStrings.TOAST_MFA_RESET,
        "consent_revoked" to EnglishStrings.TOAST_CONSENT_REVOKED,
    )

/** `?saved=` values that end in an error notice on the user page. */
private val SAVED_ERRORS =
    mapOf(
        "reset_email_failed" to EnglishStrings.USER_RESET_EMAIL_FAILED,
        "verification_failed" to EnglishStrings.USER_VERIFICATION_FAILED,
        "invite_send_failed" to EnglishStrings.TOAST_INVITE_SEND_FAILED,
        "temp_password_failed" to EnglishStrings.USER_TEMP_PASSWORD_FAILED,
        "impersonation_disabled" to EnglishStrings.IMPERSONATE_FAILED_DISABLED,
        "impersonation_locked" to EnglishStrings.IMPERSONATE_FAILED_LOCKED,
        "impersonation_not_found" to EnglishStrings.IMPERSONATE_FAILED_GENERIC,
        "impersonation_failed" to EnglishStrings.IMPERSONATE_FAILED_GENERIC,
    )

internal fun tempPasswordFlashPurpose(
    slug: String,
    userId: UserId,
) = "temp-password:$slug/${userId.value}"

internal fun userCreatedFlashPurpose(
    slug: String,
    userId: UserId,
) = "user-created:$slug/${userId.value}"

/**
 * Whether the broker created this account on a first sign-in.
 *
 * The provisioning event is the only durable record of it: a just-in-time user carries no
 * `externalId`, and the `social_accounts` link it does have is one a locally registered user
 * acquires too the first time it signs in through a provider.
 */
private fun AuditLogRepository?.recordedJitProvisioning(
    tenantId: TenantId,
    userId: UserId,
): Boolean =
    this
        ?.findByTenant(tenantId, AuditEventType.JIT_USER_PROVISIONED, userId = userId, limit = 1)
        ?.isNotEmpty() ?: false

/** Loads everything the user page shows and renders it; the GET and every refused change share it. */
internal class UserDetailLoader(
    private val adminUserService: AdminUserService,
    private val roleGroupService: RoleGroupService,
    private val sessionRepository: SessionRepository,
    private val userAttributeService: UserAttributeService,
    private val claimMapperService: CachingClaimMapperService,
    private val flash: FlashCookies,
    private val userRepository: UserRepository? = null,
    private val auditLogRepository: AuditLogRepository? = null,
    private val webAuthnService: WebAuthnService? = null,
    private val socialAccountRepository: SocialAccountRepository? = null,
    private val consentService: ConsentService? = null,
    private val linkedIdentityService: LinkedIdentityService? = null,
) {
    /** The notices named by the query string; the one-time ones only when their flash cookie is there. */
    fun noticesFromRequest(
        call: ApplicationCall,
        userId: UserId,
    ): UserDetailNotices {
        val ctx = call.adminContext()
        val saved = call.request.queryParameters["saved"]
        val tempPasswordLink =
            if (saved == "temp_password_set") {
                flash.take(call, tempPasswordFlashPurpose(ctx.slug, userId), ctx.session.username)
            } else {
                null
            }
        val created =
            call.request.queryParameters["created"]?.let {
                UserCreated.fromFlash(flash.take(call, userCreatedFlashPurpose(ctx.slug, userId), ctx.session.username))
            }
        return UserDetailNotices(
            toast = SAVED_TOASTS[saved],
            error = SAVED_ERRORS[saved],
            created = created,
            tempPasswordLink = tempPasswordLink,
        )
    }

    suspend fun respond(
        call: ApplicationCall,
        userId: UserId,
        status: HttpStatusCode,
        notices: UserDetailNotices,
    ) {
        val ctx = call.adminContext()
        val user =
            when (val r = adminUserService.getUser(userId, ctx.workspace.id)) {
                is AdminResult.Success -> r.value
                is AdminResult.Failure -> return call.respond(HttpStatusCode.NotFound)
            }
        val tenantId = ctx.workspace.id
        val page =
            UserDetailPage(
                workspace = ctx.workspace,
                user = user,
                allWorkspaces = ctx.wsPairs,
                loggedInAs = ctx.session.username,
                sessions = sessionRepository.findActiveByUser(tenantId, userId),
                access = access(tenantId, userId),
                signIn = signIn(tenantId, userId),
                attributes =
                    (userAttributeService.list(userId, tenantId) as? AttributeResult.Success)?.value.orEmpty(),
                mappedKeys = claimMapperService.list(tenantId).associate { it.attributeKey to it.claimName },
                appAccess = consentService?.grantsFor(tenantId, userId),
                applicationNames = adminUserService.applications(tenantId).associate { it.id to it.name },
                notices = notices,
                recentImpersonations = recentImpersonations(tenantId, userId),
                brokeredOrigin = auditLogRepository.recordedJitProvisioning(tenantId, userId),
                activeImpersonation = call.activeImpersonation(sessionRepository, userRepository),
                inviteApps = adminUserService.inviteApplications(tenantId),
            )
        call.respondHtml(status, AdminView.userDetailPage(page))
    }

    private fun access(
        tenantId: TenantId,
        userId: UserId,
    ) = UserAccess(
        directRoles = roleGroupService.getRolesForUser(userId),
        groups = roleGroupService.getGroupsForUser(userId),
        workspaceRoles = roleGroupService.listRoles(tenantId),
        workspaceGroups = roleGroupService.listGroups(tenantId),
    )

    private fun signIn(
        tenantId: TenantId,
        userId: UserId,
    ): UserSignIn {
        val linked = socialAccountRepository?.findByUserId(userId).orEmpty()
        val onlyWayIn =
            linkedIdentityService
                ?.let { service ->
                    linked.map { it.provider }.filter { service.isOnlyWayToSignIn(tenantId, userId, it) }.toSet()
                }.orEmpty()
        return UserSignIn(
            passkeys = webAuthnService?.listForUser(userId, tenantId).orEmpty(),
            linkedIdentities = linked,
            onlyWayIn = onlyWayIn,
            canUnlink = linkedIdentityService != null,
        )
    }

    private fun recentImpersonations(
        tenantId: TenantId,
        userId: UserId,
    ): List<ImpersonationRecord> =
        auditLogRepository
            ?.findByTenant(tenantId, AuditEventType.ADMIN_IMPERSONATION_STARTED, limit = 200)
            ?.filter { it.details["target_user_id"] == userId.value.toString() }
            ?.take(5)
            ?.map {
                ImpersonationRecord(
                    // Events recorded before the actor moved to adminUsername carry admin_username.
                    adminUsername =
                        (it.details["adminUsername"] ?: it.details["admin_username"]).orEmpty().ifBlank { "—" },
                    startedAt = it.createdAt,
                )
            }.orEmpty()
}

/**
 * The impersonation this admin session currently holds, if any.
 *
 * Starting a second one revokes the first, so the page that offers the button needs to know
 * whether there is anything to revoke before it asks.
 */
private fun ApplicationCall.activeImpersonation(
    sessionRepository: SessionRepository,
    userRepository: UserRepository?,
): ActiveImpersonation? {
    val session = sessions.get<AdminSession>() ?: return null
    val adminSessionId = session.adminSessionId?.let(::SessionId) ?: return null
    val running = sessionRepository.findActiveByImpersonator(adminSessionId).firstOrNull() ?: return null
    val targetUserId = running.userId ?: return null
    val target = userRepository?.findById(targetUserId, running.tenantId)
    return ActiveImpersonation(
        targetUserId = targetUserId.value,
        targetUsername = target?.username ?: "#${targetUserId.value}",
        targetWorkspaceSlug = attributes[WorkspaceAttr].slug,
        sessionId = running.id?.value ?: return null,
        startedAt = running.createdAt,
    )
}
