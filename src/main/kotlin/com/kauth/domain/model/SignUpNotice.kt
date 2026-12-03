package com.kauth.domain.model

/** Why a sign-up created nothing, as the email to the address it used explains it. */
sealed interface SignUpNotice {
    /** The address already has an account: it can sign in, or ask for a new password. */
    data class ExistingAccount(
        val signInUrl: String,
        val resetUrl: String,
    ) : SignUpNotice

    /** The username was taken: the person can sign up again with another. */
    data class UsernameTaken(
        val registerUrl: String,
    ) : SignUpNotice
}
