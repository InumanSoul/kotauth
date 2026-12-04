package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.NameFormat
import com.kauth.domain.model.WorkspaceSettingsUpdate
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.SessionRepository
import com.kauth.domain.service.AdminError
import com.kauth.domain.service.AdminResult
import com.kauth.domain.service.AdminUserService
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
 * save before it reaches the service, for input the page could not parse.
 */
internal suspend fun ApplicationCall.saveWorkspaceSettings(
    service: WorkspaceSettingsService,
    values: WorkspaceSettingsUpdate,
    savedUrl: String,
    refusal: String? = null,
    afterSave: () -> Unit = {},
    page: (error: String) -> (HTML.() -> Unit),
) {
    val slug = attributes[WorkspaceAttr].slug
    val result =
        if (refusal != null) {
            AdminResult.Failure(AdminError.Validation(refusal))
        } else {
            service.updateWorkspaceSettings(slug, values)
        }
    when (result) {
        is AdminResult.Success -> {
            afterSave()
            respondRedirect(savedUrl)
        }
        is AdminResult.Failure -> respondHtml(HttpStatusCode.UnprocessableEntity, page(result.error.message))
    }
}

/** Authentication → Sign-up and Passwords, and the session limit on the Sessions page. */
fun Route.adminAuthenticationRoutes(
    workspaceSettingsService: WorkspaceSettingsService,
    sessionRepository: SessionRepository,
    adminUserService: AdminUserService,
    applicationRepository: ApplicationRepository,
) {
    route("/authentication") {
        signUpRoutes(workspaceSettingsService)
        passwordsRoutes(workspaceSettingsService)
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
        when (val result = workspaceSettingsService.updateWorkspaceSettings(workspace.slug, values)) {
            is AdminResult.Success -> call.respondRedirect("/admin/workspaces/${workspace.slug}/sessions?saved=true")
            is AdminResult.Failure ->
                call.respondSessionsPage(
                    sessionRepository,
                    adminUserService,
                    applicationRepository,
                    status = HttpStatusCode.UnprocessableEntity,
                    limitValue = raw.orEmpty(),
                    limitError = result.error.message,
                )
        }
    }
}

private fun Route.signUpRoutes(workspaceSettingsService: WorkspaceSettingsService) {
    get("/sign-up") {
        val session = call.sessions.get<AdminSession>()!!
        call.respondHtml(
            HttpStatusCode.OK,
            AdminView.signUpPage(
                call.attributes[WorkspaceAttr],
                call.attributes[WsPairsAttr],
                session.username,
                saved = call.request.queryParameters["saved"] == "true",
                botCheckSaved = call.request.queryParameters["botCheckSaved"] == "true",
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
        call.saveWorkspaceSettings(
            workspaceSettingsService,
            values,
            savedUrl = "/admin/workspaces/${workspace.slug}/authentication/sign-up?saved=true",
            refusal = EnglishStrings.ADMIN_NAME_FORMAT_INVALID.takeIf { nameFormatRaw != null && nameFormat == null },
        ) { error ->
            AdminView.signUpPage(workspace, call.attributes[WsPairsAttr], session.username, values, error)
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
