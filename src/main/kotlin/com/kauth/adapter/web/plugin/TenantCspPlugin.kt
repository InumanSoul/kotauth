package com.kauth.adapter.web.plugin

import com.kauth.domain.port.CorsPort
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createRouteScopedPlugin

private const val CSP_HEADER = "Content-Security-Policy"

class TenantCspPluginConfig {
    lateinit var corsPort: CorsPort
    var tenantSlugParam: String = "slug"

    /**
     * Origins of a bot-check widget this response's page embeds, given the call and the
     * workspace slug. One header carries them, since a second CSP header could only narrow it.
     */
    var challengeOrigins: (ApplicationCall, String) -> Set<String> = { _, _ -> emptySet() }
}

val TenantCspPlugin =
    createRouteScopedPlugin("TenantCspPlugin", ::TenantCspPluginConfig) {
        val corsPort = pluginConfig.corsPort
        val slugParam = pluginConfig.tenantSlugParam
        val challengeOrigins = pluginConfig.challengeOrigins

        onCall { call ->
            val slug = call.parameters[slugParam] ?: return@onCall
            val origins = corsPort.policyForTenant(slug)?.allowedOrigins.orEmpty()
            call.response.headers.append(CSP_HEADER, buildCspPolicy(origins, challengeOrigins(call, slug)))
        }
    }
