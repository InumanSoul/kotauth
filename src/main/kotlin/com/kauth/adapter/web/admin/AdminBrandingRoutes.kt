package com.kauth.adapter.web.admin

import com.kauth.domain.model.TenantEmailBranding
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.IdentityProviderRepository
import com.kauth.domain.port.TranslationPort
import com.kauth.domain.service.AdminResult
import com.kauth.domain.service.WorkspaceSettingsService
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post

/** GET and POST …/settings/branding, and the preview route beside them. */
internal fun Route.adminBrandingRoutes(
    workspaceSettingsService: WorkspaceSettingsService,
    brandingPage: BrandingPageRenderer,
    applicationRepository: ApplicationRepository?,
    identityProviderRepository: IdentityProviderRepository?,
    translationPort: TranslationPort,
) {
    get("/settings/branding") {
        brandingPage.respond(call, HttpStatusCode.OK, saved = call.request.queryParameters["saved"] == "true")
    }

    post("/settings/branding") {
        val workspace = call.attributes[WorkspaceAttr]
        val slug = workspace.slug
        val params = call.receiveParameters()
        val theme = params.brandingDraft(workspace.theme, translationPort.availableLocales)
        val supportEmail = params.supportEmailDraft()
        val themeResult = workspaceSettingsService.updateTheme(slug, theme, call.adminActor())
        if (themeResult is AdminResult.Failure) {
            return@post brandingPage.respond(call, HttpStatusCode.UnprocessableEntity, themeResult.error.message)
        }
        val emailBranding =
            workspace.emailBranding?.copy(supportEmail = supportEmail)
                ?: TenantEmailBranding(tenantId = workspace.id, supportEmail = supportEmail)
        val emailResult = workspaceSettingsService.updateEmailBranding(slug, emailBranding, call.adminActor())
        if (emailResult is AdminResult.Failure) {
            return@post brandingPage.respond(call, HttpStatusCode.UnprocessableEntity, emailResult.error.message)
        }
        call.respondRedirect("/admin/workspaces/$slug/settings/branding?saved=true")
    }

    brandingPreviewRoute(workspaceSettingsService, applicationRepository, identityProviderRepository, translationPort)
}
