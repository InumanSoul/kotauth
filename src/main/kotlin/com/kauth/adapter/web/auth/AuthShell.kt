package com.kauth.adapter.web.auth

import com.kauth.adapter.web.SignInApp
import com.kauth.domain.model.LoginLayout
import com.kauth.domain.model.TenantTheme
import com.kauth.domain.util.isImageUrl
import kotlinx.html.BODY
import kotlinx.html.FlowContent
import kotlinx.html.HTMLTag
import kotlinx.html.aside
import kotlinx.html.div
import kotlinx.html.img
import kotlinx.html.main
import kotlinx.html.p
import kotlinx.html.span

/**
 * Renders the shared shell that wraps every auth page.
 *
 * `CENTERED` (default): single-column card centered on the page. The brand
 * block sits at the top, above the card content.
 *
 * `SPLIT`: two-column with a branded left panel (background image or solid
 * accent color, with tagline) and the card on the right. Collapses to a
 * single column on viewports narrower than ~640px (see shell.css).
 *
 * The shell renders <div class="shell"> [+ modifier + data-layout attr] and
 * hosts a brand block (logo or workspace name) before the passed content.
 * Pass the card content as the trailing lambda.
 *
 * @param app         The application whose OAuth flow is open, if any. Its name
 *                     and icon join the brand block; on the SPLIT layout its
 *                     tagline and brand colour take over the left panel. Null
 *                     renders the workspace's branding only.
 * @param brandExtra  Optional additional markup rendered inside the brand
 *                     block, after the logo/workspace-name — e.g. the MFA
 *                     challenge page's tagline line. Defaults to nothing.
 */
internal fun BODY.authShell(
    workspaceName: String,
    theme: TenantTheme,
    app: SignInApp? = null,
    brandExtra: FlowContent.() -> Unit = {},
    content: FlowContent.() -> Unit,
) {
    val shellClasses = if (theme.loginLayout == LoginLayout.SPLIT) "shell shell--split" else "shell"
    div(shellClasses) {
        attributes["data-layout"] = theme.loginLayout.name.lowercase()
        appBrandVars(app)
        if (theme.loginLayout == LoginLayout.SPLIT) {
            val bgStyle = theme.loginBackgroundUrl?.let { "background-image:url('${sanitizeCssUrl(it)}')" } ?: ""
            val panelClasses = if (app?.brandColor != null) "shell__panel shell__panel--app" else "shell__panel"
            aside(classes = panelClasses) {
                if (bgStyle.isNotEmpty()) attributes["style"] = bgStyle
                div("shell__panel-inner") {
                    p("shell__tagline") { +(app?.loginTagline ?: theme.loginTagline ?: workspaceName) }
                }
            }
            main(classes = "shell__form") {
                brandBlock(theme, workspaceName, brandExtra, app)
                content()
            }
        } else {
            brandBlock(theme, workspaceName, brandExtra, app)
            content()
        }
    }
}

/**
 * Exposes the application's brand colour to the CSS as `--app-brand` / `--app-brand-fg`.
 * The workspace accent stays in charge of buttons and links; only the SPLIT panel and the
 * application icon read these.
 */
internal fun HTMLTag.appBrandVars(app: SignInApp?) {
    val color = app?.brandColor ?: return
    attributes["style"] = "--app-brand:$color;--app-brand-fg:${app.brandForeground}"
}

// kotlinx.html attribute escaping doesn't encode single quotes, but the CSS url('...')
// literal here is single-quoted — encode characters that could break out of it or the style attribute.
private fun sanitizeCssUrl(url: String): String =
    url
        .replace("\\", "%5C")
        .replace("'", "%27")
        .replace("\n", "%0A")
        .replace("\r", "%0D")

internal fun FlowContent.brandBlock(
    theme: TenantTheme,
    workspaceName: String,
    extra: FlowContent.() -> Unit = {},
    app: SignInApp? = null,
) {
    div("brand") {
        if (theme.logoUrl != null) {
            img(src = theme.logoUrl, classes = "brand-logo", alt = workspaceName) {
                width = "180"
                height = "48"
            }
        } else {
            div("brand-name") { +workspaceName }
        }
        if (app != null && theme.showSignInApp) appBadge(app)
        extra()
    }
}

/** The application's icon (or its first letter) and name, under the workspace's logo. */
internal fun FlowContent.appBadge(app: SignInApp) {
    div("brand-app") {
        val iconUrl = app.iconUrl?.takeIf(::isImageUrl)
        if (iconUrl != null) {
            img(src = iconUrl, classes = "brand-app__icon", alt = "") {
                width = "28"
                height = "28"
            }
        } else {
            span("brand-app__icon brand-app__icon--letter") {
                attributes["aria-hidden"] = "true"
                +app.initial
            }
        }
        span("brand-app__name") { +(app.continueLabel ?: app.name) }
    }
}
