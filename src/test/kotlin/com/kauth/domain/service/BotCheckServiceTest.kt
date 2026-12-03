package com.kauth.domain.service

import com.kauth.domain.model.BotCheckConfig
import com.kauth.domain.port.BotVerdict
import com.kauth.fakes.FakeBotVerifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BotCheckServiceTest {
    private val verifier = FakeBotVerifier()
    private val service = BotCheckService(listOf(verifier))
    private val active = BotCheckConfig(enabled = true, siteKey = "site", secretKey = "secret")

    @Test
    fun `a workspace with the check off passes without asking the provider`() {
        val result = service.check(BotCheckConfig(), token = null, honeypot = null, remoteIp = null)

        assertEquals(BotCheckResult.Passed, result)
        assertTrue(verifier.calls.isEmpty())
    }

    @Test
    fun `an enabled check without both keys stays off`() {
        val result = service.check(active.copy(secretKey = null), token = null, honeypot = null, remoteIp = null)

        assertEquals(BotCheckResult.Passed, result)
        assertTrue(verifier.calls.isEmpty())
    }

    @Test
    fun `a human verdict passes, and the provider gets the secret, token and address`() {
        val result = service.check(active, token = "tok", honeypot = "", remoteIp = "203.0.113.7")

        assertEquals(BotCheckResult.Passed, result)
        assertEquals(listOf(FakeBotVerifier.Call("secret", "tok", "203.0.113.7")), verifier.calls)
    }

    @Test
    fun `a refused token is rejected`() {
        verifier.verdict = BotVerdict.REJECTED

        assertEquals(BotCheckResult.Rejected, service.check(active, "tok", null, null))
    }

    @Test
    fun `a missing token is rejected without asking the provider`() {
        assertEquals(BotCheckResult.Rejected, service.check(active, token = " ", honeypot = null, remoteIp = null))
        assertTrue(verifier.calls.isEmpty())
    }

    @Test
    fun `a filled-in honeypot is rejected without asking the provider`() {
        assertEquals(BotCheckResult.Rejected, service.check(active, "tok", honeypot = "https://spam", remoteIp = null))
        assertTrue(verifier.calls.isEmpty())
    }

    @Test
    fun `an unreachable provider fails closed by default`() {
        verifier.verdict = BotVerdict.UNAVAILABLE

        assertEquals(BotCheckResult.Unavailable, service.check(active, "tok", null, null))
    }

    @Test
    fun `an unreachable provider lets the sign-up through when the workspace fails open`() {
        verifier.verdict = BotVerdict.UNAVAILABLE

        assertEquals(BotCheckResult.Passed, service.check(active.copy(failOpen = true), "tok", null, null))
    }

    @Test
    fun `fail-open never lets a refused token or a honeypot through`() {
        verifier.verdict = BotVerdict.REJECTED
        val open = active.copy(failOpen = true)

        assertEquals(BotCheckResult.Rejected, service.check(open, "tok", null, null))
        assertEquals(BotCheckResult.Rejected, service.check(open, "tok", "bot", null))
    }

    @Test
    fun `no verifier for the provider counts as unavailable`() {
        val bare = BotCheckService(emptyList())

        assertEquals(BotCheckResult.Unavailable, bare.check(active, "tok", null, null))
        assertEquals(BotCheckResult.Passed, bare.check(active.copy(failOpen = true), "tok", null, null))
    }
}
