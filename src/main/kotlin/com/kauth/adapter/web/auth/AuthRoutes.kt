package com.kauth.adapter.web.auth

import com.kauth.adapter.web.ViewContext
import com.kauth.adapter.web.plugin.TenantCorsPlugin
import com.kauth.adapter.web.plugin.TenantCspPlugin
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.port.CorsPort
import com.kauth.domain.port.IdentityProviderRepository
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.port.ResourceServerRepository
import com.kauth.domain.port.RoleRepository
import com.kauth.domain.port.TenantRepository
import com.kauth.domain.port.TranslationPort
import com.kauth.domain.service.AuthService
import com.kauth.domain.service.BotCheckService
import com.kauth.domain.service.CorsService
import com.kauth.domain.service.CredentialFlowService
import com.kauth.domain.service.EmailConfirmationService
import com.kauth.domain.service.MfaService
import com.kauth.domain.service.OAuthService
import com.kauth.domain.service.SocialLoginService
import com.kauth.domain.service.WebAuthnService
import com.kauth.infrastructure.EncryptionService
import com.kauth.infrastructure.InMemoryRateLimiter
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.createRouteScopedPlugin
import io.ktor.server.request.path
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.route

fun Route.authRoutes(
    authService: AuthService,
    oauthService: OAuthService,
    tenantRepository: TenantRepository,
    loginRateLimiter: RateLimiterPort,
    registerRateLimiter: RateLimiterPort,
    tokenRateLimiter: RateLimiterPort,
    mfaRateLimiter: RateLimiterPort = InMemoryRateLimiter(maxRequests = 5, windowSeconds = 300),
    credentialFlowService: CredentialFlowService,
    mfaService: MfaService? = null,
    roleRepository: RoleRepository? = null,
    socialLoginService: SocialLoginService? = null,
    identityProviderRepository: IdentityProviderRepository? = null,
    resourceServerRepository: ResourceServerRepository? = null,
    baseUrl: String = "",
    encryptionService: EncryptionService,
    corsService: CorsService? = null,
    corsPort: CorsPort? = null,
    translationPort: TranslationPort,
    ssoTtlSeconds: Long = 86_400L,
    emailOtpService: com.kauth.domain.service.EmailOtpService? = null,
    otpIpRateLimiter: RateLimiterPort? = null,
    webAuthnService: WebAuthnService? = null,
    passkeyRateLimiter: RateLimiterPort? = null,
    socialRateLimiter: RateLimiterPort = InMemoryRateLimiter(maxRequests = 10, windowSeconds = 60),
    auditLogPort: com.kauth.domain.port.AuditLogPort? = null,
    consentService: com.kauth.domain.service.ConsentService? = null,
    botCheckService: BotCheckService = BotCheckService(emptyList()),
    emailConfirmationService: EmailConfirmationService? = null,
) {
    route("/t/{slug}") {
        if (corsService != null) {
            install(TenantCorsPlugin) {
                this.corsService = corsService
            }
        }
        if (corsPort != null) {
            install(TenantCspPlugin) {
                this.corsPort = corsPort
                // Only the register page embeds the bot check's widget, and only while it is on.
                challengeOrigins = { call, slug ->
                    if (call.request.path() == "/t/$slug/register") {
                        tenantRepository
                            .findBySlug(slug)
                            ?.let { BotCheckWidget.of(it.botCheck) }
                            ?.let { setOf(it.origin) }
                            .orEmpty()
                    } else {
                        emptySet()
                    }
                }
            }
        }

        // Resolve tenant context once per request
        val authTenantPlugin =
            createRouteScopedPlugin("AuthTenantPlugin") {
                onCall { call ->
                    val slug =
                        call.parameters["slug"]
                            ?: return@onCall call.respond(HttpStatusCode.BadRequest)
                    val tenant = tenantRepository.findBySlug(slug)
                    val theme = tenant?.theme ?: TenantTheme.DEFAULT
                    val workspaceName = tenant?.displayName ?: "KotAuth"
                    val locale = call.resolveLocale(tenant, translationPort)
                    // The flow's application brands the pages; GET /authorize swaps in the one it was asked for.
                    val viewContext =
                        ViewContext(
                            theme = theme,
                            workspaceName = workspaceName,
                            locale = locale,
                            translator = translationPort,
                        )
                    val signInApp =
                        tenant?.let { t ->
                            call
                                .getAuthContext(encryptionService)
                                ?.clientId
                                ?.let { oauthService.signInApplication(t.id, it) }
                                ?.let(viewContext::signInApp)
                        }
                    call.attributes.put(
                        AuthTenantAttr,
                        AuthTenantContext(
                            slug = slug,
                            tenant = tenant,
                            theme = theme,
                            workspaceName = workspaceName,
                            viewContext = viewContext.copy(app = signInApp),
                        ),
                    )
                }
            }
        val mfaGate =
            MfaGate(
                mfaService,
                roleRepository,
                emailConfirmationService,
                passkeyStepAvailable = webAuthnService != null,
            )
        install(authTenantPlugin)

        registerRoutes(
            authService = authService,
            oauthService = oauthService,
            credentialFlowService = credentialFlowService,
            mfaGate = mfaGate,
            registerRateLimiter = registerRateLimiter,
            identityProviderRepository = identityProviderRepository,
            baseUrl = baseUrl,
            encryptionService = encryptionService,
            ssoTtlSeconds = ssoTtlSeconds,
            botCheckService = botCheckService,
            emailConfirmationService = emailConfirmationService,
        )

        selfServiceRoutes(
            credentialFlowService = credentialFlowService,
            registerRateLimiter = registerRateLimiter,
        )

        checkEmailRoutes(
            emailConfirmationService = emailConfirmationService,
            resendIpLimiter = registerRateLimiter,
            encryptionService = encryptionService,
            secure = baseUrl.startsWith("https://", ignoreCase = true),
        )

        verifyEmailLinkRoute(
            credentialFlowService = credentialFlowService,
            mfaGate = mfaGate,
            oauthService = oauthService,
            encryptionService = encryptionService,
            ssoTtlSeconds = ssoTtlSeconds,
            secure = baseUrl.startsWith("https://", ignoreCase = true),
            emailConfirmationService = emailConfirmationService,
        )

        acceptInviteRoutes(
            credentialFlowService = credentialFlowService,
            rateLimiter = registerRateLimiter,
            encryptionService = encryptionService,
            ssoTtlSeconds = ssoTtlSeconds,
            secure = baseUrl.startsWith("https://", ignoreCase = true),
        )

        forceChangePasswordRoutes(
            credentialFlowService = credentialFlowService,
            rateLimiter = registerRateLimiter,
        )

        magicLinkRoutes(
            mfaGate = mfaGate,
            credentialFlowService = credentialFlowService,
            rateLimiter = registerRateLimiter,
            encryptionService = encryptionService,
            oauthService = oauthService,
            ssoTtlSeconds = ssoTtlSeconds,
            secure = baseUrl.startsWith("https://", ignoreCase = true),
        )

        if (emailOtpService != null && otpIpRateLimiter != null) {
            emailOtpLoginRoutes(
                mfaGate = mfaGate,
                emailOtpService = emailOtpService,
                oauthService = oauthService,
                perIpLimiter = otpIpRateLimiter,
                encryptionService = encryptionService,
                ssoTtlSeconds = ssoTtlSeconds,
                secure = baseUrl.startsWith("https://", ignoreCase = true),
            )
        }

        if (webAuthnService != null && passkeyRateLimiter != null) {
            passkeyAuthRoutes(
                mfaGate = mfaGate,
                webAuthnService = webAuthnService,
                oauthService = oauthService,
                encryptionService = encryptionService,
                rateLimiter = passkeyRateLimiter,
                ssoTtlSeconds = ssoTtlSeconds,
                secure = baseUrl.startsWith("https://", ignoreCase = true),
            )
        }

        if (consentService != null) {
            consentRoutes(
                consentService = consentService,
                oauthService = oauthService,
                encryptionService = encryptionService,
                ssoTtlSeconds = ssoTtlSeconds,
                secure = baseUrl.startsWith("https://", ignoreCase = true),
            )
        }

        mfaRoutes(
            oauthService = oauthService,
            mfaService = mfaService,
            mfaGate = mfaGate,
            encryptionService = encryptionService,
            mfaRateLimiter = mfaRateLimiter,
            ssoTtlSeconds = ssoTtlSeconds,
            secure = baseUrl.startsWith("https://", ignoreCase = true),
        )

        if (webAuthnService != null) {
            passkeySecondFactorRoutes(
                webAuthnService = webAuthnService,
                oauthService = oauthService,
                encryptionService = encryptionService,
                mfaRateLimiter = mfaRateLimiter,
                ssoTtlSeconds = ssoTtlSeconds,
                secure = baseUrl.startsWith("https://", ignoreCase = true),
            )
        }

        mfaEnrollmentRoutes(
            oauthService = oauthService,
            mfaService = mfaService,
            encryptionService = encryptionService,
            mfaRateLimiter = mfaRateLimiter,
            ssoTtlSeconds = ssoTtlSeconds,
            secure = baseUrl.startsWith("https://", ignoreCase = true),
        )

        socialLoginRoutes(
            mfaGate = mfaGate,
            oauthService = oauthService,
            socialLoginService = socialLoginService,
            identityProviderRepository = identityProviderRepository,
            encryptionService = encryptionService,
            baseUrl = baseUrl,
            ssoTtlSeconds = ssoTtlSeconds,
            socialRateLimiter = socialRateLimiter,
            auditLogPort = auditLogPort,
        )

        oauthProtocolRoutes(
            oauthService = oauthService,
            identityProviderRepository = identityProviderRepository,
            tokenRateLimiter = tokenRateLimiter,
            authService = authService,
            mfaGate = mfaGate,
            encryptionService = encryptionService,
            loginRateLimiter = loginRateLimiter,
            resourceServerRepository = resourceServerRepository,
            baseUrl = baseUrl,
            ssoTtlSeconds = ssoTtlSeconds,
        )
    }
}
