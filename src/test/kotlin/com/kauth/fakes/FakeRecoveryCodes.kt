package com.kauth.fakes

import com.kauth.domain.port.MfaRepository
import com.kauth.domain.port.WebAuthnCredentialRepository
import com.kauth.domain.service.RecoveryCodeLifecycle

/** Recovery codes over in-memory fakes, for fixtures that build a WebAuthnService. */
fun fakeRecoveryCodes(
    mfaRepository: MfaRepository = FakeMfaRepository(),
    passkeys: WebAuthnCredentialRepository? = null,
): RecoveryCodeLifecycle = RecoveryCodeLifecycle(mfaRepository, FakePasswordHasher(), passkeys)
