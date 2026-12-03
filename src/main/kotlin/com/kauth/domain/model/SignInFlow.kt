package com.kauth.domain.model

/** How the hosted sign-in page asks for credentials. Per workspace, stored on [SecurityConfig]. */
enum class SignInFlow {
    /** The identifier, password and every other method on one page. */
    SINGLE_PAGE,

    /** The identifier alone first, then the workspace's methods for it on a second step. */
    IDENTIFIER_FIRST,
    ;

    companion object {
        /** Parses a stored value, falling back to [SINGLE_PAGE] for anything unrecognised. */
        fun fromStorage(raw: String?): SignInFlow = parseOrNull(raw) ?: SINGLE_PAGE

        /** Parses a submitted value, or null when it names no flow, so the caller can reject it. */
        fun parseOrNull(raw: String?): SignInFlow? =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
    }
}
