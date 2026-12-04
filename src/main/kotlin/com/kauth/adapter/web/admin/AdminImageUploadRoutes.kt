package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings
import com.kauth.adapter.web.plugin.MaxRequestBodyBytesAttr
import com.kauth.domain.model.Application
import com.kauth.domain.model.AssetSlot
import com.kauth.domain.port.ApplicationRepository
import com.kauth.domain.port.RateLimiterPort
import com.kauth.domain.service.AdminError
import com.kauth.domain.service.AdminResult
import com.kauth.domain.service.BrandingAssetService
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.cio.CIOMultipartDataBase
import io.ktor.http.cio.ParserException
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.log
import io.ktor.server.html.respondHtml
import io.ktor.server.plugins.PayloadTooLargeException
import io.ktor.server.request.contentType
import io.ktor.server.request.header
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessions
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.InternalAPI
import io.ktor.utils.io.discard
import io.ktor.utils.io.toByteArray
import kotlinx.coroutines.coroutineScope
import kotlinx.io.IOException

internal const val IMAGE_MAX_BYTES = 5L * 1024 * 1024
internal const val IMAGE_FIELD = "image"

private const val MAX_DRAINED_BYTES = 4 * IMAGE_MAX_BYTES

// Room for the multipart boundary and part headers around a file of IMAGE_MAX_BYTES.
private const val MULTIPART_OVERHEAD_BYTES = 64L * 1024

/** Re-renders the page an upload form sits on, with [error] shown and [status] set. */
internal typealias ImagePageRenderer = suspend ApplicationCall.(status: HttpStatusCode, error: String) -> Unit

private val BRANDING_SLOTS =
    mapOf(
        "logo" to AssetSlot.LOGO,
        "favicon" to AssetSlot.FAVICON,
        "background" to AssetSlot.LOGIN_BACKGROUND,
    )

/**
 * The console's image uploads, inside a workspace route: `POST /settings/branding/image/{slot}`
 * (logo, favicon, background) and `POST /applications/{clientId}/icon`, each with a `/remove`.
 * Refusals re-render the page the form sits on.
 */
internal fun Route.adminImageUploadRoutes(
    brandingAssetService: BrandingAssetService,
    uploadRateLimiter: RateLimiterPort?,
    applicationRepository: ApplicationRepository,
    availableLocales: Set<String>,
) {
    val brandingPage: ImagePageRenderer = { status, error ->
        respondHtml(
            status,
            AdminView.brandingPage(
                attributes[WorkspaceAttr],
                attributes[WsPairsAttr],
                sessions.get<AdminSession>()!!.username,
                availableLocales = availableLocales,
                error = error,
            ),
        )
    }
    route("/settings/branding/image/{slot}") {
        post {
            val slot = BRANDING_SLOTS[call.parameters["slot"]] ?: return@post call.respond(HttpStatusCode.NotFound)
            val slug = call.attributes[WorkspaceAttr].slug
            val result =
                call.receiveImageOrRespond(uploadRateLimiter, brandingPage) { bytes ->
                    brandingAssetService.uploadWorkspaceImage(slug, slot, bytes)
                } ?: return@post
            call.respondImageResult(result, brandingPath(slug), brandingPage)
        }
        post("/remove") {
            val slot = BRANDING_SLOTS[call.parameters["slot"]] ?: return@post call.respond(HttpStatusCode.NotFound)
            val slug = call.attributes[WorkspaceAttr].slug
            call.respondImageResult(
                brandingAssetService.removeWorkspaceImage(slug, slot),
                brandingPath(slug),
                brandingPage,
            )
        }
    }

    route("/applications/{clientId}/icon") {
        fun ApplicationCall.application(): Application? =
            parameters["clientId"]?.let { applicationRepository.findByClientId(attributes[WorkspaceAttr].id, it) }

        fun editPage(app: Application): ImagePageRenderer =
            { status, error ->
                val workspace = attributes[WorkspaceAttr]
                respondHtml(
                    status,
                    AdminView.editApplicationPage(
                        workspace,
                        app,
                        attributes[WsPairsAttr],
                        applicationRepository.findByTenantId(workspace.id),
                        sessions.get<AdminSession>()!!.username,
                        error = error,
                    ),
                )
            }

        post {
            val app = call.application() ?: return@post call.respond(HttpStatusCode.NotFound)
            val workspace = call.attributes[WorkspaceAttr]
            val result =
                call.receiveImageOrRespond(uploadRateLimiter, editPage(app)) { bytes ->
                    brandingAssetService.uploadApplicationIcon(workspace.id, app.id, bytes)
                } ?: return@post
            call.respondImageResult(result, editPath(workspace.slug, app.clientId), editPage(app))
        }
        post("/remove") {
            val app = call.application() ?: return@post call.respond(HttpStatusCode.NotFound)
            val workspace = call.attributes[WorkspaceAttr]
            val result = brandingAssetService.removeApplicationIcon(workspace.id, app.id)
            call.respondImageResult(result, editPath(workspace.slug, app.clientId), editPage(app))
        }
    }
}

/**
 * The URL a saved form should store for an image field. A field still holding the value the page
 * was rendered with was not touched, so the stored URL wins: an upload made since (in another tab)
 * must survive saving an older copy of the page. Null when the form did not carry the field.
 */
internal fun Parameters.submittedImageUrl(
    name: String,
    stored: String?,
): String? {
    val submitted = this[name]?.trim() ?: return null
    val rendered = this["${name}Rendered"]?.trim() ?: return submitted
    return if (submitted == rendered) stored.orEmpty() else submitted
}

private fun brandingPath(slug: String) = "/admin/workspaces/$slug/settings/branding?saved=true"

private fun editPath(
    slug: String,
    clientId: String,
) = "/admin/workspaces/$slug/applications/$clientId/edit"

private sealed interface ImageUpload {
    class Received(
        val bytes: ByteArray,
    ) : ImageUpload

    data object TooLarge : ImageUpload

    data object Missing : ImageUpload
}

/** Rate-limits, reads the upload and hands its bytes to [store]; null once a refusal has been sent. */
private suspend fun ApplicationCall.receiveImageOrRespond(
    uploadRateLimiter: RateLimiterPort?,
    renderPage: ImagePageRenderer,
    store: (ByteArray) -> AdminResult<*>,
): AdminResult<*>? {
    val admin = sessions.get<AdminSession>()?.username.orEmpty()
    if (uploadRateLimiter != null && !uploadRateLimiter.isAllowed("branding-upload:$admin")) {
        discardUnreadBody()
        renderPage(HttpStatusCode.TooManyRequests, EnglishStrings.IMAGE_RATE_LIMITED)
        return null
    }
    val refusal =
        when (val upload = receiveImageUpload()) {
            is ImageUpload.Received -> return store(upload.bytes)
            ImageUpload.TooLarge -> {
                discardUnreadBody()
                HttpStatusCode.PayloadTooLarge to EnglishStrings.IMAGE_TOO_LARGE
            }
            ImageUpload.Missing -> HttpStatusCode.UnprocessableEntity to EnglishStrings.IMAGE_MISSING
        }
    renderPage(refusal.first, refusal.second)
    return null
}

// A body refused before it was read (rate limit, declared length) is drained up to a bound, so the
// browser finishes sending and shows the page instead of seeing the connection reset mid-upload.
private suspend fun ApplicationCall.discardUnreadBody() {
    response.headers.append(HttpHeaders.Connection, "close")
    val body = request.receiveChannel()
    if (body.isClosedForRead) return
    body.discard(MAX_DRAINED_BYTES)
    if (!body.isClosedForRead) body.cancel(PayloadTooLargeException(IMAGE_MAX_BYTES))
}

private suspend fun ApplicationCall.respondImageResult(
    result: AdminResult<*>,
    successPath: String,
    renderPage: ImagePageRenderer,
) {
    when (result) {
        is AdminResult.Success -> respondRedirect(successPath)
        is AdminResult.Failure ->
            if (result.error is AdminError.NotFound) {
                respond(HttpStatusCode.NotFound)
            } else {
                renderPage(HttpStatusCode.UnprocessableEntity, result.error.message)
            }
    }
}

/**
 * Reads the `image` file part. `receiveMultipart()` would parse the raw stream before the size-limit
 * plugin can wrap it, leaving only the declared Content-Length checked; receiving the body as a
 * channel goes through the plugin, so the limit set here holds on the bytes actually sent, and the
 * multipart parsing then runs over the bounded copy.
 */
@OptIn(InternalAPI::class)
private suspend fun ApplicationCall.receiveImageUpload(): ImageUpload {
    attributes.put(MaxRequestBodyBytesAttr, IMAGE_MAX_BYTES + MULTIPART_OVERHEAD_BYTES)
    val contentType = request.header(HttpHeaders.ContentType)
    if (contentType == null || !request.contentType().match(ContentType.MultiPart.FormData)) {
        return ImageUpload.Missing
    }
    val body =
        try {
            receiveChannel().toByteArray()
        } catch (e: PayloadTooLargeException) {
            application.log.info("Image upload refused: ${e.message}")
            return ImageUpload.TooLarge
        }
    var image: ByteArray? = null
    try {
        coroutineScope {
            // The whole body is already bounded, so no part limit below it is needed.
            CIOMultipartDataBase(
                coroutineContext,
                ByteReadChannel(body),
                contentType,
                body.size.toLong(),
                body.size + 1L,
            ).forEachPart { part ->
                if (part is PartData.FileItem && part.name == IMAGE_FIELD && image == null) {
                    image = part.provider().toByteArray()
                }
                part.release()
            }
        }
    } catch (e: IOException) {
        application.log.info("Image upload is not readable multipart: ${e.javaClass.simpleName}")
        return ImageUpload.Missing
    } catch (e: ParserException) {
        // Malformed part headers.
        application.log.info("Image upload is not readable multipart: ${e.javaClass.simpleName}")
        return ImageUpload.Missing
    }
    val received = image
    return when {
        received == null || received.isEmpty() -> ImageUpload.Missing
        received.size > IMAGE_MAX_BYTES -> ImageUpload.TooLarge
        else -> ImageUpload.Received(received)
    }
}
