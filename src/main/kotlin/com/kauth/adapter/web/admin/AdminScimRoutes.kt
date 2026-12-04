package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.scim.scimDialectFor
import com.kauth.adapter.web.scim.scimDialects
import com.kauth.domain.model.ApiKey
import com.kauth.domain.model.ApiScope
import com.kauth.domain.service.ApiKeyResult
import com.kauth.domain.service.ApiKeyService
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.html.respondHtml
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessions

/**
 * Admin routes for the SCIM provisioning page.
 *
 * The page creates a key with the scim scope and nothing else; every other change to a key
 * (dialect, revoke, delete) is posted to the API key routes.
 */
fun Route.adminScimRoutes(
    apiKeyService: ApiKeyService?,
    baseUrl: String,
    flash: FlashCookies,
) {
    get("/provisioning") {
        val session = call.sessions.get<AdminSession>()!!
        val workspace = call.attributes[WorkspaceAttr]
        val newKey = flash.take(call, scimKeyFlashPurpose(workspace.slug), session.username)
        // A page holding the key must not come back from the history cache on Back.
        if (newKey != null) call.response.header(HttpHeaders.CacheControl, "no-store")
        val toast =
            if (call.request.queryParameters["saved"] == "dialect") {
                EnglishStrings.SCIM_DIALECT_SAVED_TOAST
            } else {
                null
            }
        call.respondProvisioningPage(apiKeyService, baseUrl, HttpStatusCode.OK, ScimKeyForm(newKey = newKey), toast)
    }

    post("/provisioning/keys") {
        val session = call.sessions.get<AdminSession>()!!
        val workspace = call.attributes[WorkspaceAttr]
        val svc = apiKeyService ?: return@post call.respond(HttpStatusCode.ServiceUnavailable)
        val params = call.receiveParameters()
        val name = params["name"]?.trim().orEmpty()
        // Refused rather than resolved, as on the API key form: the selector only offers
        // registered ids, so anything else is a stale or tampered form.
        val submittedDialect = params["dialect"]?.takeIf { it.isNotBlank() }
        if (submittedDialect != null && scimDialects.none { it.id == submittedDialect }) {
            val form = ScimKeyForm(name = name, error = EnglishStrings.SCIM_DIALECT_UNKNOWN_REFUSAL)
            return@post call.respondProvisioningPage(svc, baseUrl, HttpStatusCode.UnprocessableEntity, form)
        }
        val dialect = scimDialectFor(submittedDialect).id
        when (val result = svc.create(workspace.id, name, listOf(ApiScope.SCIM), null, dialect)) {
            is ApiKeyResult.Success -> {
                flash.put(call, scimKeyFlashPurpose(workspace.slug), session.username, result.value.rawKey)
                call.respondRedirect("/admin/workspaces/${workspace.slug}/provisioning#step-2")
            }
            is ApiKeyResult.Failure -> {
                val form = ScimKeyForm(name = name, dialect = dialect, error = result.error.message)
                call.respondProvisioningPage(svc, baseUrl, HttpStatusCode.UnprocessableEntity, form)
            }
        }
    }
}

/** The create-key form's state: a key just created, or the values to show again with an error. */
data class ScimKeyForm(
    val newKey: String? = null,
    val name: String? = null,
    val dialect: String = ApiKey.DEFAULT_SCIM_DIALECT,
    val error: String? = null,
)

private suspend fun ApplicationCall.respondProvisioningPage(
    apiKeyService: ApiKeyService?,
    baseUrl: String,
    status: HttpStatusCode,
    form: ScimKeyForm,
    toast: String? = null,
) {
    val session = sessions.get<AdminSession>()!!
    val workspace = attributes[WorkspaceAttr]
    val allKeys = apiKeyService?.listForTenant(workspace.id).orEmpty()
    respondHtml(
        status,
        AdminView.scimProvisioningPage(
            workspace = workspace,
            scimKeys = allKeys.filter { ApiScope.SCIM in it.scopes },
            endpointUrl = scimEndpointUrl(workspace.publicOrigin(baseUrl), workspace.slug),
            allWorkspaces = attributes[WsPairsAttr],
            loggedInAs = session.username,
            toastMessage = toast,
            keyForm = form.copy(name = form.name ?: suggestedKeyName(allKeys)),
        ),
    )
}

/** The default key name, numbered past any key that already holds it, since names are unique. */
private fun suggestedKeyName(keys: List<ApiKey>): String {
    val taken = keys.map { it.name }.toSet()
    val base = EnglishStrings.SCIM_KEY_NAME_DEFAULT
    return generateSequence(1) { it + 1 }
        .map { if (it == 1) base else "$base $it" }
        .first { it !in taken }
}

internal fun scimKeyFlashPurpose(slug: String) = "scim-key:$slug"

/** Mirrors the `/t/{tenantSlug}/scim/v2` mount in `ApiRoutes` — an operator copies this verbatim. */
internal fun scimEndpointUrl(
    baseUrl: String,
    slug: String,
): String = "${baseUrl.trimEnd('/')}/t/$slug/scim/v2"
