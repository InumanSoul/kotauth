package com.kauth.domain.service

import com.kauth.domain.model.AuditEventType
import com.kauth.domain.model.MfaEnrollment
import com.kauth.domain.model.MfaMethod
import com.kauth.domain.model.MfaRecoveryCode
import com.kauth.domain.model.Role
import com.kauth.domain.model.RoleId
import com.kauth.domain.model.Tenant
import com.kauth.domain.model.TenantId
import com.kauth.domain.model.User
import com.kauth.domain.model.UserId
import com.kauth.fakes.FakeAuditLogPort
import com.kauth.fakes.FakeMfaRepository
import com.kauth.fakes.FakePasswordHasher
import com.kauth.fakes.FakeTenantRepository
import com.kauth.fakes.FakeUserRepository
import com.kauth.infrastructure.TotpUtil
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Unit tests for [MfaService].
 *
 * Uses [TotpUtil.generateCode] to produce a valid TOTP code at test time —
 * the same 30-second window tolerance that [TotpUtil.verify] applies means
 * these tests are not timing-sensitive under normal conditions.
 */
class MfaServiceTest {
    // -------------------------------------------------------------------------
    // Fakes
    // -------------------------------------------------------------------------

    private val mfaRepo = FakeMfaRepository()
    private val users = FakeUserRepository()
    private val tenants = FakeTenantRepository()
    private val hasher = FakePasswordHasher()
    private val auditLog = FakeAuditLogPort()

    private val svc =
        MfaService(
            mfaRepository = mfaRepo,
            userRepository = users,
            tenantRepository = tenants,
            passwordHasher = hasher,
            auditLog = auditLog,
        )

    // -------------------------------------------------------------------------
    // Fixtures
    // -------------------------------------------------------------------------

    private val testTenant = Tenant(id = TenantId(1), slug = "acme", displayName = "Acme", issuerUrl = null)
    private val testUser =
        User(
            id = UserId(10),
            tenantId = TenantId(1),
            username = "alice",
            email = "alice@example.com",
            fullName = "Alice",
            passwordHash = "hashed:pw",
            enabled = true,
        )

    @BeforeTest
    fun setup() {
        mfaRepo.clear()
        users.clear()
        tenants.clear()
        auditLog.clear()
        tenants.add(testTenant)
        users.add(testUser)
    }

    // =========================================================================
    // beginEnrollment
    // =========================================================================

    @Test
    fun `beginEnrollment can leave the recovery codes for after verification`() {
        val result = svc.beginEnrollment(UserId(10), TenantId(1), "Acme", withRecoveryCodes = false)

        assertTrue((result as MfaResult.Success<EnrollmentResponse>).value.recoveryCodes.isEmpty())
        assertTrue(mfaRepo.findUnusedRecoveryCodes(UserId(10)).isEmpty())
    }

    @Test
    fun `issueRecoveryCodes needs a verified enrollment and replaces any earlier codes`() {
        val begun = svc.beginEnrollment(UserId(10), TenantId(1), "Acme") as MfaResult.Success<EnrollmentResponse>
        assertIs<MfaResult.Failure>(svc.issueRecoveryCodes(UserId(10), TenantId(1)), "Not before verification")

        val secret = begun.value.enrollment.secret
        svc.verifyEnrollment(UserId(10), TotpUtil.generateCode(secret))
        assertIs<MfaResult.Failure>(svc.issueRecoveryCodes(UserId(10), TenantId(2)), "Not in another workspace")
        val issued = svc.issueRecoveryCodes(UserId(10), TenantId(1)) as MfaResult.Success<List<String>>

        val stored = mfaRepo.findUnusedRecoveryCodes(UserId(10))
        assertEquals(MfaService.RECOVERY_CODE_COUNT, stored.size)
        assertTrue(issued.value.all { code -> stored.any { hasher.verify(code, it.codeHash) } })
        assertTrue(begun.value.recoveryCodes.none { code -> stored.any { hasher.verify(code, it.codeHash) } })
    }

    @Test
    fun `verifyEnrollment refuses an enrollment other than the one asked for`() {
        val begun = svc.beginEnrollment(UserId(10), TenantId(1), "Acme") as MfaResult.Success<EnrollmentResponse>
        val enrollment = begun.value.enrollment
        val code = TotpUtil.generateCode(enrollment.secret)

        assertIs<MfaResult.Failure>(svc.verifyEnrollment(UserId(10), code, enrollmentId = enrollment.id!! + 1))
        assertIs<MfaResult.Success<*>>(svc.verifyEnrollment(UserId(10), code, enrollmentId = enrollment.id))
    }

    @Test
    fun `pendingEnrollmentUri is only for the unverified enrollment asked for`() {
        val begun = svc.beginEnrollment(UserId(10), TenantId(1), "Acme") as MfaResult.Success<EnrollmentResponse>
        val id = begun.value.enrollment.id!!

        assertEquals(begun.value.totpUri, svc.pendingEnrollmentUri(UserId(10), TenantId(1), id, "Acme"))
        assertEquals(null, svc.pendingEnrollmentUri(UserId(10), TenantId(1), id + 1, "Acme"))
        assertEquals(null, svc.pendingEnrollmentUri(UserId(10), TenantId(2), id, "Acme"))
        svc.verifyEnrollment(UserId(10), TotpUtil.generateCode(begun.value.enrollment.secret))
        assertEquals(null, svc.pendingEnrollmentUri(UserId(10), TenantId(1), id, "Acme"), "Never once verified")
    }

    @Test
    fun `beginEnrollment returns a TOTP URI and 8 recovery codes on success`() {
        val result = svc.beginEnrollment(userId = UserId(10), tenantId = TenantId(1), issuer = "Acme")

        assertIs<MfaResult.Success<*>>(result)
        val response = (result as MfaResult.Success<EnrollmentResponse>).value
        assertTrue(response.totpUri.startsWith("otpauth://totp/"), "TOTP URI must use otpauth scheme")
        assertEquals(
            MfaService.RECOVERY_CODE_COUNT,
            response.recoveryCodes.size,
            "Must generate exactly ${MfaService.RECOVERY_CODE_COUNT} recovery codes",
        )
        assertTrue(auditLog.hasEvent(AuditEventType.MFA_ENROLLMENT_STARTED))
    }

    @Test
    fun `beginEnrollment recovery codes are 16 hex chars with at least 64-bit entropy`() {
        val result = svc.beginEnrollment(userId = UserId(10), tenantId = TenantId(1), issuer = "Acme")
        val codes = (result as MfaResult.Success<EnrollmentResponse>).value.recoveryCodes

        val hex = Regex("^[0-9a-f]+$")
        codes.forEach { code ->
            assertEquals(MfaService.RECOVERY_CODE_LENGTH, code.length, "Code length must match RECOVERY_CODE_LENGTH")
            assertTrue(code.matches(hex), "Code must be lowercase hex, got: $code")
        }
        assertEquals(codes.size, codes.toSet().size, "Recovery codes must be unique across the batch")
    }

    @Test
    fun `beginEnrollment returns AlreadyEnrolled for user with verified enrollment`() {
        // Seed a verified enrollment directly
        mfaRepo.saveEnrollment(
            MfaEnrollment(
                userId = UserId(10),
                tenantId = TenantId(1),
                method = MfaMethod.TOTP,
                secret = TotpUtil.generateSecret(),
                verified = true,
                verifiedAt = Instant.now(),
            ),
        )

        val result = svc.beginEnrollment(userId = UserId(10), tenantId = TenantId(1), issuer = "Acme")

        assertIs<MfaResult.Failure>(result)
        assertIs<MfaError.AlreadyEnrolled>(result.error)
    }

    @Test
    fun `beginEnrollment replaces unverified enrollment without error`() {
        // First enrollment (unverified)
        svc.beginEnrollment(userId = UserId(10), tenantId = TenantId(1), issuer = "Acme")

        // Second enrollment should succeed — replaces the unverified one
        val result = svc.beginEnrollment(userId = UserId(10), tenantId = TenantId(1), issuer = "Acme")

        assertIs<MfaResult.Success<*>>(result)
    }

    // =========================================================================
    // verifyEnrollment
    // =========================================================================

    @Test
    fun `verifyEnrollment returns NotEnrolled when no enrollment exists`() {
        val result = svc.verifyEnrollment(userId = UserId(10), code = "123456")
        assertIs<MfaResult.Failure>(result)
        assertIs<MfaError.NotEnrolled>(result.error)
    }

    @Test
    fun `verifyEnrollment returns InvalidCode for wrong TOTP code`() {
        svc.beginEnrollment(userId = UserId(10), tenantId = TenantId(1), issuer = "Acme")

        val result = svc.verifyEnrollment(userId = UserId(10), code = "000000")

        assertIs<MfaResult.Failure>(result)
        assertIs<MfaError.InvalidCode>(result.error)
    }

    @Test
    fun `verifyEnrollment marks enrollment as verified on valid code`() {
        val enrollResult = svc.beginEnrollment(userId = UserId(10), tenantId = TenantId(1), issuer = "Acme")
        val secret = (enrollResult as MfaResult.Success<EnrollmentResponse>).value.enrollment.secret
        val validCode = TotpUtil.generateCode(secret)

        val result = svc.verifyEnrollment(userId = UserId(10), code = validCode)

        assertIs<MfaResult.Success<*>>(result)
        val enrollment = mfaRepo.findEnrollmentByUserId(UserId(10))
        assertNotNull(enrollment)
        assertTrue(enrollment.verified, "Enrollment must be marked verified after successful verification")
        assertTrue(auditLog.hasEvent(AuditEventType.MFA_ENROLLMENT_VERIFIED))
    }

    // =========================================================================
    // verifyTotp
    // =========================================================================

    @Test
    fun `verifyTotp returns NotEnrolled when user has no enrollment`() {
        val result = svc.verifyTotp(userId = UserId(10), code = "123456")
        assertIs<MfaResult.Failure>(result)
        assertIs<MfaError.NotEnrolled>(result.error)
    }

    @Test
    fun `verifyTotp returns NotEnrolled for unverified enrollment`() {
        // Unverified enrollment — user hasn't finished setup
        mfaRepo.saveEnrollment(
            MfaEnrollment(
                userId = UserId(10),
                tenantId = TenantId(1),
                method = MfaMethod.TOTP,
                secret = TotpUtil.generateSecret(),
                verified = false,
            ),
        )

        val result = svc.verifyTotp(userId = UserId(10), code = "123456")

        assertIs<MfaResult.Failure>(result)
        assertIs<MfaError.NotEnrolled>(result.error)
    }

    @Test
    fun `verifyTotp returns InvalidCode for wrong TOTP code`() {
        val secret = TotpUtil.generateSecret()
        mfaRepo.saveEnrollment(
            MfaEnrollment(
                userId = UserId(10),
                tenantId = TenantId(1),
                method = MfaMethod.TOTP,
                secret = secret,
                verified = true,
                verifiedAt = Instant.now(),
            ),
        )

        val result = svc.verifyTotp(userId = UserId(10), code = "000000")

        assertIs<MfaResult.Failure>(result)
        assertIs<MfaError.InvalidCode>(result.error)
        assertTrue(auditLog.hasEvent(AuditEventType.MFA_CHALLENGE_FAILED))
    }

    @Test
    fun `verifyTotp succeeds with a valid TOTP code`() {
        val secret = TotpUtil.generateSecret()
        mfaRepo.saveEnrollment(
            MfaEnrollment(
                userId = UserId(10),
                tenantId = TenantId(1),
                method = MfaMethod.TOTP,
                secret = secret,
                verified = true,
                verifiedAt = Instant.now(),
            ),
        )
        val validCode = TotpUtil.generateCode(secret)

        val result = svc.verifyTotp(userId = UserId(10), code = validCode)

        assertIs<MfaResult.Success<*>>(result)
        assertTrue(auditLog.hasEvent(AuditEventType.MFA_CHALLENGE_SUCCESS))
    }

    // =========================================================================
    // verifyRecoveryCode
    // =========================================================================

    @Test
    fun `verifyRecoveryCode returns NoRecoveryCodesLeft when no unused codes exist`() {
        // No codes seeded
        val result = svc.verifyRecoveryCode(userId = UserId(10), code = "ABCD1234")
        assertIs<MfaResult.Failure>(result)
        assertIs<MfaError.NoRecoveryCodesLeft>(result.error)
    }

    @Test
    fun `verifyRecoveryCode returns InvalidCode for wrong code`() {
        // Seed one recovery code
        mfaRepo.replaceRecoveryCodes(
            UserId(10),
            listOf(
                MfaRecoveryCode(userId = UserId(10), tenantId = TenantId(1), codeHash = hasher.hash("CORRECT1")),
            ),
        )

        val result = svc.verifyRecoveryCode(userId = UserId(10), code = "WRONGCOD")

        assertIs<MfaResult.Failure>(result)
        assertIs<MfaError.InvalidCode>(result.error)
    }

    @Test
    fun `verifyRecoveryCode succeeds and consumes the code — second use must fail`() {
        mfaRepo.replaceRecoveryCodes(
            UserId(10),
            listOf(
                MfaRecoveryCode(userId = UserId(10), tenantId = TenantId(1), codeHash = hasher.hash("CORRECT1")),
            ),
        )

        val firstResult = svc.verifyRecoveryCode(userId = UserId(10), code = "CORRECT1")
        assertIs<MfaResult.Success<*>>(firstResult)
        assertTrue(auditLog.hasEvent(AuditEventType.MFA_RECOVERY_CODE_USED))

        // Same code must not work a second time — it's been consumed
        val secondResult = svc.verifyRecoveryCode(userId = UserId(10), code = "CORRECT1")
        assertIs<MfaResult.Failure>(secondResult)
        assertIs<MfaError.NoRecoveryCodesLeft>(secondResult.error)
    }

    // =========================================================================
    // shouldChallengeMfa
    // =========================================================================

    @Test
    fun `shouldChallengeMfa returns false when user has no enrollment`() {
        assertFalse(svc.shouldChallengeMfa(userId = UserId(10)))
    }

    @Test
    fun `shouldChallengeMfa returns false for unverified enrollment`() {
        mfaRepo.saveEnrollment(
            MfaEnrollment(
                userId = UserId(10),
                tenantId = TenantId(1),
                method = MfaMethod.TOTP,
                secret = TotpUtil.generateSecret(),
                verified = false,
            ),
        )
        assertFalse(svc.shouldChallengeMfa(userId = UserId(10)))
    }

    @Test
    fun `shouldChallengeMfa returns true for verified, enabled enrollment`() {
        mfaRepo.saveEnrollment(
            MfaEnrollment(
                userId = UserId(10),
                tenantId = TenantId(1),
                method = MfaMethod.TOTP,
                secret = TotpUtil.generateSecret(),
                verified = true,
                enabled = true,
                verifiedAt = Instant.now(),
            ),
        )
        assertTrue(svc.shouldChallengeMfa(userId = UserId(10)))
    }

    // =========================================================================
    // disableMfa
    // =========================================================================

    @Test
    fun `disableMfa - removes enrollment and recovery codes`() {
        val enrollResult = svc.beginEnrollment(userId = UserId(10), tenantId = TenantId(1), issuer = "Acme")
        val secret = (enrollResult as MfaResult.Success<EnrollmentResponse>).value.enrollment.secret
        val validCode = TotpUtil.generateCode(secret)
        svc.verifyEnrollment(userId = UserId(10), code = validCode)

        assertTrue(svc.shouldChallengeMfa(userId = UserId(10)), "MFA should be active before disable")

        val result = svc.disableMfa(userId = UserId(10), tenantId = TenantId(1))
        assertIs<MfaResult.Success<Unit>>(result)

        assertFalse(svc.shouldChallengeMfa(userId = UserId(10)), "MFA should not challenge after disable")
        val updatedUser = users.findById(UserId(10), TenantId(1))
        assertNotNull(updatedUser)
        assertFalse(updatedUser.mfaEnabled, "User.mfaEnabled should be false after disable")
        assertTrue(auditLog.hasEvent(AuditEventType.MFA_DISABLED))
    }

    @Test
    fun `disableMfa - succeeds even with no existing enrollment`() {
        val result = svc.disableMfa(userId = UserId(10), tenantId = TenantId(1))
        assertIs<MfaResult.Success<Unit>>(result)
        assertTrue(auditLog.hasEvent(AuditEventType.MFA_DISABLED))
    }

    @Test
    fun `disableMfa - clears recovery codes so they cannot be used afterward`() {
        svc.beginEnrollment(userId = UserId(10), tenantId = TenantId(1), issuer = "Acme")
        // Seed a known recovery code
        mfaRepo.replaceRecoveryCodes(
            UserId(10),
            listOf(MfaRecoveryCode(userId = UserId(10), tenantId = TenantId(1), codeHash = hasher.hash("RECOVERY1"))),
        )

        svc.disableMfa(userId = UserId(10), tenantId = TenantId(1))

        val recoveryResult = svc.verifyRecoveryCode(userId = UserId(10), code = "RECOVERY1")
        assertIs<MfaResult.Failure>(recoveryResult)
        assertIs<MfaError.NoRecoveryCodesLeft>(recoveryResult.error)
    }

    // =========================================================================
    // isMfaRequired
    // =========================================================================

    @Test
    fun `isMfaRequired - optional policy returns false`() {
        assertFalse(svc.isMfaRequired(tenantMfaPolicy = "optional"))
    }

    @Test
    fun `isMfaRequired - required policy returns true for any user`() {
        assertTrue(svc.isMfaRequired(tenantMfaPolicy = "required"))
    }

    @Test
    fun `isMfaRequired - required_admins returns true only for users with admin role`() {
        val adminRole = Role(id = RoleId(1), tenantId = TenantId(1), name = "admin")
        val viewerRole = Role(id = RoleId(2), tenantId = TenantId(1), name = "viewer")

        assertTrue(
            svc.isMfaRequired(tenantMfaPolicy = "required_admins", userRoles = listOf(adminRole)),
        )
        assertFalse(
            svc.isMfaRequired(tenantMfaPolicy = "required_admins", userRoles = listOf(viewerRole)),
        )
        assertFalse(
            svc.isMfaRequired(tenantMfaPolicy = "required_admins", userRoles = emptyList()),
        )
    }

    @Test
    fun `isMfaRequired - unknown policy returns false (fail-open)`() {
        assertFalse(svc.isMfaRequired(tenantMfaPolicy = "unknown_policy"))
    }

    // =========================================================================
    // M2: replay protection / M3: lockout
    // =========================================================================

    private fun fixedClockSvc(fixedMillis: Long) =
        MfaService(
            mfaRepository = mfaRepo,
            userRepository = users,
            tenantRepository = tenants,
            passwordHasher = hasher,
            auditLog = auditLog,
            clock = Clock.fixed(Instant.ofEpochMilli(fixedMillis), ZoneOffset.UTC),
        )

    @Test
    fun `verifyTotp rejects a replayed code within the same time step`() {
        val secret = TotpUtil.generateSecret()
        mfaRepo.saveEnrollment(
            MfaEnrollment(
                userId = UserId(10),
                tenantId = TenantId(1),
                method = MfaMethod.TOTP,
                secret = secret,
                verified = true,
                verifiedAt = Instant.now(),
            ),
        )
        val fixed = 1_700_000_000_000L
        val frozenSvc = fixedClockSvc(fixed)
        val code = TotpUtil.generateCode(secret, fixed)

        assertIs<MfaResult.Success<*>>(frozenSvc.verifyTotp(UserId(10), code))
        val replay = frozenSvc.verifyTotp(UserId(10), code)
        assertIs<MfaResult.Failure>(replay)
        assertIs<MfaError.ReplayRejected>(replay.error)
    }

    @Test
    fun `two sign-ins with the same code at the same moment - one succeeds`() {
        val secret = TotpUtil.generateSecret()
        mfaRepo.saveEnrollment(
            MfaEnrollment(
                userId = UserId(10),
                tenantId = TenantId(1),
                secret = secret,
                verified = true,
                verifiedAt = Instant.now(),
            ),
        )
        val fixed = 1_700_000_000_000L
        val frozenSvc = fixedClockSvc(fixed)
        val code = TotpUtil.generateCode(secret, fixed)

        // The second sign-in runs to completion after the first has read the enrollment, before it writes.
        var second: MfaResult<Boolean>? = null
        mfaRepo.afterFindEnrollment = {
            mfaRepo.afterFindEnrollment = {}
            second = frozenSvc.verifyTotp(UserId(10), code)
        }
        val first = frozenSvc.verifyTotp(UserId(10), code)

        assertIs<MfaResult.Success<*>>(second)
        assertIs<MfaResult.Failure>(first)
        assertIs<MfaError.ReplayRejected>(first.error)
        assertEquals(1, auditLog.countOf(AuditEventType.MFA_CHALLENGE_SUCCESS))
        // The loser's failed-attempt write must not hand the step back.
        val third = frozenSvc.verifyTotp(UserId(10), code)
        assertIs<MfaResult.Failure>(third)
        assertIs<MfaError.ReplayRejected>(third.error)
    }

    @Test
    fun `a right code is refused when a lock lands between the sign-in's read and its claim`() {
        val secret = TotpUtil.generateSecret()
        mfaRepo.saveEnrollment(
            MfaEnrollment(
                userId = UserId(10),
                tenantId = TenantId(1),
                secret = secret,
                verified = true,
                verifiedAt = Instant.now(),
            ),
        )
        val fixed = 1_700_000_000_000L
        val frozenSvc = fixedClockSvc(fixed)
        val lockedUntil = Instant.ofEpochMilli(fixed).plusSeconds(900)

        mfaRepo.afterFindEnrollment = {
            mfaRepo.afterFindEnrollment = {}
            val current = mfaRepo.findEnrollmentByUserId(UserId(10))!!
            mfaRepo.updateEnrollment(current.copy(mfaLockedUntil = lockedUntil))
        }
        val result = frozenSvc.verifyTotp(UserId(10), TotpUtil.generateCode(secret, fixed))

        assertIs<MfaResult.Failure>(result)
        assertIs<MfaError.TotpLocked>(result.error)
        val stored = mfaRepo.findEnrollmentByUserId(UserId(10))!!
        assertEquals(lockedUntil, stored.mfaLockedUntil)
        assertEquals(null, stored.lastUsedStep)
        assertFalse(auditLog.hasEvent(AuditEventType.MFA_CHALLENGE_SUCCESS))
    }

    @Test
    fun `an admin disable that lands between a sign-in's read and its write stays disabled`() {
        val secret = TotpUtil.generateSecret()
        mfaRepo.saveEnrollment(
            MfaEnrollment(
                userId = UserId(10),
                tenantId = TenantId(1),
                secret = secret,
                verified = true,
                verifiedAt = Instant.now(),
            ),
        )
        val fixed = 1_700_000_000_000L
        val frozenSvc = fixedClockSvc(fixed)

        mapOf("right code" to TotpUtil.generateCode(secret, fixed), "wrong code" to "000000").forEach { (case, code) ->
            mfaRepo.updateEnrollment(mfaRepo.findEnrollmentByUserId(UserId(10))!!.copy(enabled = true))
            mfaRepo.afterFindEnrollment = {
                mfaRepo.afterFindEnrollment = {}
                mfaRepo.updateEnrollment(mfaRepo.findEnrollmentByUserId(UserId(10))!!.copy(enabled = false))
            }
            frozenSvc.verifyTotp(UserId(10), code)

            assertFalse(mfaRepo.findEnrollmentByUserId(UserId(10))!!.enabled, case)
        }
    }

    @Test
    fun `two enrolment checks with the same code at the same moment - one succeeds`() {
        val secret = TotpUtil.generateSecret()
        mfaRepo.saveEnrollment(MfaEnrollment(userId = UserId(10), tenantId = TenantId(1), secret = secret))
        val fixed = 1_700_000_000_000L
        val frozenSvc = fixedClockSvc(fixed)
        val code = TotpUtil.generateCode(secret, fixed)

        var second: MfaResult<MfaEnrollment>? = null
        mfaRepo.afterFindEnrollment = {
            mfaRepo.afterFindEnrollment = {}
            second = frozenSvc.verifyEnrollment(UserId(10), code)
        }
        val first = frozenSvc.verifyEnrollment(UserId(10), code)

        assertIs<MfaResult.Success<*>>(second)
        assertIs<MfaResult.Failure>(first)
        assertIs<MfaError.ReplayRejected>(first.error)
        assertEquals(1, auditLog.countOf(AuditEventType.MFA_ENROLLMENT_VERIFIED))
        val stored = mfaRepo.findEnrollmentByUserId(UserId(10))!!
        assertTrue(stored.verified)
        assertEquals(fixed / 1000 / 30, stored.lastUsedStep)
        // The code that finished enrolment can't also pass the first sign-in challenge.
        val signIn = frozenSvc.verifyTotp(UserId(10), code)
        assertIs<MfaResult.Failure>(signIn)
        assertIs<MfaError.ReplayRejected>(signIn.error)
    }

    @Test
    fun `verifyTotp persists lastUsedStep on success`() {
        val secret = TotpUtil.generateSecret()
        mfaRepo.saveEnrollment(
            MfaEnrollment(
                userId = UserId(10),
                tenantId = TenantId(1),
                method = MfaMethod.TOTP,
                secret = secret,
                verified = true,
                verifiedAt = Instant.now(),
            ),
        )
        val fixed = 1_700_000_000_000L
        val frozenSvc = fixedClockSvc(fixed)
        frozenSvc.verifyTotp(UserId(10), TotpUtil.generateCode(secret, fixed))

        val expectedStep = fixed / 1000 / 30
        val stored = mfaRepo.findEnrollmentByUserId(UserId(10))
        assertEquals(expectedStep, stored?.lastUsedStep)
    }

    @Test
    fun `verifyTotp locks the enrollment after MAX_FAILED_TOTP_ATTEMPTS bad codes`() {
        val secret = TotpUtil.generateSecret()
        mfaRepo.saveEnrollment(
            MfaEnrollment(
                userId = UserId(10),
                tenantId = TenantId(1),
                method = MfaMethod.TOTP,
                secret = secret,
                verified = true,
                verifiedAt = Instant.now(),
            ),
        )

        repeat(MfaService.MAX_FAILED_TOTP_ATTEMPTS - 1) {
            val r = svc.verifyTotp(UserId(10), "000000")
            assertIs<MfaResult.Failure>(r)
            assertIs<MfaError.InvalidCode>(r.error)
        }

        val locking = svc.verifyTotp(UserId(10), "000000")
        assertIs<MfaResult.Failure>(locking)
        assertIs<MfaError.TotpLocked>(locking.error)
        assertTrue(auditLog.hasEvent(AuditEventType.MFA_TOTP_LOCKOUT))

        val rejectedWhileLocked = svc.verifyTotp(UserId(10), TotpUtil.generateCode(secret))
        assertIs<MfaResult.Failure>(rejectedWhileLocked)
        assertIs<MfaError.TotpLocked>(rejectedWhileLocked.error)
    }

    @Test
    fun `verifyTotp unlocks once mfaLockedUntil is in the past`() {
        val secret = TotpUtil.generateSecret()
        mfaRepo.saveEnrollment(
            MfaEnrollment(
                userId = UserId(10),
                tenantId = TenantId(1),
                method = MfaMethod.TOTP,
                secret = secret,
                verified = true,
                verifiedAt = Instant.now(),
                mfaLockedUntil = Instant.now().minusSeconds(60),
            ),
        )
        val now = System.currentTimeMillis()
        val frozenSvc = fixedClockSvc(now)
        val result = frozenSvc.verifyTotp(UserId(10), TotpUtil.generateCode(secret, now))
        assertIs<MfaResult.Success<*>>(result)
    }

    @Test
    fun `verifyTotp success resets failedMfaAttempts and clears lock`() {
        val secret = TotpUtil.generateSecret()
        mfaRepo.saveEnrollment(
            MfaEnrollment(
                userId = UserId(10),
                tenantId = TenantId(1),
                method = MfaMethod.TOTP,
                secret = secret,
                verified = true,
                verifiedAt = Instant.now(),
                failedMfaAttempts = 2,
            ),
        )
        val fixed = 1_700_000_000_000L
        val frozenSvc = fixedClockSvc(fixed)
        frozenSvc.verifyTotp(UserId(10), TotpUtil.generateCode(secret, fixed))

        val stored = mfaRepo.findEnrollmentByUserId(UserId(10))
        assertEquals(0, stored?.failedMfaAttempts)
        assertEquals(null, stored?.mfaLockedUntil)
    }

    @Test
    fun `verifyTotp rejects a prior-window code resubmitted in the next window`() {
        val secret = TotpUtil.generateSecret()
        mfaRepo.saveEnrollment(
            MfaEnrollment(
                userId = UserId(10),
                tenantId = TenantId(1),
                method = MfaMethod.TOTP,
                secret = secret,
                verified = true,
                verifiedAt = Instant.now(),
            ),
        )
        val firstWindow = 1_700_000_000_000L
        val priorCode = TotpUtil.generateCode(secret, firstWindow)

        assertIs<MfaResult.Success<*>>(fixedClockSvc(firstWindow).verifyTotp(UserId(10), priorCode))

        val laterWindow = firstWindow + 30_000L
        val replay = fixedClockSvc(laterWindow).verifyTotp(UserId(10), priorCode)
        assertIs<MfaResult.Failure>(replay)
        assertIs<MfaError.ReplayRejected>(replay.error)
    }

    @Test
    fun `verifyTotp lockout is scoped per enrollment - one user lockout does not affect another`() {
        val aliceSecret = TotpUtil.generateSecret()
        val bobSecret = TotpUtil.generateSecret()
        users.add(testUser.copy(id = UserId(20), username = "bob", email = "bob@example.com"))
        mfaRepo.saveEnrollment(
            MfaEnrollment(
                userId = UserId(10),
                tenantId = TenantId(1),
                method = MfaMethod.TOTP,
                secret = aliceSecret,
                verified = true,
                verifiedAt = Instant.now(),
            ),
        )
        mfaRepo.saveEnrollment(
            MfaEnrollment(
                userId = UserId(20),
                tenantId = TenantId(1),
                method = MfaMethod.TOTP,
                secret = bobSecret,
                verified = true,
                verifiedAt = Instant.now(),
            ),
        )

        repeat(MfaService.MAX_FAILED_TOTP_ATTEMPTS) {
            svc.verifyTotp(UserId(10), "000000")
        }

        val bob = svc.verifyTotp(UserId(20), TotpUtil.generateCode(bobSecret))
        assertIs<MfaResult.Success<*>>(bob)
    }
}
