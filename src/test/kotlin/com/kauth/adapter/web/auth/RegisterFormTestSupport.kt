package com.kauth.adapter.web.auth

import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.cookie
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Parameters
import io.ktor.http.parseServerSetCookieHeader

private const val REGISTER_CSRF_COOKIE = "KOTAUTH_REGISTER_CSRF"

/**
 * Submits the register form the way a browser does: loads the page at [url] first, then posts
 * [formParameters] with the form token and cookie that page handed out. [block] applies to both.
 */
internal suspend fun HttpClient.submitRegisterForm(
    url: String,
    formParameters: Parameters,
    block: HttpRequestBuilder.() -> Unit = {},
): HttpResponse {
    val page = get(url, block)
    val csrf =
        Regex("name=\"csrf\" value=\"([^\"]+)\"")
            .find(page.bodyAsText())
            ?.groupValues
            ?.get(1)
            .orEmpty()
    val token =
        page.headers
            .getAll("Set-Cookie")
            .orEmpty()
            .map(::parseServerSetCookieHeader)
            .firstOrNull { it.name == REGISTER_CSRF_COOKIE }
            ?.value
    return submitForm(
        url = url,
        formParameters =
            Parameters.build {
                appendAll(formParameters)
                append("csrf", csrf)
            },
    ) {
        block()
        if (token != null) cookie(REGISTER_CSRF_COOKIE, token)
    }
}
