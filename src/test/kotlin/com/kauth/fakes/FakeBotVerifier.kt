package com.kauth.fakes

import com.kauth.domain.model.BotCheckProvider
import com.kauth.domain.port.BotCheckExpectation
import com.kauth.domain.port.BotVerdict
import com.kauth.domain.port.BotVerifierPort

/** [BotVerifierPort] that answers [verdict] and records what it was asked. Never calls a provider. */
class FakeBotVerifier(
    var verdict: BotVerdict = BotVerdict.HUMAN,
    override val provider: BotCheckProvider = BotCheckProvider.TURNSTILE,
) : BotVerifierPort {
    data class Call(
        val secretKey: String,
        val token: String,
        val remoteIp: String?,
        val expected: BotCheckExpectation?,
    )

    private val _calls = mutableListOf<Call>()
    val calls: List<Call> get() = _calls.toList()

    override fun verify(
        secretKey: String,
        token: String,
        remoteIp: String?,
        expected: BotCheckExpectation?,
    ): BotVerdict {
        _calls += Call(secretKey, token, remoteIp, expected)
        return verdict
    }
}
