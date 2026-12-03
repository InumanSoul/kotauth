package com.kauth.domain.port

import com.kauth.domain.model.FactorChange
import com.kauth.domain.model.SignUpNotice
import com.kauth.domain.model.Tenant
import java.time.Instant

/**
 * Output port — transactional email delivery.
 *
 * Implemented by `SmtpEmailAdapter` in the adapter layer. Domain services only
 * call this port after confirming [Tenant.isSmtpReady] — the adapter itself
 * does not check.
 *
 * Failures (e.g. SMTP unreachable) are thrown as exceptions and caught by the
 * calling service. Email failures must never block the auth hot path
 * (login/register).
 */
interface EmailPort {
    /**
     * Sends an email verification link to the user's address.
     * [verifyUrl] contains the full URL with the raw token as a query parameter.
     */
    fun sendVerificationEmail(
        to: String,
        toName: String,
        verifyUrl: String,
        workspaceName: String,
        tenant: Tenant,
    )

    /**
     * Sends a password reset link to the user's address.
     * [resetUrl] contains the full URL with the raw token as a query parameter.
     */
    fun sendPasswordResetEmail(
        to: String,
        toName: String,
        resetUrl: String,
        workspaceName: String,
        tenant: Tenant,
    )

    /**
     * Notifies a user that their account has been locked after repeated failed sign-in attempts.
     * Includes a password reset link ([resetUrl]) so the user can regain access immediately.
     * [lockoutDuration] is a human-readable string such as "15 minutes" or "1 hour".
     */
    fun sendAccountLockedEmail(
        to: String,
        toName: String,
        resetUrl: String,
        workspaceName: String,
        lockoutDuration: String,
        tenant: Tenant,
    )

    /**
     * Notifies a user that their password was successfully changed.
     * Contains no action link — intentional to avoid a phishing surface.
     */
    fun sendPasswordChangedEmail(
        to: String,
        toName: String,
        workspaceName: String,
        tenant: Tenant,
    )

    /**
     * Tells a user that one of their sign-in factors changed at [occurredAt]. Like the
     * password-changed email it has no action link, so it can't be used for phishing.
     * [remainingRecoveryCodes] is set for [FactorChange.RECOVERY_CODE_USED].
     */
    fun sendFactorChangedEmail(
        to: String,
        toName: String,
        change: FactorChange,
        remainingRecoveryCodes: Int?,
        occurredAt: Instant,
        workspaceName: String,
        tenant: Tenant,
    )

    fun sendTestEmail(
        to: String,
        workspaceName: String,
        tenant: Tenant,
    )

    /**
     * Sends a welcome/invite email with a link to the accept-invite page.
     * [inviteUrl] contains the full URL with the raw token as a query parameter.
     */
    fun sendInviteEmail(
        to: String,
        toName: String,
        inviteUrl: String,
        workspaceName: String,
        tenant: Tenant,
    )

    /**
     * Sends a passwordless sign-in link. [magicLinkUrl] is the full URL with
     * the raw token as a query parameter; valid for 15 minutes, single-use.
     */
    fun sendMagicLinkEmail(
        to: String,
        toName: String,
        magicLinkUrl: String,
        workspaceName: String,
        tenant: Tenant,
    )

    /** Sends a one-time 6-digit numeric code with no clickable link. */
    fun sendEmailOtpEmail(
        to: String,
        toName: String,
        code: String,
        expiresInMinutes: Long,
        workspaceName: String,
        tenant: Tenant,
    )

    /**
     * Tells [to] that a sign-up with their address went nowhere, without telling the browser that
     * tried: [notice] says why, and none of its links carries a token, so a message a stranger
     * triggers never hands anyone a credential.
     */
    fun sendSignUpNotice(
        to: String,
        toName: String,
        notice: SignUpNotice,
        workspaceName: String,
        tenant: Tenant,
    )
}
