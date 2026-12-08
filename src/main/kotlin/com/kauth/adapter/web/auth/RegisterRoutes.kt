package com.kauth.adapter.web.auth

import com.kauth.domain.model.AuthMethods
import com.kauth.domain.model.BotCheckConfig
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.model.NameFormat
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.port.BotCheckExpectation
import com.kauth.domain.port.IdentityProviderRepository
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.service.AuthResult
import com.kauth.domain.service.AuthService
import com.kauth.domain.service.BotCheckResult
import com.kauth.domain.service.BotCheckService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.EmailConfirmationService
import com.kauth.domain.service.OAuthService
import com.kauth.infrastructure.EncryptionService
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.application.log
import io.ktor.server.html.respondHtml
import io.ktor.server.plugins.origin
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI

private const val REGISTER_CSRF_COOKIE = "KOTAUTH_REGISTER_CSRF"

internal fun Route.registerRoutes(
    authService: AuthService,
    oauthService: OAuthService,
    credentialFlowService: CredentialFlowService,
    mfaGate: MfaGate,
    registerRateLimiter: RateLimiterPort,
    identityProviderRepository: IdentityProviderRepository?,
    baseUrl: String,
    encryptionService: EncryptionService,
    ssoTtlSeconds: Long,
    botCheckService: BotCheckService,
    emailConfirmationService: EmailConfirmationService?,
) {
    val secureCookies = baseUrl.startsWith("https://", ignoreCase = true)

    suspend fun ApplicationCall.respondForm(
        status: HttpStatusCode,
        error: String? = null,
        prefill: RegisterPrefill = RegisterPrefill(),
    ) {
        val ctx = attributes[AuthTenantAttr]
        val tenant = ctx.tenant
        val enabledProviders =
            if (tenant != null && identityProviderRepository != null) {
                identityProviderRepository.findEnabledByTenant(tenant.id).asLoginProviders()
            } else {
                emptyList()
            }
        respondHtml(
            status,
            AuthView.registerPage(
                tenantSlug = ctx.slug,
                ctx = ctx.viewContext,
                error = error,
                prefill = prefill,
                enabledProviders = enabledProviders,
                passwordPolicy = tenant?.securityConfig ?: SecurityConfig(),
                passwordLoginEnabled = tenant?.securityConfig?.passwordLoginEnabled != false,
                csrf = issueFormCsrf(REGISTER_CSRF_COOKIE, ctx.slug, encryptionService, secureCookies),
                botCheck = tenant?.let { BotCheckWidget.of(it.botCheck) },
                oauthParams = getAuthContext(encryptionService) ?: AuthView.OAuthParams(),
                loginIdentifierMode = tenant?.securityConfig?.loginIdentifierMode ?: LoginIdentifierMode.USERNAME,
                nameFormat = tenant?.nameFormat ?: NameFormat.FULL_NAME,
                emailCodeEnabled = tenant?.securityConfig?.emailOtpLoginEnabled == true,
            ),
        )
    }

    get("/register") {
        val ctx = call.attributes[AuthTenantAttr]
        val tenant = ctx.tenant
        if (tenant != null && !tenant.registrationEnabled) return@get call.respondRegistrationClosed(ctx)
        call.renewAuthContextCookie(ctx.slug, encryptionService, secureCookies)
        call.respondForm(HttpStatusCode.OK)
    }

    post("/register") {
        val ctx = call.attributes[AuthTenantAttr]
        val slug = ctx.slug
        val tenant = ctx.tenant
        if (tenant != null && !tenant.registrationEnabled) return@post call.respondRegistrationClosed(ctx)
        call.renewAuthContextCookie(slug, encryptionService, secureCookies)
        val passwordlessTenant = tenant?.securityConfig?.passwordLoginEnabled == false
        val ipAddress = call.request.origin.remoteAddress
        val userAgent = call.request.headers["User-Agent"]

        val params = call.receiveParameters()
        val username = params["username"]?.trim() ?: ""
        val email = params["email"]?.trim() ?: ""
        val fullName = params["fullName"]?.trim() ?: ""
        val givenName = params["givenName"]?.trim() ?: ""
        val familyName = params["familyName"]?.trim() ?: ""
        val password = params["password"] ?: ""
        val prefill = RegisterPrefill(username, email, fullName, givenName, familyName)

        // Signing up inside a flow signs the browser in, so the form must come from a page this browser loaded.
        if (!call.hasFormCsrf(REGISTER_CSRF_COOKIE, params["csrf"].orEmpty(), encryptionService)) {
            return@post call.respondForm(HttpStatusCode.Forbidden, ctx.viewContext.t("REGISTER_FORM_EXPIRED"), prefill)
        }

        if (!registerRateLimiter.isAllowed("register:$ipAddress:$slug")) {
            return@post call.respondForm(
                HttpStatusCode.TooManyRequests,
                "Too many registration attempts. Please wait a moment.",
                prefill,
            )
        }

        // Before anything is looked up or written: the bot check, when the workspace has one on.
        val botHosts = tenant?.let { setOf(baseUrl, it.publicOrigin(baseUrl)) }.orEmpty()
        call.botCheckRefusal(botCheckService, tenant?.botCheck, params, ipAddress, botHosts)?.let { (status, key) ->
            return@post call.respondForm(status, ctx.viewContext.t(key), prefill)
        }

        val oauthParams = call.getAuthContext(encryptionService)
        // A workspace that requires a confirmed email signs nobody in until the link is opened.
        val confirmsFirst = tenant != null && emailConfirmationService?.isRequired(tenant) == true
        // A passwordless workspace signs in through the magic link sent below instead.
        val signsIn = tenant != null && oauthParams != null && !passwordlessTenant && !confirmsFirst

        fun checkEmail(userId: com.kauth.domain.model.UserId?) =
            call.holdForEmailConfirmation(
                slug,
                ConfirmPending(
                    userId = userId,
                    email = email.trim().lowercase(),
                    origin = ConfirmOrigin.REGISTER,
                    firstFactor = listOf(AuthMethods.PASSWORD),
                    oauthParams = oauthParams ?: AuthView.OAuthParams(),
                ),
                encryptionService,
                secureCookies,
            )

        when (
            val result =
                authService.register(
                    tenantSlug = slug,
                    username = username,
                    email = email,
                    fullName = fullName,
                    rawPassword = password,
                    baseUrl = baseUrl,
                    givenName = givenName,
                    familyName = familyName,
                    originatingClientId = oauthParams?.clientId,
                    ipAddress = ipAddress,
                    userAgent = userAgent,
                    signsIn = signsIn,
                )
        ) {
            is AuthResult.Success -> {
                when {
                    passwordlessTenant -> {
                        // No password the user knows — issue a magic-link so they can complete
                        // first sign-in. Same enumeration-safe redirect as the normal flow.
                        credentialFlowService.initiateMagicLink(
                            email = email,
                            tenantSlug = slug,
                            baseUrl = baseUrl,
                            ipAddress = ipAddress,
                        )
                        call.respondRedirect("/t/$slug/magic-link?sent=true")
                    }
                    // The confirmation link went out with the account; the same page as a taken email.
                    confirmsFirst -> call.respondRedirect(checkEmail(result.value.id))
                    signsIn ->
                        call.finishSignIn(
                            gate = mfaGate,
                            slug = slug,
                            userId = result.value.id!!,
                            tenant = tenant!!,
                            oauthParams = oauthParams!!,
                            ipAddress = ipAddress,
                            ssoTtlSeconds = ssoTtlSeconds,
                            secure = secureCookies,
                            oauthService = oauthService,
                            encryptionService = encryptionService,
                            // The account exists either way; the flow's login page lets them sign in to it.
                            renderError = { call.respondRedirect("/t/$slug/authorize?registered=true") },
                            firstFactor = listOf(AuthMethods.PASSWORD),
                        )
                    else -> call.respondRedirect("/t/$slug/account/login")
                }
            }
            is AuthResult.Failure -> {
                // Answer a taken identifier like a new sign-up only where a new sign-up gets that same
                // page and an email can actually arrive; elsewhere a new sign-up signs straight in, so
                // the disguise would hide nothing and promise a link that never comes.
                val disguise =
                    emailConfirmationService?.takeIf {
                        tenant != null && (passwordlessTenant || it.isRequired(tenant))
                    }
                if (result.error.isTakenIdentifier && disguise != null && tenant != null) {
                    // Never say the account exists: nothing is created, its owner hears about it by
                    // email, and this browser gets the page a new sign-up would.
                    disguise.noticeTakenSignUp(tenant, email)
                    call.respondRedirect(
                        if (passwordlessTenant) "/t/$slug/magic-link?sent=true" else checkEmail(null),
                    )
                } else {
                    call.respondForm(
                        HttpStatusCode.UnprocessableEntity,
                        result.error.toMessage(ctx.viewContext),
                        prefill,
                    )
                }
            }
        }
    }
}

private suspend fun ApplicationCall.respondRegistrationClosed(ctx: AuthTenantContext) =
    respondHtml(HttpStatusCode.Forbidden, AuthView.registrationClosedPage(ctx.slug, ctx.viewContext))

/**
 * Runs the workspace's bot check on a submitted register form: null when it passed or is off,
 * otherwise the status and message key to answer with.
 */
private suspend fun ApplicationCall.botCheckRefusal(
    botCheckService: BotCheckService,
    config: BotCheckConfig?,
    params: Parameters,
    ipAddress: String,
    origins: Set<String>,
): Pair<HttpStatusCode, String>? {
    if (config == null || !config.enabled) return null
    val widget = BotCheckWidget.of(config)
    val slug = attributes[AuthTenantAttr].slug
    val hostnames = origins.mapNotNull { runCatching { URI(it).host }.getOrNull() }.toSet()
    val result =
        withContext(Dispatchers.IO) {
            botCheckService.check(
                config = config,
                token = widget?.let { params[it.tokenField] },
                honeypot = params[BotCheckWidget.HONEYPOT_FIELD],
                remoteIp = ipAddress,
                expected = BotCheckExpectation(hostnames, BotCheckWidget.REGISTER_ACTION),
            )
        }
    return when (result) {
        BotCheckResult.Passed -> null
        BotCheckResult.Rejected -> {
            application.log.info("Register bot check refused a sign-up on workspace {}", slug)
            HttpStatusCode.UnprocessableEntity to "BOT_CHECK_FAILED"
        }
        BotCheckResult.Unavailable -> {
            application.log.warn("Register bot check unavailable on workspace {}; sign-up refused", slug)
            HttpStatusCode.ServiceUnavailable to "BOT_CHECK_UNAVAILABLE"
        }
    }
}
