package com.kauth.domain.port

import com.kauth.domain.model.AssetFormat
import com.kauth.domain.model.AssetSlot

/** Port (outbound) — validates, resizes and re-encodes an uploaded image for a slot. Never throws. */
interface ImageProcessor {
    fun process(
        bytes: ByteArray,
        slot: AssetSlot,
    ): ImageProcessResult
}

sealed interface ImageProcessResult {
    data class Processed(
        val bytes: ByteArray,
        val format: AssetFormat,
        val width: Int,
        val height: Int,
    ) : ImageProcessResult

    data class Refused(
        val reason: ImageRefusal,
    ) : ImageProcessResult
}

enum class ImageRefusal { UNSUPPORTED_TYPE, TOO_MANY_PIXELS, UNREADABLE }
