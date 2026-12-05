package com.kauth.domain.model

/** The console administrator behind an admin action, recorded on its audit event. */
data class AdminActor(
    /** The administrator's user id in the master workspace. */
    val userId: UserId,
    val username: String,
    override val ipAddress: String? = null,
    override val userAgent: String? = null,
) : AuditActor {
    override val auditDetails: Map<String, String>
        get() = mapOf("adminUserId" to userId.value.toString(), "adminUsername" to username)
}
