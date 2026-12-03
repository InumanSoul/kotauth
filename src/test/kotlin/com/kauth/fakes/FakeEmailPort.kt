package com.kauth.fakes

import com.kauth.domain.model.FactorChange
import com.kauth.domain.model.SignUpNotice
import com.kauth.domain.model.Tenant
import com.kauth.domain.port.EmailPort
import java.time.Instant

/**
 * In-memory EmailPort for unit tests.
 * Captures sent emails so tests can assert on delivery.
 * Can be configured to throw to simulate SMTP failures.
 */
class FakeEmailPort : EmailPort {
    data class SentEmail(
        val to: String,
        val toName: String,
        val url: String = "",
        val workspaceName: String,
        val type: String,
        val change: FactorChange? = null,
        val remainingRecoveryCodes: Int? = null,
    )

    private val _sent = mutableListOf<SentEmail>()
    val sent: List<SentEmail> get() = _sent.toList()

    var shouldFail: Boolean = false

    fun clear() {
        _sent.clear()
        _otps.clear()
        shouldFail = false
    }

    override fun sendVerificationEmail(
        to: String,
        toName: String,
        verifyUrl: String,
        workspaceName: String,
        tenant: Tenant,
    ) {
        if (shouldFail) throw RuntimeException("SMTP delivery failed")
        _sent.add(SentEmail(to, toName, verifyUrl, workspaceName, "verification"))
    }

    override fun sendPasswordResetEmail(
        to: String,
        toName: String,
        resetUrl: String,
        workspaceName: String,
        tenant: Tenant,
    ) {
        if (shouldFail) throw RuntimeException("SMTP delivery failed")
        _sent.add(SentEmail(to, toName, resetUrl, workspaceName, "password_reset"))
    }

    override fun sendAccountLockedEmail(
        to: String,
        toName: String,
        resetUrl: String,
        workspaceName: String,
        lockoutDuration: String,
        tenant: Tenant,
    ) {
        if (shouldFail) throw RuntimeException("SMTP delivery failed")
        _sent.add(SentEmail(to, toName, resetUrl, workspaceName, "account_locked"))
    }

    override fun sendSignUpNotice(
        to: String,
        toName: String,
        notice: SignUpNotice,
        workspaceName: String,
        tenant: Tenant,
    ) {
        if (shouldFail) throw RuntimeException("SMTP delivery failed")
        _sent.add(
            when (notice) {
                is SignUpNotice.ExistingAccount ->
                    SentEmail(to, toName, notice.signInUrl, workspaceName, "signup_existing")
                is SignUpNotice.UsernameTaken ->
                    SentEmail(to, toName, notice.registerUrl, workspaceName, "signup_username_taken")
            },
        )
    }

    override fun sendPasswordChangedEmail(
        to: String,
        toName: String,
        workspaceName: String,
        tenant: Tenant,
    ) {
        if (shouldFail) throw RuntimeException("SMTP delivery failed")
        _sent.add(SentEmail(to = to, toName = toName, workspaceName = workspaceName, type = "password_changed"))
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
        if (shouldFail) throw RuntimeException("SMTP delivery failed")
        _sent.add(
            SentEmail(
                to = to,
                toName = toName,
                workspaceName = workspaceName,
                type = "factor_changed",
                change = change,
                remainingRecoveryCodes = remainingRecoveryCodes,
            ),
        )
    }

    override fun sendTestEmail(
        to: String,
        workspaceName: String,
        tenant: Tenant,
    ) {
        if (shouldFail) throw RuntimeException("SMTP delivery failed")
        _sent.add(SentEmail(to = to, toName = to, workspaceName = workspaceName, type = "test"))
    }

    override fun sendInviteEmail(
        to: String,
        toName: String,
        inviteUrl: String,
        workspaceName: String,
        tenant: Tenant,
    ) {
        if (shouldFail) throw RuntimeException("SMTP delivery failed")
        _sent.add(SentEmail(to, toName, inviteUrl, workspaceName, "invite"))
    }

    override fun sendMagicLinkEmail(
        to: String,
        toName: String,
        magicLinkUrl: String,
        workspaceName: String,
        tenant: Tenant,
    ) {
        if (shouldFail) throw RuntimeException("SMTP delivery failed")
        _sent.add(SentEmail(to, toName, magicLinkUrl, workspaceName, "magic_link"))
    }

    private val _otps = mutableListOf<SentOtp>()
    val otps: List<SentOtp> get() = _otps.toList()

    data class SentOtp(
        val to: String,
        val toName: String,
        val code: String,
        val expiresInMinutes: Long,
        val workspaceName: String,
    )

    override fun sendEmailOtpEmail(
        to: String,
        toName: String,
        code: String,
        expiresInMinutes: Long,
        workspaceName: String,
        tenant: Tenant,
    ) {
        if (shouldFail) throw RuntimeException("SMTP delivery failed")
        _sent.add(SentEmail(to, toName, "", workspaceName, "email_otp"))
        _otps.add(SentOtp(to, toName, code, expiresInMinutes, workspaceName))
    }
}
