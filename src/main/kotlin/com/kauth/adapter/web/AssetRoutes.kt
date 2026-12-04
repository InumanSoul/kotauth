package com.kauth.adapter.web

import com.kauth.domain.model.isAssetPath
import com.kauth.domain.port.AssetStore
import com.kauth.domain.port.TenantRepository
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

private const val ASSET_CACHE_CONTROL = "public, max-age=31536000, immutable"

/** Serves workspace images by content hash; public, since they appear on pages shown before sign-in. */
internal fun Route.assetRoutes(
    tenantRepository: TenantRepository,
    assetStore: AssetStore,
) {
    get("/t/{slug}/assets/{file}") {
        val slug = call.parameters["slug"].orEmpty()
        val file = call.parameters["file"].orEmpty()
        if (!isAssetPath("/t/$slug/assets/$file")) return@get call.respond(HttpStatusCode.NotFound)

        val hash = file.substringBefore('.')
        val tenant = tenantRepository.findBySlug(slug)
        val asset = tenant?.let { assetStore.findByHash(it.id, hash) }
        if (asset == null || asset.format.extension != file.substringAfter('.')) {
            return@get call.respond(HttpStatusCode.NotFound)
        }

        val etag = "\"${asset.sha256}\""
        call.response.header(HttpHeaders.ETag, etag)
        call.response.header(HttpHeaders.CacheControl, ASSET_CACHE_CONTROL)
        call.response.header("Content-Security-Policy", "default-src 'none'")
        call.response.header("X-Content-Type-Options", "nosniff")
        if (call.request.headers[HttpHeaders.IfNoneMatch] == etag) {
            return@get call.respond(HttpStatusCode.NotModified)
        }
        call.respondBytes(asset.bytes, ContentType.parse(asset.format.contentType))
    }
}
