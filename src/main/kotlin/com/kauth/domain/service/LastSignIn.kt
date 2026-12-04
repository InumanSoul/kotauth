package com.kauth.domain.service

import com.kauth.domain.model.UserId
import com.kauth.domain.port.UserRepository
import org.slf4j.LoggerFactory
import java.time.Instant

private val log = LoggerFactory.getLogger("com.kauth.domain.service.LastSignIn")

/**
 * Records a sign-in that has just issued its session. A timestamp is not worth refusing a sign-in
 * over, so a failed write is logged and the sign-in goes on.
 */
internal fun UserRepository.recordSignIn(
    userId: UserId,
    at: Instant,
) {
    runCatching { recordLogin(userId, at) }
        .onFailure { log.warn("Could not record the last sign-in of user {}", userId.value, it) }
}
