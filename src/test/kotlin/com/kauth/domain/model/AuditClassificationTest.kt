package com.kauth.domain.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AuditClassificationTest {
    private val adminOnlyTypes =
        setOf(
            AuditEventType.PASSKEY_ADMIN_RESET_ALL,
            AuditEventType.PASSKEY_ADMIN_REVOKED,
            AuditEventType.MFA_ADMIN_RESET,
        )

    @Test
    fun `every event type has an outcome and at least one category`() {
        AuditEventType.entries.filter { it != AuditEventType.UNKNOWN }.forEach { type ->
            assertTrue(type.categories.isNotEmpty(), "$type has no category")
            assertTrue(type.outcome in AuditOutcome.entries, "$type has no outcome")
        }
    }

    @Test
    fun `ADMIN contains exactly the ADMIN_ types plus PASSKEY_ADMIN_ and MFA_ADMIN_RESET`() {
        val expected = AuditEventType.entries.filter { it.name.startsWith("ADMIN_") }.toSet() + adminOnlyTypes

        assertEquals(expected, AuditCategory.ADMIN.eventTypes())
    }

    @Test
    fun `TOKENS contains TOKEN_ and AUTHORIZATION_CODE_ types`() {
        val expected =
            AuditEventType.entries
                .filter { it.name.startsWith("TOKEN_") || it.name.startsWith("AUTHORIZATION_CODE_") }
                .toSet()

        assertEquals(expected, AuditCategory.TOKENS.eventTypes())
    }

    @Test
    fun `SIGN_INS covers the sign-in flows, MFA challenge, session and consent`() {
        val expected =
            setOf(
                AuditEventType.LOGIN_SUCCESS,
                AuditEventType.REGISTER_SUCCESS,
                AuditEventType.EMAIL_OTP_VERIFIED,
                AuditEventType.MAGIC_LINK_CONSUMED,
                AuditEventType.PASSKEY_AUTH_SUCCESS,
                AuditEventType.MFA_CHALLENGE_SUCCESS,
                AuditEventType.SOCIAL_LOGIN_FAILED,
                AuditEventType.SESSION_CREATED,
                AuditEventType.CONSENT_GRANTED,
                AuditEventType.CONSENT_DENIED,
            )

        assertTrue(AuditCategory.SIGN_INS.eventTypes().containsAll(expected))
    }

    @Test
    fun `SIGN_IN_FAILURE matches the list exactly and every member is in FAILURES`() {
        val expected =
            setOf(
                AuditEventType.LOGIN_FAILED,
                AuditEventType.LOGIN_RATE_LIMITED,
                AuditEventType.LOGIN_REJECTED_POLICY,
                AuditEventType.ACCOUNT_LOCKED,
                AuditEventType.MFA_CHALLENGE_FAILED,
                AuditEventType.MFA_TOTP_LOCKOUT,
                AuditEventType.EMAIL_OTP_REJECTED,
                AuditEventType.EMAIL_OTP_LOCKOUT,
                AuditEventType.PASSKEY_AUTH_FAILED,
                AuditEventType.PASSKEY_REPLAY_REJECTED,
                AuditEventType.SOCIAL_LOGIN_FAILED,
            )

        assertEquals(expected, AuditEventSets.SIGN_IN_FAILURE)
        assertTrue(AuditCategory.FAILURES.eventTypes().containsAll(AuditEventSets.SIGN_IN_FAILURE))
    }

    @Test
    fun `SIGN_IN_COMPLETED is a new user session and nothing before it`() {
        assertEquals(setOf(AuditEventType.SESSION_CREATED), AuditEventSets.SIGN_IN_COMPLETED)
        assertEquals(AuditOutcome.SUCCEEDED, AuditEventType.LOGIN_SUCCESS.outcome)
        assertTrue(AuditCategory.SIGN_INS in AuditEventType.LOGIN_SUCCESS.categories)
    }

    @Test
    fun `a denied consent is a failure`() {
        assertEquals(AuditOutcome.FAILED, AuditEventType.CONSENT_DENIED.outcome)
    }

    @Test
    fun `FAILURES is exactly the events whose outcome is FAILED or BLOCKED`() {
        val expected =
            AuditEventType.entries
                .filter { it.outcome == AuditOutcome.FAILED || it.outcome == AuditOutcome.BLOCKED }
                .toSet()

        assertEquals(expected, AuditCategory.FAILURES.eventTypes())
    }

    @Test
    fun `a SENT or REQUESTED event's outcome is SENT`() {
        listOf(
            AuditEventType.EMAIL_OTP_SENT,
            AuditEventType.MAGIC_LINK_REQUESTED,
            AuditEventType.EMAIL_VERIFICATION_SENT,
            AuditEventType.PASSWORD_RESET_REQUESTED,
            AuditEventType.USER_INVITE_SENT,
        ).forEach { assertEquals(AuditOutcome.SENT, it.outcome, "$it") }
    }

    @Test
    fun `rate limits, lockouts and replays are BLOCKED`() {
        listOf(
            AuditEventType.LOGIN_RATE_LIMITED,
            AuditEventType.ACCOUNT_LOCKED,
            AuditEventType.MFA_TOTP_LOCKOUT,
            AuditEventType.EMAIL_OTP_LOCKOUT,
            AuditEventType.PASSKEY_REPLAY_REJECTED,
            AuditEventType.LOGIN_REJECTED_POLICY,
        ).forEach { assertEquals(AuditOutcome.BLOCKED, it.outcome, "$it") }
    }

    @Test
    fun `a failed ADMIN type does not exist, so ADMIN_SMTP_TEST succeeded`() {
        assertEquals(AuditOutcome.SUCCEEDED, AuditEventType.ADMIN_SMTP_TEST.outcome)
    }

    @Test
    fun `events the plan does not place are OTHER`() {
        listOf(
            AuditEventType.USER_PROFILE_UPDATED,
            AuditEventType.IDENTITY_UNLINKED,
            AuditEventType.PASSKEY_ENROLLED,
            AuditEventType.MFA_ENROLLMENT_STARTED,
            AuditEventType.BRANDING_IMAGE_UPLOADED,
            AuditEventType.JIT_USER_PROVISIONED,
        ).forEach { assertEquals(setOf(AuditCategory.OTHER), it.categories, "$it") }
    }

    @Test
    fun `UNKNOWN belongs to no tab, is no sign-in, failure or admin change`() {
        assertEquals(emptySet(), AuditEventType.UNKNOWN.categories)
        assertTrue(AuditEventType.UNKNOWN !in AuditEventSets.SIGN_IN_COMPLETED)
        assertTrue(AuditEventType.UNKNOWN !in AuditEventSets.SIGN_IN_FAILURE)
        AuditCategory.entries.forEach { assertTrue(AuditEventType.UNKNOWN !in it.eventTypes(), "$it") }
    }
}
