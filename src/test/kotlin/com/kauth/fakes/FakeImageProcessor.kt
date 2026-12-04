package com.kauth.fakes

import com.kauth.domain.model.AssetFormat
import com.kauth.domain.model.AssetSlot
import com.kauth.domain.port.ImageProcessResult
import com.kauth.domain.port.ImageProcessor
import com.kauth.domain.port.ImageRefusal

/** Returns the input bytes, passed through [transform], as a processed PNG, or [refusal] when one is set. */
class FakeImageProcessor : ImageProcessor {
    var refusal: ImageRefusal? = null
    var format: AssetFormat = AssetFormat.PNG
    var transform: (ByteArray) -> ByteArray = { it }

    override fun process(
        bytes: ByteArray,
        slot: AssetSlot,
    ): ImageProcessResult =
        refusal?.let { ImageProcessResult.Refused(it) }
            ?: ImageProcessResult.Processed(transform(bytes), format, width = 10, height = 10)
}
