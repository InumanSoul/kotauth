package com.kauth.adapter.web.auth

import com.kauth.domain.model.AuthMethods
import com.kauth.domain.model.SecurityConfig
import com.kauth.domain.port.IdentityProviderRepository
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.service.AuthResult
import com.kauth.domain.service.AuthService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.OAuthService
import com.kauth.infrastructure.EncryptionService
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.html.respondHtml
import io.ktor.server.plugins.origin
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post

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
        val password = params["password"] ?: ""
        val confirmPassword = params["confirmPassword"] ?: ""
        val prefill = RegisterPrefill(username = username, email = email, fullName = fullName)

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

        val oauthParams = call.getAuthContext(encryptionService)
        // A passwordless workspace signs in through the magic link sent below instead.
        val signsIn = tenant != null && oauthParams != null && !passwordlessTenant

        when (
            val result =
                authService.register(
                    tenantSlug = slug,
                    username = username,
                    email = email,
                    fullName = fullName,
                    rawPassword = password,
                    confirmPassword = confirmPassword,
                    baseUrl = baseUrl,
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
            is AuthResult.Failure ->
                call.respondForm(HttpStatusCode.UnprocessableEntity, result.error.toMessage(), prefill)
        }
    }
}

private suspend fun ApplicationCall.respondRegistrationClosed(ctx: AuthTenantContext) =
    respondHtml(HttpStatusCode.Forbidden, AuthView.registrationClosedPage(ctx.slug, ctx.viewContext))
