package com.kauth.domain.model

import java.time.Instant

/** One uploaded image, stored processed; at most one is current per workspace slot (or per application slot). */
data class Asset(
    val id: Long? = null,
    val tenantId: TenantId,
    val applicationId: ApplicationId?,
    val slot: AssetSlot,
    val format: AssetFormat,
    val sha256: String,
    val bytes: ByteArray,
    val width: Int,
    val height: Int,
    val createdAt: Instant,
) {
    override fun equals(other: Any?): Boolean =
        this === other ||
            (
                other is Asset &&
                    id == other.id &&
                    tenantId == other.tenantId &&
                    applicationId == other.applicationId &&
                    slot == other.slot &&
                    format == other.format &&
                    sha256 == other.sha256 &&
                    bytes.contentEquals(other.bytes) &&
                    width == other.width &&
                    height == other.height &&
                    createdAt == other.createdAt
            )

    override fun hashCode(): Int =
        listOf(id, tenantId, applicationId, slot, format, sha256, bytes.contentHashCode()).hashCode()
}

/** Largest image accepted, whether uploaded or restored from a backup. */
const val IMAGE_MAX_BYTES = 5L * 1024 * 1024

private val ASSET_PATH_PATTERN = Regex("/t/[a-z0-9-]+/assets/[0-9a-f]{64}\\.(png|jpg)")

/** The stored, relative path an asset is served from. */
fun assetPath(
    slug: String,
    asset: Asset,
): String = "/t/$slug/assets/${asset.sha256}.${asset.format.extension}"

/** True only for the exact shape [assetPath] produces. */
fun isAssetPath(url: String): Boolean = ASSET_PATH_PATTERN.matches(url)

const val FOREIGN_ASSET_MESSAGE = "Use an image uploaded to this workspace."
const val OTHER_SLOT_ASSET_MESSAGE = "Upload the image to this slot."
const val EMAIL_LOGO_ASSET_MESSAGE = "Leave this empty to use the uploaded workspace logo."

/** True for an asset path that belongs to a workspace other than [slug]. */
fun isForeignAssetPath(
    url: String?,
    slug: String,
): Boolean = url != null && isAssetPath(url) && !url.startsWith("/t/$slug/assets/")

/**
 * Why [url] can't be stored in a field whose slot currently holds [current], or null when it can: an asset
 * path is accepted only as that slot's own current image, so two fields never share one stored row.
 */
fun assetPathRefusal(
    url: String?,
    slug: String,
    current: Asset?,
): String? =
    when {
        url == null || !isAssetPath(url) -> null
        isForeignAssetPath(url, slug) -> FOREIGN_ASSET_MESSAGE
        current == null || url != assetPath(slug, current) -> OTHER_SLOT_ASSET_MESSAGE
        else -> null
    }

/** Makes an asset path absolute for emails and API responses; null when there is no origin to prefix it with. */
fun absoluteAssetUrl(
    url: String,
    tenant: Tenant,
    instanceBaseUrl: String,
): String? {
    if (!isAssetPath(url)) return url
    val origin = tenant.publicOrigin(instanceBaseUrl)
    return if (origin.isBlank()) null else origin + url
}
