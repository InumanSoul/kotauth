package com.kauth.adapter.web.auth

import com.kauth.adapter.web.AppInfo
import com.kauth.adapter.web.JsIntegrity
import com.kauth.adapter.web.ViewContext
import com.kauth.adapter.web.demoBanner
import kotlinx.html.*

fun postMagicLinkPage(
    tenantSlug: String,
    ctx: ViewContext,
): HTML.() -> Unit =
    {
        head {
            title { +ctx.t("POST_MAGIC_LINK_TITLE") }
            meta(charset = "UTF-8")
            meta(name = "viewport", content = "width=device-width, initial-scale=1.0")
            style { unsafe { +ctx.theme.toCssVars() } }
            link(rel = "stylesheet", href = "/static/kotauth-auth.css?v=${AppInfo.assetVersion}")
        }
        body {
            demoBanner()
            authShell(ctx.workspaceName, ctx.theme, ctx.app) {
                div("card") {
                    h1("card-title") { +ctx.t("POST_MAGIC_LINK_TITLE") }
                    p("card-subtitle") { +ctx.t("POST_MAGIC_LINK_INTRO") }

                    div(classes = "alert alert-error") {
                        id = "passkey-error"
                        attributes["hidden"] = "hidden"
                        attributes["role"] = "alert"
                    }

                    button(classes = "btn") {
                        id = "enroll-passkey-btn"
                        type = ButtonType.button
                        +ctx.t("POST_MAGIC_LINK_ENROLL_CTA")
                    }

                    div("footer-link") {
                        id = "passkey-skip"
                        a(href = "/t/$tenantSlug/launcher", classes = "link") {
                            +ctx.t("POST_MAGIC_LINK_SKIP_CTA")
                        }
                    }
                }
                // Filled by the passkey script when the new passkey comes with recovery codes.
                div("card") {
                    id = "passkey-codes-panel"
                    hidden = true
                    p("card-subtitle") { +ctx.t("PASSKEY_RECOVERY_CODES_INTRO") }
                    p("card-subtitle") { +ctx.t("PORTAL_MFA_SAVE_CODES") }
                    ul("mfa-recovery-codes") { attributes["data-codes-list"] = "" }
                    button(type = ButtonType.button, classes = "btn btn--ghost mfa-copy-codes") {
                        attributes["data-copy-codes"] = ""
                        attributes["data-copied-label"] = ctx.t("MFA_ENROLL_COPIED")
                        +ctx.t("MFA_ENROLL_COPY_CODES")
                    }
                    a(href = "/t/$tenantSlug/launcher", classes = "btn") { +ctx.t("MFA_ENROLL_CONTINUE") }
                }
            }

            script(src = "/static/js/kotauth-passkeys.min.js?v=${AppInfo.assetVersion}") {
                attributes["defer"] = "true"
                JsIntegrity.passkeys?.let { attributes["integrity"] = it }
                attributes["crossorigin"] = "anonymous"
                attributes["data-passkey-base"] = "/t/$tenantSlug/passkeys"
                attributes["data-passkey-mode"] = "enroll"
                attributes["data-passkey-redirect"] = "/t/$tenantSlug/launcher"
                attributes["data-passkey-default-name"] = ctx.t("POST_MAGIC_LINK_PASSKEY_DEFAULT_NAME")
                attributes["data-passkey-error-generic"] = ctx.t("PASSKEY_ERROR_GENERIC")
                attributes["data-passkey-error-cancelled"] = ctx.t("PASSKEY_ERROR_CANCELLED")
                attributes["data-passkey-error-verification"] = ctx.t("PASSKEY_ERROR_VERIFICATION")
                attributes["data-passkey-error-already-enrolled"] = ctx.t("PASSKEY_ERROR_ALREADY_ENROLLED")
                attributes["data-passkey-error-unsupported"] = ctx.t("PASSKEY_ERROR_UNSUPPORTED")
            }
        }
    }
