package com.kauth.adapter.email

import com.kauth.domain.model.FactorChange
import com.kauth.domain.model.SignUpNotice
import com.kauth.domain.model.Tenant
import com.kauth.domain.port.EmailPort
import com.kauth.domain.port.TranslationPort
import org.slf4j.LoggerFactory
import java.time.Instant
import java.util.Properties
import javax.mail.Authenticator
import javax.mail.Message
import javax.mail.MessagingException
import javax.mail.PasswordAuthentication
import javax.mail.Session
import javax.mail.Transport
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeBodyPart
import javax.mail.internet.MimeMessage
import javax.mail.internet.MimeMultipart

class SmtpEmailAdapter(
    translationPort: TranslationPort,
    // KAUTH_BASE_URL, for links into a workspace that has no public domain of its own.
    instanceBaseUrl: String = "",
) : EmailPort {
    private val log = LoggerFactory.getLogger(SmtpEmailAdapter::class.java)

    internal val templates = EmailTemplates(translationPort, instanceBaseUrl)

    override fun sendVerificationEmail(
        to: String,
        toName: String,
        verifyUrl: String,
        workspaceName: String,
        tenant: Tenant,
    ) {
        val r = templates.renderVerification(toName, verifyUrl, workspaceName, tenant)
        send(to, toName, r.subject, r.html, r.text, tenant)
    }

    override fun sendPasswordResetEmail(
        to: String,
        toName: String,
        resetUrl: String,
        workspaceName: String,
        tenant: Tenant,
    ) {
        val r = templates.renderPasswordReset(toName, resetUrl, workspaceName, tenant)
        send(to, toName, r.subject, r.html, r.text, tenant)
    }

    override fun sendAccountLockedEmail(
        to: String,
        toName: String,
        resetUrl: String,
        workspaceName: String,
        lockoutDuration: String,
        tenant: Tenant,
    ) {
        val r = templates.renderAccountLocked(toName, resetUrl, workspaceName, lockoutDuration, tenant)
        send(to, toName, r.subject, r.html, r.text, tenant)
    }

    override fun sendSignUpNotice(
        to: String,
        toName: String,
        notice: SignUpNotice,
        workspaceName: String,
        tenant: Tenant,
    ) {
        val r = templates.renderSignUpNotice(toName, notice, workspaceName, tenant)
        send(to, toName, r.subject, r.html, r.text, tenant)
    }

    override fun sendPasswordChangedEmail(
        to: String,
        toName: String,
        workspaceName: String,
        tenant: Tenant,
    ) {
        val r = templates.renderPasswordChanged(toName, workspaceName, tenant)
        send(to, toName, r.subject, r.html, r.text, tenant)
    }

    override fun sendFactorChangedEmail(
        to: String,
        toName: String,
        change: FactorChange,
        remainingRecoveryCodes: Int?,
        occurredAt: Instant,
        workspaceName: String,
        tenant: Tenant,
    ) {
        val r = templates.renderFactorChanged(toName, change, remainingRecoveryCodes, occurredAt, workspaceName, tenant)
        send(to, toName, r.subject, r.html, r.text, tenant)
    }

    override fun sendTestEmail(
        to: String,
        workspaceName: String,
        tenant: Tenant,
    ) {
        val r = templates.renderTest(workspaceName, tenant)
        send(to, to, r.subject, r.html, r.text, tenant)
    }

    override fun sendInviteEmail(
        to: String,
        toName: String,
        inviteUrl: String,
        workspaceName: String,
        tenant: Tenant,
    ) {
        val r = templates.renderInvite(toName, inviteUrl, workspaceName, tenant)
        send(to, toName, r.subject, r.html, r.text, tenant)
    }

    override fun sendMagicLinkEmail(
        to: String,
        toName: String,
        magicLinkUrl: String,
        workspaceName: String,
        tenant: Tenant,
    ) {
        val r = templates.renderMagicLink(toName, magicLinkUrl, workspaceName, tenant)
        send(to, toName, r.subject, r.html, r.text, tenant)
    }

    override fun sendEmailOtpEmail(
        to: String,
        toName: String,
        code: String,
        expiresInMinutes: Long,
        workspaceName: String,
        tenant: Tenant,
    ) {
        val r = templates.renderEmailOtp(toName, code, expiresInMinutes, workspaceName, tenant)
        send(to, toName, r.subject, r.html, r.text, tenant)
    }

    private fun workspaceDisplayName(tenant: Tenant) = tenant.emailBranding?.brandName ?: tenant.displayName

    private fun send(
        to: String,
        toName: String,
        subject: String,
        html: String,
        text: String,
        tenant: Tenant,
    ) {
        val host = tenant.smtpHost ?: error("SMTP host not configured")
        val port = tenant.smtpPort
        val useSsl = (port == 465)

        val hasAuth = !tenant.smtpUsername.isNullOrBlank() && !tenant.smtpPassword.isNullOrBlank()

        val props =
            Properties().apply {
                put("mail.smtp.host", host)
                put("mail.smtp.port", port.toString())
                put("mail.smtp.auth", if (hasAuth) "true" else "false")

                when {
                    useSsl -> {
                        put("mail.smtp.ssl.enable", "true")
                        put("mail.smtp.ssl.protocols", "TLSv1.2 TLSv1.3")
                    }
                    tenant.smtpTlsEnabled -> {
                        put("mail.smtp.starttls.enable", "true")
                        put("mail.smtp.starttls.required", "true")
                        put("mail.smtp.ssl.protocols", "TLSv1.2 TLSv1.3")
                    }
                }

                put("mail.smtp.connectiontimeout", "10000")
                put("mail.smtp.timeout", "10000")
                put("mail.smtp.writetimeout", "10000")
            }

        val authenticator: Authenticator? =
            if (hasAuth) {
                object : Authenticator() {
                    override fun getPasswordAuthentication() =
                        PasswordAuthentication(tenant.smtpUsername, tenant.smtpPassword)
                }
            } else {
                null
            }

        log.debug(
            "SMTP send: tenant={} host={}:{} ssl={} starttls={} auth={}",
            tenant.slug,
            host,
            port,
            useSsl,
            tenant.smtpTlsEnabled && !useSsl,
            hasAuth,
        )

        val session = Session.getInstance(props, authenticator)

        val fromAddress =
            InternetAddress(
                tenant.smtpFromAddress ?: error("SMTP from address not configured"),
                tenant.emailBranding?.fromDisplayName
                    ?: tenant.smtpFromName
                    ?: workspaceDisplayName(tenant),
            )

        val message =
            MimeMessage(session).apply {
                setFrom(fromAddress)
                setRecipient(Message.RecipientType.TO, InternetAddress(to, toName))
                setSubject(subject, "UTF-8")

                val htmlPart = MimeBodyPart().apply { setContent(html, "text/html; charset=UTF-8") }
                val textPart = MimeBodyPart().apply { setContent(text, "text/plain; charset=UTF-8") }

                val multipart =
                    MimeMultipart("alternative").apply {
                        addBodyPart(textPart)
                        addBodyPart(htmlPart)
                    }
                setContent(multipart)
            }

        try {
            Transport.send(message)
            log.info("SMTP send OK: tenant={} subject='{}'", tenant.slug, subject)
        } catch (e: Exception) {
            // SMTP replies echo the recipient ("550 <alice@...>: rejected"), so neither the message
            // nor the original exception, which callers log with its stack trace, may leave here.
            val reason = redactAddresses(describeFailure(e))
            log.warn("SMTP send FAILED: tenant={} host={}:{} ssl={} reason={}", tenant.slug, host, port, useSsl, reason)
            throw EmailDeliveryException(reason)
        }
    }
}

/** An SMTP delivery failure whose message carries no email address. It has no cause on purpose. */
class EmailDeliveryException(
    message: String,
) : RuntimeException(message)

private val EMAIL_ADDRESS = Regex("""<?[^\s<>@;,]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}>?""")

// JavaMail puts the server's reply in the nested exception, not the top-level message.
private fun describeFailure(e: Throwable): String =
    generateSequence(e) { (it as? MessagingException)?.nextException ?: it.cause }
        .take(4)
        .joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message.orEmpty().trim()}" }

internal fun redactAddresses(text: String): String = EMAIL_ADDRESS.replace(text, "[redacted]")
