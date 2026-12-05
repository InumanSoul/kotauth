package com.kauth.domain.model

/** The second factors a user can answer a sign-in's MFA step with (ADR-34). */
enum class SecondFactor(
    val acceptsCode: Boolean,
    val acceptsPasskey: Boolean,
) {
    AUTHENTICATOR(acceptsCode = true, acceptsPasskey = false),
    PASSKEY(acceptsCode = false, acceptsPasskey = true),
    BOTH(acceptsCode = true, acceptsPasskey = true),
    NONE(acceptsCode = false, acceptsPasskey = false),
    ;

    val isEnrolled: Boolean get() = acceptsCode || acceptsPasskey

    /** This factor where a passkey cannot be asked for, such as the headless email-code API. */
    fun withoutPasskey(): SecondFactor = of(code = acceptsCode, passkey = false)

    companion object {
        fun of(
            code: Boolean,
            passkey: Boolean,
        ): SecondFactor =
            when {
                code && passkey -> BOTH
                code -> AUTHENTICATOR
                passkey -> PASSKEY
                else -> NONE
            }
    }
}
