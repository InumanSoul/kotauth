package com.kauth.domain.model

@JvmInline
value class TenantId(
    val value: Int,
)

@JvmInline
value class UserId(
    val value: Int,
)

@JvmInline
value class ApplicationId(
    val value: Int,
)

@JvmInline
value class SessionId(
    val value: Int,
)

@JvmInline
value class RoleId(
    val value: Int,
)

@JvmInline
value class GroupId(
    val value: Int,
)

@JvmInline
value class MfaEnrollmentId(
    val value: Int,
)
