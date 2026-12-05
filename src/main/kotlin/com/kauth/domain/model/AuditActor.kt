package com.kauth.domain.model

/** Who performed an action, recorded on its audit event. */
sealed interface AuditActor {
    val ipAddress: String?
    val userAgent: String?
    val auditDetails: Map<String, String>
}

/** A management API key behind an action. */
data class ApiKeyActor(
    val apiKeyId: Int,
    val name: String,
    override val ipAddress: String?,
    override val userAgent: String?,
) : AuditActor {
    override val auditDetails: Map<String, String>
        get() = mapOf("apiKeyId" to apiKeyId.toString(), "apiKeyName" to name)
}

/** Stamps the actor onto the event; the subject [AuditEvent.userId] is untouched. */
fun AuditEvent.by(actor: AuditActor?): AuditEvent =
    if (actor == null) {
        this
    } else {
        copy(
            ipAddress = actor.ipAddress ?: ipAddress,
            userAgent = actor.userAgent ?: userAgent,
            details = actor.auditDetails + details,
        )
    }
