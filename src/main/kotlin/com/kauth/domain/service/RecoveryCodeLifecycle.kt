package com.kauth.domain.service

import com.kauth.domain.model.MfaRecoveryCode
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.UserId
import com.kauth.domain.port.MfaRepository
import com.kauth.domain.port.PasswordHasher
import com.kauth.domain.port.WebAuthnCredentialRepository
import com.kauth.domain.util.SecureTokens

/** When a user's recovery codes are issued and when they stop working (ADR-34). */
class RecoveryCodeLifecycle(
    private val mfaRepository: MfaRepository,
    private val passwordHasher: PasswordHasher,
    private val passkeys: WebAuthnCredentialRepository? = null,
) {
    /** Replaces the user's codes in [tenantId] with a new set and returns it in plaintext, to show once. */
    fun replace(
        userId: UserId,
        tenantId: TenantId,
    ): List<String> {
        val plaintextCodes =
            (1..MfaService.RECOVERY_CODE_COUNT).map { SecureTokens.randomHex(MfaService.RECOVERY_CODE_BYTES) }
        mfaRepository.replaceRecoveryCodes(
            userId,
            plaintextCodes.map {
                MfaRecoveryCode(userId = userId, tenantId = tenantId, codeHash = passwordHasher.hash(it))
            },
        )
        return plaintextCodes
    }

    /**
     * A replacing set of plaintext codes when the passkey just added is the user's first second
     * factor in [tenantId]: their only passkey and no verified authenticator app. Null otherwise.
     * Called after the passkey is saved, so of two concurrent registrations at most one sees itself
     * alone and issues codes.
     */
    fun forFirstPasskey(
        userId: UserId,
        tenantId: TenantId,
    ): List<String>? {
        val first = !hasAuthenticator(userId, tenantId) && passkeys?.findByUserId(userId, tenantId)?.size == 1
        return if (first) replace(userId, tenantId) else null
    }

    /** Deletes the user's codes once no second factor is left for them to stand in for. */
    fun dropIfUnprotected(
        userId: UserId,
        tenantId: TenantId,
    ) {
        if (!hasAuthenticator(userId, tenantId) && !hasPasskey(userId, tenantId)) {
            mfaRepository.deleteRecoveryCodes(tenantId, userId)
        }
    }

    /** Deletes all of the user's codes in [tenantId], as any passkey removal does, and returns how many were unused. */
    fun drop(
        userId: UserId,
        tenantId: TenantId,
    ): Int {
        val unused = mfaRepository.countUnusedRecoveryCodes(tenantId, userId)
        mfaRepository.deleteRecoveryCodes(tenantId, userId)
        return unused
    }

    fun hasAuthenticator(
        userId: UserId,
        tenantId: TenantId,
    ): Boolean =
        mfaRepository.findEnrollmentByUserId(userId).let {
            it != null && it.verified && it.enabled && it.tenantId == tenantId
        }

    fun hasPasskey(
        userId: UserId,
        tenantId: TenantId,
    ): Boolean = passkeys?.findByUserId(userId, tenantId)?.isNotEmpty() == true
}
