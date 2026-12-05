package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.BOT_CHECK_KEY_MAX_LENGTH
import com.kauth.domain.model.BotCheckPatch
import com.kauth.domain.model.BotCheckProvider
import com.kauth.domain.model.EMAIL_OTP_LOCKOUT_THRESHOLD
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.MAGIC_LINK_TTL_MINUTES
import com.kauth.domain.model.MethodKey
import com.kauth.domain.model.NameFormat
import com.kauth.domain.model.SignInFlow
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.WorkspaceSettingsUpdate
import com.kauth.domain.port.AuditLogRepository
import com.kauth.domain.port.MfaCounts
import com.kauth.domain.port.SessionRepository
import com.kauth.domain.service.AdminError
import com.kauth.domain.service.AdminResult
import com.kauth.domain.service.BotCheckSettingsService
import com.kauth.domain.service.IdentityProviderService
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.SecurityMethodsService
import com.kauth.domain.service.WorkspaceSettingsService
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.html.respondHtml
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessions
import kotlinx.html.HTML

/** A switch or checkbox the page rendered: ticked posts "true", unticked posts nothing, which means off. */
internal fun Parameters.switch(name: String): Boolean = this[name] == "true"

/**
 * Saves [values] (every field the page owns, copied onto the stored settings) and redirects to
 * [savedUrl], or answers 422 with the page [page] renders for the error. A [refusal] fails the
 * save before it reaches the service, for input the page could not parse. [afterSave] is a second
 * write the page makes once the settings are saved; its failure is reported the same way, saying
 * the settings themselves were saved.
 */
internal suspend fun ApplicationCall.saveWorkspaceSettings(
    service: WorkspaceSettingsService,
    values: WorkspaceSettingsUpdate,
    savedUrl: String,
    refusal: String? = null,
    afterSave: () -> AdminResult<*>? = { null },
    page: (error: String) -> (HTML.() -> Unit),
) {
    val slug = attributes[WorkspaceAttr].slug
    val result =
        if (refusal != null) {
            AdminResult.Failure(AdminError.Validation(refusal))
        } else {
            service.updateWorkspaceSettings(slug, values, adminActor()).andThen(afterSave)
        }
    when (result) {
        is AdminResult.Success -> respondRedirect(savedUrl)
        is AdminResult.Failure -> respondHtml(HttpStatusCode.UnprocessableEntity, page(result.error.message))
    }
}

private fun AdminResult<*>.andThen(next: () -> AdminResult<*>?): AdminResult<*> {
    if (this !is AdminResult.Success) return this
    val after = next() as? AdminResult.Failure ?: return this
    val message = EnglishStrings.SETTINGS_PARTLY_SAVED.replace("{reason}", after.error.message)
    return AdminResult.Failure(AdminError.Validation(message))
}

/**
 * Authentication → Sign-up, Passwords and MFA and passkeys, and the session limit on the Sessions
 * page. Sign-in methods is wired from [adminSettingsRoutes], which holds the identity providers.
 */
fun Route.adminAuthenticationRoutes(
    workspaceSettingsService: WorkspaceSettingsService,
    sessionRepository: SessionRepository,
    botCheckSettingsService: BotCheckSettingsService? = null,
    mfaService: MfaService? = null,
    baseUrl: String = "",
) {
    route("/authentication") {
        signUpRoutes(workspaceSettingsService, botCheckSettingsService)
        passwordsRoutes(workspaceSettingsService)
        adminMfaRoutes(workspaceSettingsService, mfaService, baseUrl)
    }
    post("/sessions/limit") {
        val workspace = call.attributes[WorkspaceAttr]
        val raw = call.receiveParameters()["maxConcurrentSessions"]?.trim()
        val limit =
            when {
                raw == null -> workspace.maxConcurrentSessions
                raw.isEmpty() -> null
                // An unparseable value is passed on as out of range so the save is refused.
                else -> raw.toIntOrNull() ?: -1
            }
        val values = WorkspaceSettingsUpdate.from(workspace).copy(maxConcurrentSessions = limit)
        when (
            val result =
                workspaceSettingsService.updateWorkspaceSettings(
                    workspace.slug,
                    values,
                    call.adminActor(),
                )
        ) {
            is AdminResult.Success -> call.respondRedirect("/admin/workspaces/${workspace.slug}/sessions?saved=true")
            is AdminResult.Failure ->
                call.respondSessionsPage(
                    sessionRepository,
                    status = HttpStatusCode.UnprocessableEntity,
                    limitValue = raw.orEmpty(),
                    limitError = result.error.message,
                )
        }
    }
}

private fun Route.signUpRoutes(
    workspaceSettingsService: WorkspaceSettingsService,
    botCheckSettingsService: BotCheckSettingsService?,
) {
    get("/sign-up") {
        val session = call.sessions.get<AdminSession>()!!
        call.respondHtml(
            HttpStatusCode.OK,
            AdminView.signUpPage(
                call.attributes[WorkspaceAttr],
                call.attributes[WsPairsAttr],
                session.username,
                saved = call.request.queryParameters["saved"] == "true",
            ),
        )
    }

    post("/sign-up") {
        val session = call.sessions.get<AdminSession>()!!
        val workspace = call.attributes[WorkspaceAttr]
        val params = call.receiveParameters()
        val nameFormatRaw = params["nameFormat"]
        val nameFormat = NameFormat.parseOrNull(nameFormatRaw)
        val values =
            WorkspaceSettingsUpdate.from(workspace).copy(
                registrationEnabled = params.switch("registrationEnabled"),
                emailVerificationRequired = params.switch("emailVerificationRequired"),
                emailOtpSignupEnabled = params.switch("emailOtpSignupEnabled"),
                nameFormat = nameFormat ?: workspace.nameFormat,
            )
        // Only a post from the rendered form carries the bot check fields; without them it is left as stored.
        val botCheckPosted = params[BotCheckFields.PROVIDER_FIELD] != null
        val provider = BotCheckProvider.parseOrNull(params[BotCheckFields.PROVIDER_FIELD])
        val botCheck =
            if (botCheckPosted) {
                BotCheckFormValues(
                    enabled = params.switch(BotCheckFields.ENABLED),
                    provider = provider ?: workspace.botCheck.provider,
                    siteKey = params[BotCheckFields.SITE_KEY].orEmpty().trim(),
                    failOpen = params.switch(BotCheckFields.FAIL_OPEN),
                )
            } else {
                BotCheckFormValues.from(workspace.botCheck)
            }
        val refusal =
            when {
                nameFormatRaw != null && nameFormat == null -> EnglishStrings.ADMIN_NAME_FORMAT_INVALID
                botCheckPosted && provider == null -> EnglishStrings.ADMIN_BOT_CHECK_UNKNOWN_PROVIDER
                botCheckPosted && botCheck.tooLong(params) ->
                    EnglishStrings.ADMIN_BOT_CHECK_KEY_TOO_LONG.replace("{max}", "$BOT_CHECK_KEY_MAX_LENGTH")
                botCheckPosted && botCheck.missingKeys(params, workspace) -> EnglishStrings.ADMIN_BOT_CHECK_NEEDS_KEYS
                else -> null
            }
        call.saveWorkspaceSettings(
            workspaceSettingsService,
            values,
            savedUrl = "/admin/workspaces/${workspace.slug}/authentication/sign-up?saved=true",
            refusal = refusal,
            afterSave = {
                botCheckSettingsService?.takeIf { botCheckPosted }?.update(
                    workspace.id,
                    BotCheckPatch(
                        enabled = botCheck.enabled,
                        provider = botCheck.provider,
                        siteKey = botCheck.siteKey,
                        secretKey = params[BotCheckFields.SECRET_KEY],
                        failOpen = botCheck.failOpen,
                    ),
                    actor = call.adminActor(),
                )
            },
        ) { error ->
            AdminView.signUpPage(
                workspace,
                call.attributes[WsPairsAttr],
                session.username,
                values,
                error,
                botCheck = botCheck,
            )
        }
    }
}

private fun Route.passwordsRoutes(workspaceSettingsService: WorkspaceSettingsService) {
    get("/passwords") {
        val session = call.sessions.get<AdminSession>()!!
        call.respondHtml(
            HttpStatusCode.OK,
            AdminView.passwordsPage(
                call.attributes[WorkspaceAttr],
                call.attributes[WsPairsAttr],
                session.username,
                saved = call.request.queryParameters["saved"] == "true",
            ),
        )
    }

    post("/passwords") {
        val session = call.sessions.get<AdminSession>()!!
        val workspace = call.attributes[WorkspaceAttr]
        val params = call.receiveParameters()
        val s = workspace.securityConfig

        fun number(name: String) = params[name]?.trim()?.toIntOrNull()
        val values =
            WorkspaceSettingsUpdate.from(workspace).copy(
                passwordPolicyMinLength = number("passwordPolicyMinLength") ?: s.passwordMinLength,
                passwordPolicyHistoryCount = number("passwordPolicyHistoryCount") ?: s.passwordHistoryCount,
                passwordPolicyMaxAgeDays = number("passwordPolicyMaxAgeDays") ?: s.passwordMaxAgeDays,
                passwordPolicyRequireUppercase = params.switch("passwordPolicyRequireUppercase"),
                passwordPolicyRequireNumber = params.switch("passwordPolicyRequireNumber"),
                passwordPolicyRequireSpecial = params.switch("passwordPolicyRequireSpecial"),
                passwordPolicyBlacklistEnabled = params.switch("passwordPolicyBlacklistEnabled"),
                hibpCheckEnabled = params.switch("hibpCheckEnabled"),
                lockoutMaxAttempts = number("lockoutMaxAttempts") ?: s.lockoutMaxAttempts,
                lockoutDurationMinutes = number("lockoutDurationMinutes") ?: s.lockoutDurationMinutes,
            )
        call.saveWorkspaceSettings(
            workspaceSettingsService,
            values,
            savedUrl = "/admin/workspaces/${workspace.slug}/authentication/passwords?saved=true",
        ) { error ->
            AdminView.passwordsPage(workspace, call.attributes[WsPairsAttr], session.username, values, error)
        }
    }
}

private val SWITCH_ON = setOf("true", "on")

/** Authentication → Sign-in methods: identifier, flow and methods in one form; providers listed below. */
internal fun Route.signInMethodsRoutes(
    workspaceSettingsService: WorkspaceSettingsService,
    securityMethodsService: SecurityMethodsService?,
    identityProviderService: IdentityProviderService?,
    auditLogRepository: AuditLogRepository?,
    mfaService: MfaService? = null,
) {
    suspend fun ApplicationCall.respondPage(
        status: HttpStatusCode = HttpStatusCode.OK,
        form: SignInMethodsForm? = null,
        error: String? = null,
        confirmingPasskeyOff: Boolean = false,
    ) {
        val workspace = attributes[WorkspaceAttr]
        val query = request.queryParameters
        val stored = securityMethodsService?.list(workspace).orEmpty()
        respondHtml(
            status,
            AdminView.signInMethodsPage(
                workspace,
                attributes[WsPairsAttr],
                sessions.get<AdminSession>()!!.username,
                rows = form?.let { f -> stored.map { it.copy(enabled = f.methods[it.key] ?: it.enabled) } } ?: stored,
                providers = identityProviderService?.list(workspace.id).orEmpty(),
                failures = auditLogRepository.recentSignInFailures(workspace.id),
                values = form?.values ?: WorkspaceSettingsUpdate.from(workspace),
                error = error,
                saved = status == HttpStatusCode.OK && query["saved"] == "true",
                toastMessage = if (status == HttpStatusCode.OK) signInMethodsToast(query) else null,
                passkeyOff = PasskeyOffWarning(mfaService.passkeyOffImpact(workspace), confirmingPasskeyOff),
            ),
        )
    }

    get("/sign-in-methods") { call.respondPage() }

    // One write: the service checks the methods together with everything else on the page, so a
    // refusal leaves the workspace exactly as it was.
    post("/sign-in-methods") {
        val workspace = call.attributes[WorkspaceAttr]
        val params = call.receiveParameters()
        val form = SignInMethodsForm.parse(params, workspace)
        // Turning passkeys off sends passkey-only users to authenticator setup: ask first, save nothing.
        if (form.refusal == null && mfaService.needsPasskeyOffConfirm(workspace, form, params)) {
            call.respondPage(HttpStatusCode.UnprocessableEntity, form, confirmingPasskeyOff = true)
            return@post
        }
        val result =
            form.refusal?.let { AdminResult.Failure(AdminError.Validation(it)) }
                ?: workspaceSettingsService.updateWorkspaceSettings(workspace.slug, form.values, call.adminActor())
        when (result) {
            is AdminResult.Success ->
                call.respondRedirect("/admin/workspaces/${workspace.slug}/authentication/sign-in-methods?saved=true")
            is AdminResult.Failure ->
                call.respondPage(HttpStatusCode.UnprocessableEntity, form, result.error.message)
        }
    }
}

/** The page's own save, or a provider's switch or delete that came back to it. */
private fun signInMethodsToast(query: Parameters): String? =
    when {
        query["saved"] == "true" -> EnglishStrings.TOAST_SIGN_IN_METHODS_SAVED
        query["providerSaved"] == "true" -> EnglishStrings.TOAST_IDP_SAVED
        query["deleted"] == "true" -> EnglishStrings.TOAST_IDP_DELETED
        else -> null
    }

/**
 * One post of the sign-in methods form: every field the page owns, copied onto the stored
 * settings ([values]), the methods as switched ([methods]), and why it cannot be saved, if it cannot.
 */
internal class SignInMethodsForm private constructor(
    val values: WorkspaceSettingsUpdate,
    val methods: Map<MethodKey, Boolean>,
    val refusal: String?,
) {
    companion object {
        fun parse(
            params: Parameters,
            workspace: Tenant,
        ): SignInMethodsForm {
            val s = workspace.securityConfig
            val identifierRaw = params["loginIdentifierMode"]
            val identifier = LoginIdentifierMode.parseOrNull(identifierRaw)
            val flowRaw = params["signInFlow"]
            val flow = SignInFlow.parseOrNull(flowRaw)
            // A checked switch posts "true" (switchRow) or the browser default "on".
            val methods = GRID_METHODS.associateWith { params["enabled_${it.name.lowercase()}"] in SWITCH_ON }

            // An unparseable number is passed on as out of range so it is refused, not ignored.
            fun number(name: String) = params[name]?.trim()?.let { it.toIntOrNull() ?: -1 }
            val values =
                WorkspaceSettingsUpdate.from(workspace).copy(
                    loginIdentifierMode = identifier ?: s.loginIdentifierMode,
                    signInFlow = flow ?: s.signInFlow,
                    passwordLoginEnabled = methods.getValue(MethodKey.PASSWORD),
                    passkeysEnabled = methods.getValue(MethodKey.PASSKEY),
                    magicLinkEnabled = methods.getValue(MethodKey.MAGIC_LINK),
                    emailOtpLoginEnabled = methods.getValue(MethodKey.EMAIL_OTP),
                    magicLinkTokenTtlMinutes = number("magicLinkTokenTtlMinutes") ?: s.magicLinkTokenTtlMinutes,
                    emailOtpLockoutThreshold = number("emailOtpLockoutThreshold") ?: s.emailOtpLockoutThreshold,
                )
            val refusal =
                when {
                    (identifierRaw != null && identifier == null) || (flowRaw != null && flow == null) ->
                        EnglishStrings.SECURITY_POLICY_INVALID_LOGIN_IDENTIFIER_MODE
                    values.magicLinkTokenTtlMinutes !in MAGIC_LINK_TTL_MINUTES ->
                        EnglishStrings.SIGN_IN_METHODS_LINK_TTL_INVALID.withRange(MAGIC_LINK_TTL_MINUTES)
                    values.emailOtpLockoutThreshold !in EMAIL_OTP_LOCKOUT_THRESHOLD ->
                        EnglishStrings.SIGN_IN_METHODS_CODE_LOCKOUT_INVALID.withRange(EMAIL_OTP_LOCKOUT_THRESHOLD)
                    else -> null
                }
            return SignInMethodsForm(values, methods, refusal)
        }

        private fun String.withRange(range: IntRange) =
            replace("{min}", range.first.toString()).replace("{max}", range.last.toString())
    }
}

/** Authentication → MFA and passkeys: the MFA policy, and who has which second factor, a page at a time. */
internal fun Route.adminMfaRoutes(
    workspaceSettingsService: WorkspaceSettingsService,
    mfaService: MfaService?,
    baseUrl: String,
) {
    fun ApplicationCall.page(
        policy: String? = null,
        error: String? = null,
        saved: Boolean = false,
    ): HTML.() -> Unit {
        val workspace = attributes[WorkspaceAttr]
        val query = request.queryParameters
        // Nullable because adminRoutes takes it as optional; production always wires it. Without it,
        // the page shows nobody.
        val counts = mfaService?.policyImpact(workspace) ?: MfaCounts.EMPTY
        val filter = MfaFilterTab.of(query["f"])
        val totalPages = ((counts.matching(filter.filter) + MFA_PAGE_SIZE - 1) / MFA_PAGE_SIZE).coerceAtLeast(1)
        val page = (query["page"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1).coerceAtMost(totalPages)
        return AdminView.mfaPage(
            workspace,
            attributes[WsPairsAttr],
            sessions.get<AdminSession>()!!.username,
            MfaPageData(
                counts = counts,
                rows =
                    mfaService
                        ?.usersPage(
                            workspace,
                            filter.filter,
                            MFA_PAGE_SIZE,
                            (page - 1) * MFA_PAGE_SIZE,
                        ).orEmpty(),
                // With passkeys on they count, so nobody is left out.
                passkeyOnly =
                    if (workspace.passkeysEnabled || mfaService == null) {
                        0
                    } else {
                        counts.passkeyOnly(withPasskeys = mfaService.policyImpact(workspace, passkeysCount = true))
                    },
                filter = filter,
                page = page,
                totalPages = totalPages,
            ),
            baseUrl = workspace.publicOrigin(baseUrl),
            policy = policy ?: workspace.mfaPolicy,
            error = error,
            saved = saved,
        )
    }

    get("/mfa") {
        call.respondHtml(HttpStatusCode.OK, call.page(saved = call.request.queryParameters["saved"] == "true"))
    }

    post("/mfa") {
        val workspace = call.attributes[WorkspaceAttr]
        val policy = call.receiveParameters()["mfaPolicy"]?.trim() ?: workspace.mfaPolicy
        call.saveWorkspaceSettings(
            workspaceSettingsService,
            WorkspaceSettingsUpdate.from(workspace).copy(mfaPolicy = policy),
            savedUrl = "/admin/workspaces/${workspace.slug}/authentication/mfa?saved=true",
        ) { error -> call.page(policy, error) }
    }
}

private fun BotCheckFormValues.tooLong(params: Parameters): Boolean =
    siteKey.length > BOT_CHECK_KEY_MAX_LENGTH ||
        params[BotCheckFields.SECRET_KEY].orEmpty().trim().length > BOT_CHECK_KEY_MAX_LENGTH

// Checked before any write, so a bot check that can't be turned on saves nothing at all.
private fun BotCheckFormValues.missingKeys(
    params: Parameters,
    workspace: Tenant,
): Boolean {
    val noSecret = params[BotCheckFields.SECRET_KEY].isNullOrBlank() && workspace.botCheck.secretKey.isNullOrBlank()
    return enabled && (siteKey.isBlank() || noSecret)
}

private fun MfaService?.passkeyOffImpact(workspace: Tenant): Int = this?.passkeyOffImpact(workspace) ?: 0

private fun MfaService?.needsPasskeyOffConfirm(
    workspace: Tenant,
    form: SignInMethodsForm,
    params: Parameters,
): Boolean {
    val turningOff = workspace.passkeysEnabled && !form.values.passkeysEnabled
    return turningOff && params[PASSKEY_OFF_CONFIRM_FIELD] != "true" && passkeyOffImpact(workspace) > 0
}
