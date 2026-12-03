package com.kauth.adapter.web.auth

import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.ViewContext
import com.kauth.domain.model.LoginIdentifierMode
import com.kauth.domain.port.IdentityProviderRepository
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.service.AuthError
import com.kauth.domain.service.SignInRoute
import com.kauth.domain.service.SignInRouter
import com.kauth.infrastructure.EncryptionService
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.html.respondHtml
import io.ktor.server.plugins.origin
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post

/** Longest identifier the first step accepts; an email address is at most 254 characters. */
private const val MAX_IDENTIFIER_LENGTH = 320

/**
 * The hosted sign-in page for this workspace, as its settings ask for it: one page, or the
 * identifier-first steps, where [oauthParams] carrying an identifier shows the second step.
 */
internal fun AuthTenantContext.loginPage(
    identityProviderRepository: IdentityProviderRepository?,
    oauthParams: AuthView.OAuthParams = AuthView.OAuthParams(),
    error: String? = null,
    success: Boolean = false,
    viewContext: ViewContext = this.viewContext,
) = run {
    val security = tenant?.securityConfig
    val enabledProviders =
        tenant
            ?.let { t -> identityProviderRepository?.findEnabledByTenant(t.id)?.asLoginProviders() }
            .orEmpty()
    AuthView.loginPage(
        tenantSlug = slug,
        ctx = viewContext,
        error = error,
        success = success,
        oauthParams = oauthParams,
        enabledProviders = enabledProviders,
        registrationEnabled = tenant?.registrationEnabled ?: true,
        magicLinkEnabled = security?.magicLinkEnabled == true,
        passwordLoginEnabled = security?.passwordLoginEnabled != false,
        emailOtpLoginEnabled = security?.emailOtpLoginEnabled == true,
        passkeysEnabled = tenant?.passkeysEnabled == true,
        loginIdentifierMode = security?.loginIdentifierMode ?: LoginIdentifierMode.USERNAME,
        identifierFirst = security?.signsInIdentifierFirst == true,
    )
}

/** A failed password sign-in, worded in the page's language where the message is the generic one. */
internal fun AuthError.toLoginMessage(ctx: ViewContext): String =
    toMessage().let { if (it == EnglishStrings.LOGIN_INVALID_CREDENTIALS) ctx.t("LOGIN_INVALID_CREDENTIALS") else it }

/**
 * The first step of an identifier-first sign-in, and the way back to it.
 *
 * POST /authorize/identifier keeps what was typed in the signed auth-context cookie and sends
 * the browser to GET /authorize, which then shows the second step. Every identifier reaches
 * that step, so this page never says whether an account exists; the password step's error
 * stays the generic one. The step has its own rate-limit bucket, so asking for an identifier
 * doesn't spend the password step's attempts.
 */
internal fun Route.identifierFirstRoutes(
    identityProviderRepository: IdentityProviderRepository?,
    loginRateLimiter: RateLimiterPort,
    encryptionService: EncryptionService,
    secure: Boolean,
    signInRouter: SignInRouter = SignInRouter.Default,
) {
    post("/authorize/identifier") {
        val ctx = call.attributes[AuthTenantAttr]
        val slug = ctx.slug
        val oauthParams =
            call.getAuthContext(encryptionService)
                ?: return@post call.respondRedirect("/t/$slug/authorize?error=session_expired")
        if (ctx.tenant?.securityConfig?.signsInIdentifierFirst != true) {
            return@post call.respondRedirect("/t/$slug/authorize")
        }

        // Whatever this step answers, an identifier given earlier no longer stands.
        if (oauthParams.loginIdentifier != null) {
            call.setAuthContextCookie(oauthParams.copy(loginIdentifier = null), slug, encryptionService, secure)
        }

        val ipAddress = call.request.origin.remoteAddress
        if (!loginRateLimiter.isAllowed("login-identifier:$ipAddress:$slug")) {
            call.response.headers.append("Retry-After", "60")
            return@post call.respondFirstStep(
                ctx,
                identityProviderRepository,
                oauthParams,
                HttpStatusCode.TooManyRequests,
                "LOGIN_TOO_MANY_ATTEMPTS",
            )
        }

        val identifier =
            call
                .receiveParameters()["identifier"]
                ?.trim()
                .orEmpty()
        if (identifier.isEmpty() || identifier.length > MAX_IDENTIFIER_LENGTH) {
            return@post call.respondFirstStep(
                ctx,
                identityProviderRepository,
                oauthParams,
                HttpStatusCode.UnprocessableEntity,
                "LOGIN_IDENTIFIER_REQUIRED",
            )
        }

        when (signInRouter.routeFor(ctx.tenant, identifier)) {
            SignInRoute.WorkspaceMethods -> {
                call.setAuthContextCookie(
                    oauthParams.copy(loginIdentifier = identifier),
                    slug,
                    encryptionService,
                    secure,
                )
                call.respondRedirect("/t/$slug/authorize")
            }
        }
    }

    get("/authorize/change-identifier") {
        val slug = call.attributes[AuthTenantAttr].slug
        call.getAuthContext(encryptionService)?.let {
            call.setAuthContextCookie(it.copy(loginIdentifier = null), slug, encryptionService, secure)
        }
        call.respondRedirect("/t/$slug/authorize")
    }
}

private suspend fun ApplicationCall.respondFirstStep(
    ctx: AuthTenantContext,
    identityProviderRepository: IdentityProviderRepository?,
    oauthParams: AuthView.OAuthParams,
    status: HttpStatusCode,
    errorKey: String,
) = respondHtml(
    status,
    ctx.loginPage(
        identityProviderRepository,
        oauthParams = oauthParams.copy(loginIdentifier = null),
        error = ctx.viewContext.t(errorKey),
    ),
)
