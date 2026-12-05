package com.kauth.domain.model

/** The console administrator behind an admin action, recorded on its audit event. */
data class AdminActor(
    /** The administrator's user id in the master workspace. */
    val userId: UserId,
    val username: String,
    val ipAddress: String? = null,
    val userAgent: String? = null,
) {
    val auditDetails: Map<String, String>
        get() = mapOf("adminUserId" to userId.value.toString(), "adminUsername" to username)
}
