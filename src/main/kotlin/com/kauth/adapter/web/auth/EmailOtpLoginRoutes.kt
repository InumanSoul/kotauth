package com.kauth.adapter.web.auth

import com.kauth.adapter.web.ViewContext
import com.kauth.domain.model.AuthMethods
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.service.EmailOtpService
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.OtpError
import com.kauth.domain.service.OtpSendResult
import com.kauth.domain.service.OtpVerifyResult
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
import kotlinx.coroutines.delay

private const val CONSTANT_TIME_TARGET_MS = 200L
private const val PER_IP_RATE_PREFIX = "otp_login_ip"

internal fun Route.emailOtpLoginRoutes(
    emailOtpService: EmailOtpService,
    mfaGate: MfaGate,
    oauthService: OAuthService,
    perIpLimiter: RateLimiterPort,
    encryptionService: EncryptionService,
    ssoTtlSeconds: Long,
    secure: Boolean,
) {
    get("/email-otp") {
        val ctx = call.attributes[AuthTenantAttr]
        if (ctx.tenant?.securityConfig?.emailOtpLoginEnabled != true) {
            return@get call.respondRedirect("/t/${ctx.slug}/account/login")
        }
        call.respondHtml(
            HttpStatusCode.OK,
            AuthView.emailOtpEnterEmailPage(
                tenantSlug = ctx.slug,
                ctx = ctx.viewContext,
                magicLinkEnabled = ctx.tenant.securityConfig.magicLinkEnabled,
                loginIdentifierMode = ctx.tenant.securityConfig.loginIdentifierMode,
            ),
        )
    }

    post("/email-otp/send") {
        handleSendOtp(call, emailOtpService, perIpLimiter, encryptionService, secure)
    }

    get("/email-otp/verify") {
        val ctx = call.attributes[AuthTenantAttr]
        if (ctx.tenant?.securityConfig?.emailOtpLoginEnabled != true) {
            return@get call.respondRedirect("/t/${ctx.slug}/account/login")
        }
        val otp = call.getOtpFlowContext(encryptionService)
        if (otp == null) {
            return@get call.respondRedirect("/t/${ctx.slug}/email-otp")
        }
        val resent = call.request.queryParameters["resent"] == "true"
        call.respondHtml(
            HttpStatusCode.OK,
            AuthView.emailOtpEnterCodePage(
                tenantSlug = ctx.slug,
                ctx = ctx.viewContext,
                email = otp.email,
                resent = resent,
                byIdentifier = otp.byIdentifier,
            ),
        )
    }

    post("/email-otp/verify") {
        handleVerifyOtp(call, emailOtpService, mfaGate, oauthService, encryptionService, ssoTtlSeconds, secure)
    }
}

private suspend fun handleSendOtp(
    call: ApplicationCall,
    emailOtpService: EmailOtpService,
    perIpLimiter: RateLimiterPort,
    encryptionService: EncryptionService,
    secure: Boolean,
) {
    val ctx = call.attributes[AuthTenantAttr]
    if (ctx.tenant?.securityConfig?.emailOtpLoginEnabled != true) {
        return call.respondRedirect("/t/${ctx.slug}/account/login")
    }

    val params = call.receiveParameters()
    // `identifier`: forms taking the workspace's sign-in identifier. `email`: address-only forms.
    val identifier = params["identifier"]?.trim()
    val typed = identifier ?: params["email"]?.trim()?.lowercase().orEmpty()
    val isResend = params["resend"] == "true"
    val ipAddress = call.request.origin.remoteAddress

    if (typed.isBlank() || (identifier == null && "@" !in typed)) {
        val key = if (identifier == null) "EMAIL_OTP_INVALID_EMAIL" else "LOGIN_IDENTIFIER_REQUIRED"
        return call.respondEmailPage(ctx, ctx.viewContext.t(key))
    }

    if (!perIpLimiter.isAllowed("$PER_IP_RATE_PREFIX:$ipAddress")) {
        return call.respondRedirect("/t/${ctx.slug}/email-otp/verify${if (isResend) "?resent=true" else ""}")
    }

    val oauthParams = call.getAuthContext(encryptionService) ?: AuthView.OAuthParams()
    // Only this browser's previous code is replaced; one another browser holds keeps working.
    val replacing = call.getOtpFlowContext(encryptionService)?.challengeId

    val result =
        paddedTo(CONSTANT_TIME_TARGET_MS) {
            if (identifier != null) {
                emailOtpService.sendOtpForIdentifier(
                    tenantSlug = ctx.slug,
                    identifier = identifier,
                    originatingClientId = oauthParams.clientId,
                    ipAddress = ipAddress,
                    replacing = replacing,
                )
            } else {
                emailOtpService.sendOtp(
                    tenantSlug = ctx.slug,
                    email = typed,
                    originatingClientId = oauthParams.clientId,
                    ipAddress = ipAddress,
                    replacing = replacing,
                )
            }
        }

    when (result) {
        is OtpSendResult.Success -> {
            call.setAuthContextCookie(
                params = oauthParams,
                slug = ctx.slug,
                encryptionService = encryptionService,
                secure = secure,
                otpChallengeId = result.challengeId,
                otpEmail = typed,
                otpByIdentifier = identifier != null,
            )
            call.respondRedirect("/t/${ctx.slug}/email-otp/verify${if (isResend) "?resent=true" else ""}")
        }
        is OtpSendResult.Failure -> call.respondEmailPage(ctx, "Could not send the code. Try again in a moment.")
    }
}

private suspend fun ApplicationCall.respondEmailPage(
    ctx: AuthTenantContext,
    error: String,
) {
    val security = ctx.tenant?.securityConfig ?: return respondRedirect("/t/${ctx.slug}/account/login")
    respondHtml(
        HttpStatusCode.OK,
        AuthView.emailOtpEnterEmailPage(
            tenantSlug = ctx.slug,
            ctx = ctx.viewContext,
            magicLinkEnabled = security.magicLinkEnabled,
            loginIdentifierMode = security.loginIdentifierMode,
            error = error,
        ),
    )
}

/** Runs [block], then waits out whatever is left of [targetMs], so fast and slow branches answer alike. */
private suspend fun <T> paddedTo(
    targetMs: Long,
    block: () -> T,
): T {
    val start = System.nanoTime()
    val result = block()
    val remaining = targetMs - (System.nanoTime() - start) / 1_000_000
    if (remaining > 0) delay(remaining)
    return result
}

private suspend fun handleVerifyOtp(
    call: ApplicationCall,
    emailOtpService: EmailOtpService,
    mfaGate: MfaGate,
    oauthService: OAuthService,
    encryptionService: EncryptionService,
    ssoTtlSeconds: Long,
    secure: Boolean,
) {
    val ctx = call.attributes[AuthTenantAttr]
    if (ctx.tenant?.securityConfig?.emailOtpLoginEnabled != true) {
        return call.respondRedirect("/t/${ctx.slug}/account/login")
    }

    val otp = call.getOtpFlowContext(encryptionService)
    if (otp == null) {
        return call.respondRedirect("/t/${ctx.slug}/email-otp")
    }

    val params = call.receiveParameters()
    val code = params["code"]?.trim().orEmpty()
    val ipAddress = call.request.origin.remoteAddress

    if (!code.matches(Regex("\\d{6}"))) {
        return call.respondHtml(
            HttpStatusCode.OK,
            AuthView.emailOtpEnterCodePage(
                tenantSlug = ctx.slug,
                ctx = ctx.viewContext,
                email = otp.email,
                byIdentifier = otp.byIdentifier,
                error = "Enter the 6-digit code from your email.",
            ),
        )
    }

    // Padded so a decoy, a locked-out address and a real account take the same time to refuse.
    when (
        val result =
            paddedTo(CONSTANT_TIME_TARGET_MS) {
                emailOtpService.verifyOtp(
                    tenantSlug = ctx.slug,
                    challengeId = otp.challengeId,
                    code = code,
                    ipAddress = ipAddress,
                )
            }
    ) {
        is OtpVerifyResult.Failure ->
            call.respondHtml(
                HttpStatusCode.OK,
                AuthView.emailOtpEnterCodePage(
                    tenantSlug = ctx.slug,
                    ctx = ctx.viewContext,
                    email = otp.email,
                    byIdentifier = otp.byIdentifier,
                    error = result.error.enterCodeMessage(ctx.viewContext),
                ),
            )
        is OtpVerifyResult.Success -> {
            val tenant = ctx.tenant
            val oauthParams = call.getAuthContext(encryptionService) ?: AuthView.OAuthParams()
            call.finishSignIn(
                gate = mfaGate,
                slug = ctx.slug,
                userId = result.userId,
                tenant = tenant,
                oauthParams = oauthParams,
                ipAddress = ipAddress,
                ssoTtlSeconds = ssoTtlSeconds,
                secure = secure,
                oauthService = oauthService,
                encryptionService = encryptionService,
                renderError = { message ->
                    call.respondHtml(
                        HttpStatusCode.BadRequest,
                        AuthView.emailOtpErrorPage(
                            tenantSlug = ctx.slug,
                            ctx = ctx.viewContext,
                            error = message,
                        ),
                    )
                },
                firstFactor = listOf(AuthMethods.ONE_TIME_CODE),
            )
        }
    }
}

/** What the enter-code page says about a refused code. */
internal fun OtpError.enterCodeMessage(ctx: ViewContext): String =
    when (this) {
        OtpError.InvalidOtp -> ctx.t("EMAIL_OTP_ERROR_INVALID")
        OtpError.ChallengeExpired -> ctx.t("EMAIL_OTP_ERROR_EXPIRED")
        OtpError.TooManyAttempts -> ctx.t("EMAIL_OTP_ERROR_TOO_MANY_ATTEMPTS")
        OtpError.InvalidClient, OtpError.InvalidScope -> ctx.t("EMAIL_OTP_ERROR_MISCONFIGURED")
        OtpError.TenantNotFound -> ctx.t("EMAIL_OTP_ERROR_WORKSPACE_NOT_FOUND")
    }
