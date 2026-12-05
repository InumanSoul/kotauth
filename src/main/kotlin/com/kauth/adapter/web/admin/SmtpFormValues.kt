package com.kauth.adapter.web.admin

import com.kauth.domain.model.Tenant

/**
 * What the Email delivery form shows: the stored settings, or what was typed when a save was refused.
 * The SMTP password is write-only and is never part of this.
 */
data class SmtpFormValues(
    val enabled: Boolean,
    val host: String,
    val port: String,
    val tls: Boolean,
    val username: String,
    val fromAddress: String,
    val fromName: String,
) {
    companion object {
        fun from(workspace: Tenant) =
            SmtpFormValues(
                enabled = workspace.smtpEnabled,
                host = workspace.smtpHost ?: "",
                port = workspace.smtpPort.toString(),
                tls = workspace.smtpTlsEnabled,
                username = workspace.smtpUsername ?: "",
                fromAddress = workspace.smtpFromAddress ?: "",
                fromName = workspace.smtpFromName ?: "",
            )
    }
}
