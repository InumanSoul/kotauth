package com.kauth.domain.model

/** Where an uploaded image is used; determines the size cap and output shape. */
enum class AssetSlot(
    val maxWidth: Int,
    val maxHeight: Int,
    val squareCanvas: Boolean,
    val opaqueAsJpeg: Boolean,
) {
    LOGO(512, 128, false, false),
    FAVICON(64, 64, true, false),
    LOGIN_BACKGROUND(2560, Int.MAX_VALUE, false, true),
    APP_ICON(256, 256, true, false),
}

enum class AssetFormat(
    val contentType: String,
    val extension: String,
) {
    PNG("image/png", "png"),
    JPEG("image/jpeg", "jpg"),
}
