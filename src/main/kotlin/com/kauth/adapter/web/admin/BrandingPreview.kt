package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.SignInApp
import com.kauth.adapter.web.ViewContext
import com.kauth.adapter.web.auth.AuthTenantContext
import com.kauth.adapter.web.auth.AuthView
import com.kauth.adapter.web.auth.enterCodeMessage
import com.kauth.adapter.web.auth.loginPage
import com.kauth.adapter.web.auth.toMessage
import com.kauth.domain.model.Application
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.IdentityProviderRepository
import com.kauth.domain.port.TranslationPort
import com.kauth.domain.service.AdminResult
import com.kauth.domain.service.AuthError
import com.kauth.domain.service.ConsentService
import com.kauth.domain.service.OtpError
import com.kauth.domain.service.WorkspaceSettingsService
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.html.respondHtml
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessions
import kotlinx.html.HTML
import kotlinx.html.html
import kotlinx.html.stream.appendHTML

/** Which hosted page the branding preview draws. */
enum class PreviewPage {
    SIGNIN,
    REGISTER,
    CODE,
    ;

    companion object {
        fun parse(raw: String?): PreviewPage =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: SIGNIN
    }
}

/** Which message, if any, the previewed page shows. */
enum class PreviewState {
    DEFAULT,
    ERROR,
    SUCCESS,
    ;

    companion object {
        fun parse(raw: String?): PreviewState =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: DEFAULT
    }
}

/** The application the preview names: the workspace's first enabled one by name, never one of Kotauth's own clients. */
internal fun brandingPreviewApp(
    workspace: Tenant,
    applicationRepository: ApplicationRepository?,
): Application? =
    applicationRepository
        ?.findByTenantId(workspace.id)
        ?.filter { it.enabled && !ConsentService.isBuiltIn(it.clientId) }
        ?.minWithOrNull(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

/**
 * The hosted [page] as the workspace's visitors would see it under [theme], as a whole document.
 * It is drawn inert: no form token and no bot check, and nothing is read from or written to a session.
 */
internal fun brandingPreviewHtml(
    workspace: Tenant,
    theme: TenantTheme,
    page: PreviewPage,
    state: PreviewState,
    app: Application?,
    translator: TranslationPort,
    locale: String,
    identityProviderRepository: IdentityProviderRepository? = null,
): String {
    val base = ViewContext(theme, workspace.displayName, locale, translator)
    val ctx =
        when {
            !theme.showSignInApp -> base
            app != null -> base.copy(app = base.signInApp(app))
            else -> {
                val sample = EnglishStrings.BRANDING_PREVIEW_SAMPLE_APP
                base.copy(app = SignInApp(sample, null, null, null, base.t("AUTH_CONTINUE_TO_APP", sample)))
            }
        }
    val document =
        when (page) {
            PreviewPage.SIGNIN -> signInPreview(workspace, ctx, state, identityProviderRepository)
            PreviewPage.REGISTER -> registerPreview(workspace, ctx, state)
            PreviewPage.CODE ->
                AuthView.emailOtpEnterCodePage(
                    tenantSlug = workspace.slug,
                    ctx = ctx,
                    email = EnglishStrings.BRANDING_PREVIEW_SAMPLE_EMAIL,
                    error = OtpError.ChallengeExpired.enterCodeMessage(ctx).takeIf { state == PreviewState.ERROR },
                    resent = state == PreviewState.SUCCESS,
                )
        }
    val html = buildString { appendHTML().html(block = document) }
    // Every link then asks for a new window, which the frame's empty sandbox (no allow-popups) refuses.
    return "<!DOCTYPE html>\n" + html.replaceFirst("<head>", "<head><base target=\"_blank\">")
}

private fun signInPreview(
    workspace: Tenant,
    ctx: ViewContext,
    state: PreviewState,
    identityProviderRepository: IdentityProviderRepository?,
): HTML.() -> Unit =
    AuthTenantContext(workspace.slug, workspace, ctx.theme, ctx.workspaceName, ctx).loginPage(
        identityProviderRepository,
        error = ctx.t("LOGIN_INVALID_CREDENTIALS").takeIf { state == PreviewState.ERROR },
        success = state == PreviewState.SUCCESS,
    )

private fun registerPreview(
    workspace: Tenant,
    ctx: ViewContext,
    state: PreviewState,
): HTML.() -> Unit {
    if (state == PreviewState.SUCCESS) {
        return AuthView.checkEmailPage(workspace.slug, ctx, EnglishStrings.BRANDING_PREVIEW_SAMPLE_EMAIL)
    }
    val security = workspace.securityConfig
    return AuthView.registerPage(
        tenantSlug = workspace.slug,
        ctx = ctx,
        error = AuthError.EmailAlreadyExists.toMessage(ctx).takeIf { state == PreviewState.ERROR },
        passwordPolicy = security,
        passwordLoginEnabled = security.passwordLoginEnabled,
        loginIdentifierMode = security.loginIdentifierMode,
        nameFormat = workspace.nameFormat,
        emailCodeEnabled = security.emailOtpLoginEnabled,
    )
}

/** POST …/settings/branding/preview: the branding form, unsaved, drawn onto a real hosted page. */
internal fun Route.brandingPreviewRoute(
    workspaceSettingsService: WorkspaceSettingsService,
    applicationRepository: ApplicationRepository?,
    identityProviderRepository: IdentityProviderRepository?,
    translationPort: TranslationPort,
) {
    post("/settings/branding/preview") {
        val workspace = call.attributes[WorkspaceAttr]
        val params = call.receiveParameters()
        val draft = params.brandingDraft(workspace.theme, translationPort.availableLocales)
        call.response.header(HttpHeaders.CacheControl, "no-store")
        when (val checked = workspaceSettingsService.checkTheme(workspace.slug, draft)) {
            is AdminResult.Failure ->
                call.respondText(checked.error.message, ContentType.Text.Plain, HttpStatusCode.UnprocessableEntity)
            is AdminResult.Success ->
                call.respondText(
                    brandingPreviewHtml(
                        workspace = workspace,
                        theme = checked.value,
                        page = PreviewPage.parse(params["page"]),
                        state = PreviewState.parse(params["state"]),
                        app = brandingPreviewApp(workspace, applicationRepository),
                        translator = translationPort,
                        locale = checked.value.defaultLocale ?: "en",
                        identityProviderRepository = identityProviderRepository,
                    ),
                    ContentType.Text.Html,
                )
        }
    }
}

/** Draws the branding page around the hosted sign-in page as the workspace's saved theme shows it. */
internal class BrandingPageRenderer(
    private val translationPort: TranslationPort,
    private val applicationRepository: ApplicationRepository?,
    private val identityProviderRepository: IdentityProviderRepository?,
) {
    suspend fun respond(
        call: ApplicationCall,
        status: HttpStatusCode,
        error: String? = null,
        saved: Boolean = false,
    ) {
        val workspace = call.attributes[WorkspaceAttr]
        val previewHtml =
            brandingPreviewHtml(
                workspace = workspace,
                theme = workspace.theme,
                page = PreviewPage.SIGNIN,
                state = PreviewState.DEFAULT,
                app = brandingPreviewApp(workspace, applicationRepository),
                translator = translationPort,
                locale = workspace.theme.defaultLocale ?: "en",
                identityProviderRepository = identityProviderRepository,
            )
        call.respondHtml(
            status,
            AdminView.brandingPage(
                workspace,
                call.attributes[WsPairsAttr],
                call.sessions.get<AdminSession>()!!.username,
                previewHtml = previewHtml,
                availableLocales = translationPort.availableLocales,
                error = error,
                saved = saved,
            ),
        )
    }
}
