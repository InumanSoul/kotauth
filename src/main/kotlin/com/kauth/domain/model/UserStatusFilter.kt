package com.kauth.domain.model

/** Narrows a user list by whether the account may sign in. A locked account is still active. */
enum class UserStatusFilter {
    ACTIVE,
    DISABLED,
    ;

    companion object {
        /** Reads a query value such as `active`; anything else is no filter. */
        fun parseOrNull(raw: String?): UserStatusFilter? =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
    }
}
