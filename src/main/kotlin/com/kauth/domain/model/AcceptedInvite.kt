package com.kauth.domain.model

/** The outcome of accepting an invite: the activated user and, if the invite named one, the app to return to. */
data class AcceptedInvite(
    val user: User,
    val application: Application?,
)
