package com.kauth.adapter.web.api

import com.kauth.domain.model.ApiKey
import com.kauth.domain.model.ApiKeyActor
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin

/** The API key behind this call, as recorded on the audit event of what it does. */
internal fun ApplicationCall.apiKeyActor(key: ApiKey = attributes[ApiKeyAttr]): ApiKeyActor =
    ApiKeyActor(
        apiKeyId = key.id!!,
        name = key.name,
        ipAddress = request.origin.remoteAddress,
        userAgent = request.headers[HttpHeaders.UserAgent],
    )
