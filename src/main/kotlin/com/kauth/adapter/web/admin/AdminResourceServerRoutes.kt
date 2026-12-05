package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.domain.model.ResourceServer
import com.kauth.domain.model.ResourceServerId
import com.kauth.domain.service.MAX_SCOPES_PER_API
import com.kauth.domain.service.MAX_SCOPE_LENGTH
import com.kauth.domain.service.ResourceServerError
import com.kauth.domain.service.ResourceServerResult
import com.kauth.domain.service.ResourceServerService
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.html.respondHtml
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post

fun Route.adminResourceServerRoutes(service: ResourceServerService) {
    val pages = ApiPages(service)

    get("/apis") {
        val ctx = call.adminContext()
        call.respondHtml(
            HttpStatusCode.OK,
            AdminView.resourceServersListPage(
                workspace = ctx.workspace,
                allWorkspaces = ctx.wsPairs,
                loggedInAs = ctx.session.username,
                resources = service.list(ctx.workspace.id),
                usedBy = service.usedBy(ctx.workspace.id),
                toastMessage = call.request.queryParameters["saved"]?.let(::toastFor),
            ),
        )
    }

    get("/apis/new") {
        pages.respondForm(call, HttpStatusCode.OK, pages.blankForm(call))
    }

    post("/apis") {
        val ctx = call.adminContext()
        val typed = TypedApi.from(call.receiveParameters())
        val (scopes, descriptions) = parseScopeLines(typed.scopesText)
        when (
            val result =
                service.create(
                    ctx.workspace.id,
                    typed.identifier,
                    typed.name,
                    typed.description,
                    scopes,
                    descriptions,
                    call.adminActor(),
                )
        ) {
            is ResourceServerResult.Success ->
                call.respondRedirect("/admin/workspaces/${ctx.slug}/apis?saved=created")
            is ResourceServerResult.Failure ->
                pages.respondRefused(call, null, typed, result.error)
        }
    }

    get("/apis/{id}/edit") {
        val api = pages.find(call) ?: return@get call.respond(HttpStatusCode.NotFound)
        pages.respondForm(call, HttpStatusCode.OK, pages.storedForm(call, api))
    }

    post("/apis/{id}") {
        val ctx = call.adminContext()
        val api = pages.find(call) ?: return@post call.respond(HttpStatusCode.NotFound)
        val typed = TypedApi.from(call.receiveParameters()).copy(identifier = api.identifier)
        val (scopes, descriptions) = parseScopeLines(typed.scopesText)
        when (
            val result =
                service.update(
                    ctx.workspace.id,
                    api.id!!,
                    typed.name,
                    typed.description,
                    scopes,
                    descriptions,
                    actor = call.adminActor(),
                )
        ) {
            is ResourceServerResult.Success ->
                call.respondRedirect("/admin/workspaces/${ctx.slug}/apis?saved=updated")
            is ResourceServerResult.Failure ->
                pages.respondRefused(call, api, typed, result.error)
        }
    }

    post("/apis/{id}/enable") { pages.setEnabled(call, enabled = true) }

    post("/apis/{id}/disable") { pages.setEnabled(call, enabled = false) }

    get("/apis/{id}/delete") {
        val api = pages.find(call) ?: return@get call.respond(HttpStatusCode.NotFound)
        pages.respondDelete(call, api, HttpStatusCode.OK)
    }

    post("/apis/{id}/delete") {
        val api = pages.find(call) ?: return@post call.respond(HttpStatusCode.NotFound)
        pages.delete(call, api, call.receiveParameters()["confirmIdentifier"]?.trim().orEmpty())
    }
}

/** The API form's fields as posted. Scopes stay the typed text, so a refused save shows it unchanged. */
private data class TypedApi(
    val identifier: String,
    val name: String,
    val description: String?,
    val scopesText: String,
) {
    companion object {
        fun from(params: Parameters) =
            TypedApi(
                identifier = params["identifier"].orEmpty(),
                name = params["name"].orEmpty(),
                description = params["description"]?.takeIf { it.isNotBlank() },
                scopesText = params["scopes"].orEmpty(),
            )
    }
}

/** Renders the API form and delete pages. Every lookup is scoped to the admin context's workspace. */
private class ApiPages(
    private val service: ResourceServerService,
) {
    fun find(call: ApplicationCall): ResourceServer? {
        val id = call.parameters["id"]?.toIntOrNull() ?: return null
        return service.get(call.adminContext().workspace.id, ResourceServerId(id))
    }

    fun blankForm(call: ApplicationCall): ApiFormPage {
        val ctx = call.adminContext()
        return ApiFormPage(workspace = ctx.workspace, allWorkspaces = ctx.wsPairs, loggedInAs = ctx.session.username)
    }

    fun storedForm(
        call: ApplicationCall,
        api: ResourceServer,
    ): ApiFormPage =
        blankForm(call).copy(
            api = api,
            identifier = api.identifier,
            name = api.name,
            description = api.description.orEmpty(),
            scopesText = scopeLines(api),
            usedBy = usedBy(call, api),
        )

    suspend fun respondRefused(
        call: ApplicationCall,
        api: ResourceServer?,
        typed: TypedApi,
        error: ResourceServerError,
    ) {
        val page =
            blankForm(call).copy(
                api = api,
                identifier = typed.identifier,
                name = typed.name,
                description = typed.description.orEmpty(),
                scopesText = typed.scopesText,
                usedBy = api?.let { usedBy(call, it) }.orEmpty(),
                error = resourceServerErrorMessage(error),
                flaggedScopes =
                    (error as? ResourceServerError.InvalidScopes)
                        ?.let { it.invalid + it.duplicates }
                        .orEmpty(),
            )
        respondForm(call, HttpStatusCode.UnprocessableEntity, page)
    }

    suspend fun respondForm(
        call: ApplicationCall,
        status: HttpStatusCode,
        page: ApiFormPage,
    ) = call.respondHtml(status, AdminView.resourceServerFormPage(page))

    suspend fun setEnabled(
        call: ApplicationCall,
        enabled: Boolean,
    ) {
        val ctx = call.adminContext()
        val api = find(call) ?: return call.respond(HttpStatusCode.NotFound)
        when (service.setEnabled(ctx.workspace.id, api.id!!, enabled, call.adminActor())) {
            is ResourceServerResult.Success ->
                call.respondRedirect(
                    "/admin/workspaces/${ctx.slug}/apis?saved=${if (enabled) "enabled" else "disabled"}",
                )
            is ResourceServerResult.Failure -> call.respond(HttpStatusCode.NotFound)
        }
    }

    suspend fun delete(
        call: ApplicationCall,
        api: ResourceServer,
        typed: String,
    ) {
        val ctx = call.adminContext()
        if (typed != api.identifier) {
            return respondDelete(
                call,
                api,
                HttpStatusCode.UnprocessableEntity,
                EnglishStrings.API_DELETE_MISMATCH,
                typed,
            )
        }
        when (val result = service.delete(ctx.workspace.id, api.id!!, call.adminActor())) {
            is ResourceServerResult.Success ->
                call.respondRedirect("/admin/workspaces/${ctx.slug}/apis?saved=deleted")
            is ResourceServerResult.Failure ->
                respondDelete(
                    call,
                    api,
                    HttpStatusCode.UnprocessableEntity,
                    resourceServerErrorMessage(result.error),
                    typed,
                )
        }
    }

    suspend fun respondDelete(
        call: ApplicationCall,
        api: ResourceServer,
        status: HttpStatusCode,
        error: String? = null,
        typed: String = "",
    ) {
        val ctx = call.adminContext()
        call.respondHtml(
            status,
            AdminView.resourceServerDeletePage(
                ApiDeletePage(
                    workspace = ctx.workspace,
                    allWorkspaces = ctx.wsPairs,
                    loggedInAs = ctx.session.username,
                    api = api,
                    authorizations = usedBy(call, api).size,
                    error = error,
                    typed = typed,
                ),
            ),
        )
    }

    private fun usedBy(
        call: ApplicationCall,
        api: ResourceServer,
    ) = service.usedBy(call.adminContext().workspace.id)[api.id].orEmpty()
}

private fun toastFor(key: String): String? =
    when (key) {
        "created" -> EnglishStrings.TOAST_API_CREATED
        "updated" -> EnglishStrings.TOAST_API_UPDATED
        "enabled" -> EnglishStrings.TOAST_API_ENABLED
        "disabled" -> EnglishStrings.TOAST_API_DISABLED
        "deleted" -> EnglishStrings.TOAST_API_DELETED
        else -> null
    }

internal fun resourceServerErrorMessage(error: ResourceServerError): String =
    when (error) {
        is ResourceServerError.InvalidIdentifier ->
            EnglishStrings.API_ERROR_IDENTIFIER.replace("{reason}", error.reason)
        ResourceServerError.InvalidName -> EnglishStrings.API_ERROR_NAME
        ResourceServerError.IdentifierAlreadyExists -> EnglishStrings.API_ERROR_IDENTIFIER_TAKEN
        is ResourceServerError.InvalidScopes -> scopeErrorMessage(error)
        ResourceServerError.NotFound -> EnglishStrings.API_ERROR_NOT_FOUND
        ResourceServerError.CrossTenant -> "Cross-tenant authorization is not allowed."
        is ResourceServerError.UndeclaredScope ->
            "This API does not declare: ${error.scopes.sorted().joinToString(", ")}."
    }

private fun scopeErrorMessage(error: ResourceServerError.InvalidScopes): String =
    listOfNotNull(
        error.invalid.takeIf { it.isNotEmpty() }?.let {
            EnglishStrings.API_SCOPES_ERROR_INVALID
                .replace("{scopes}", it.joinToString(", "))
                .replace("{max}", MAX_SCOPE_LENGTH.toString())
        },
        error.duplicates.takeIf { it.isNotEmpty() }?.let {
            EnglishStrings.API_SCOPES_ERROR_DUPLICATE.replace("{scopes}", it.joinToString(", "))
        },
        EnglishStrings.API_SCOPES_ERROR_TOO_MANY
            .replace("{max}", MAX_SCOPES_PER_API.toString())
            .takeIf { error.tooMany },
    ).joinToString(" ")

/** The scopes textarea's text for a stored API: one scope per line, its consent text after it. */
internal fun scopeLines(api: ResourceServer): String =
    api.scopes.joinToString("\n") { scope -> api.scopeDescriptions[scope]?.let { "$scope $it" } ?: scope }

/**
 * One scope per line, optionally followed by the text the consent screen shows for it. A scope
 * never contains a space (RFC 6749 §3.3), so the first space ends it. A repeated scope is kept,
 * so the service refuses it instead of it being dropped unseen.
 */
internal fun parseScopeLines(raw: String?): Pair<List<String>, Map<String, String>> {
    val entries =
        raw
            ?.lines()
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            ?.map { line ->
                val scope = line.substringBefore(' ').substringBefore('\t')
                scope to line.removePrefix(scope).trim()
            }.orEmpty()
    return entries.map { it.first } to entries.filter { it.second.isNotEmpty() }.toMap()
}
