package com.kauth.adapter.web.admin

import io.ktor.server.request.queryString
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

private class LegacyAddress(
    val old: String,
    val new: String,
    val fragment: String? = null,
)

// Bookmarks from before the console was reorganised. Only GETs: a stale form post has no page to land on.
private val legacyAddresses =
    listOf(
        LegacyAddress("settings/security", "authentication/passwords"),
        LegacyAddress("settings/smtp", "settings/email"),
        LegacyAddress("mfa", "authentication/mfa"),
        LegacyAddress("settings/passkeys", "authentication/mfa"),
        LegacyAddress("settings/sign-in-methods", "authentication/sign-in-methods"),
        LegacyAddress("settings/identity-providers", "authentication/sign-in-methods", fragment = "providers"),
    )

/** Old console addresses, inside the workspace route so they sit behind the same sign-in guard. */
fun Route.adminLegacyRedirects() {
    for (address in legacyAddresses) {
        get("/${address.old}") {
            val slug = call.attributes[WorkspaceAttr].slug
            val query = call.request.queryString()
            val location =
                buildString {
                    append("/admin/workspaces/$slug/${address.new}")
                    if (query.isNotEmpty()) append('?').append(query)
                    address.fragment?.let { append('#').append(it) }
                }
            call.respondRedirect(location)
        }
    }
}
