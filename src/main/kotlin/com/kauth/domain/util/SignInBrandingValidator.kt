package com.kauth.domain.util

const val LOGIN_TAGLINE_MAX_LENGTH = 200

/**
 * Validates an application's sign-in branding. Returns the first problem found, or null.
 * The colour is inlined into a CSS custom property, so only the hex forms the workspace theme accepts pass.
 */
fun validateSignInBranding(
    loginTagline: String?,
    brandColor: String?,
): String? {
    if (loginTagline != null && loginTagline.length > LOGIN_TAGLINE_MAX_LENGTH) {
        return "Sign-in tagline must be $LOGIN_TAGLINE_MAX_LENGTH characters or fewer."
    }
    if (brandColor != null && !isHexColor(brandColor)) {
        return "Brand colour must be a hex color like \"#1FBCFF\"."
    }
    return null
}
