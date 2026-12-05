package com.kauth.domain.model

/** An active session with the names an administrator searches and reads it by. */
data class ActiveSessionRow(
    val session: Session,
    val username: String?,
    val email: String?,
    val applicationName: String?,
) {
    /** A case-insensitive substring match on the user's username and email, the application name and the IP address. */
    fun matches(query: String): Boolean =
        listOfNotNull(username, email, applicationName, session.ipAddress)
            .any { it.contains(query, ignoreCase = true) }
}
