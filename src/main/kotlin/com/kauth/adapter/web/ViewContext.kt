package com.kauth.adapter.web

import com.kauth.domain.model.Application
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.port.TranslationPort
import com.kauth.domain.util.isHexColor

/**
 * When the current portal page is being viewed under an admin impersonation,
 * this carries the admin's display name so the banner can render
 * "Signed in as {admin}" without re-querying. Null on normal portal sessions.
 */
data class ImpersonationContext(
    val adminUsername: String,
    val targetUsername: String,
)

/**
 * The application whose OAuth sign-in the auth pages are serving. Null outside an OAuth flow,
 * and then the pages carry only the workspace's branding.
 */
data class SignInApp(
    val name: String,
    val iconUrl: String?,
    val loginTagline: String?,
    /** Already checked to be a hex colour, so it is safe to inline into a style attribute. */
    val brandColor: String?,
    /** "to continue to <name>", in the page's language; the badge shows the bare name without it. */
    val continueLabel: String? = null,
) {
    /** Black or white, whichever reads better on [brandColor]. Null when there is no brand colour. */
    val brandForeground: String? get() = brandColor?.let(::readableForeground)

    val initial: String get() = name.trim().firstOrNull()?.uppercase() ?: "?"

    companion object {
        fun of(
            app: Application,
            continueLabel: String? = null,
        ): SignInApp =
            SignInApp(
                name = app.name,
                iconUrl = app.iconUrl,
                loginTagline = app.loginTagline,
                brandColor = app.brandColor?.takeIf(::isHexColor),
                continueLabel = continueLabel,
            )

        private const val LUMINANCE_THRESHOLD = 0.5

        private fun readableForeground(hex: String): String {
            val digits = hex.removePrefix("#")
            val rgb =
                if (digits.length <= 4) {
                    digits.take(3).map { "$it$it".toInt(16) }
                } else {
                    digits.take(6).chunked(2).map { it.toInt(16) }
                }
            val (r, g, b) = rgb.map { it / 255.0 }
            val luminance = 0.299 * r + 0.587 * g + 0.114 * b
            return if (luminance > LUMINANCE_THRESHOLD) "#000000" else "#FFFFFF"
        }
    }
}

data class ViewContext(
    val theme: TenantTheme,
    val workspaceName: String,
    val locale: String,
    val translator: TranslationPort,
    val impersonation: ImpersonationContext? = null,
    /** Set on auth pages while an application's OAuth flow is open. */
    val app: SignInApp? = null,
) {
    fun t(
        key: String,
        vararg args: Any?,
    ): String = translator.t(key, locale, *args)

    /** The application this page's sign-in is for, labelled in the page's language. */
    fun signInApp(app: Application): SignInApp = SignInApp.of(app, t("AUTH_CONTINUE_TO_APP", app.name))

    companion object {
        fun englishOnly(
            theme: TenantTheme,
            workspaceName: String,
            translator: TranslationPort,
        ): ViewContext =
            ViewContext(
                theme = theme,
                workspaceName = workspaceName,
                locale = "en",
                translator = translator,
            )
    }
}
