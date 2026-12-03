package com.kauth.domain.model

/** How the workspace's own forms ask for a person's name. Per workspace, stored on [Tenant]. */
enum class NameFormat {
    /** One "Full name" field; the name parts stay unset. */
    FULL_NAME,

    /** "First name" and "Last name"; both are stored and the full name is built from them. */
    GIVEN_FAMILY,
    ;

    companion object {
        /** Parses a stored value, falling back to [FULL_NAME] for anything unrecognised. */
        fun fromStorage(raw: String?): NameFormat = parseOrNull(raw) ?: FULL_NAME

        /** Parses a submitted value, or null when it names no format, so the caller can reject it. */
        fun parseOrNull(raw: String?): NameFormat? =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
    }
}

/** A person's name as a form gave it, in the shape the workspace's [NameFormat] asks for. */
data class PersonName(
    val fullName: String,
    val givenName: String? = null,
    val familyName: String? = null,
) {
    companion object {
        /** The longest name part the user table holds. */
        const val MAX_PART_LENGTH = 255

        /**
         * Reads what a form submitted under [format]: null when a field it asks for is blank or too long.
         * The full name is built given-first and is never split back into parts.
         */
        fun from(
            format: NameFormat,
            fullName: String?,
            givenName: String?,
            familyName: String?,
        ): PersonName? =
            when (format) {
                NameFormat.FULL_NAME ->
                    fullName?.trim()?.takeIf { it.isNotEmpty() }?.let { PersonName(it) }
                NameFormat.GIVEN_FAMILY -> {
                    val given = givenName?.trim().orEmpty()
                    val family = familyName?.trim().orEmpty()
                    val parts = listOf(given, family)
                    if (parts.any { it.isEmpty() || it.length > MAX_PART_LENGTH }) {
                        null
                    } else {
                        PersonName("$given $family", given, family)
                    }
                }
            }
    }
}
