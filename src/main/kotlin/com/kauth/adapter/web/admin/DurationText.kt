package com.kauth.adapter.web.admin

import com.kauth.adapter.web.EnglishStrings

/** The unit wordings in the order live-text.js reads them: day, hour, minute, second; singular then plural. */
internal val DURATION_UNIT_FORMS: String =
    listOf(
        EnglishStrings.DURATION_DAY,
        EnglishStrings.DURATION_DAYS,
        EnglishStrings.DURATION_HOUR,
        EnglishStrings.DURATION_HOURS,
        EnglishStrings.DURATION_MINUTE,
        EnglishStrings.DURATION_MINUTES,
        EnglishStrings.DURATION_SECOND,
        EnglishStrings.DURATION_SECONDS,
    ).joinToString("|")

/** "= 2 hours", the note beside a lifetime field; empty for a count the browser would not read either. */
internal fun durationNote(seconds: Long?): String =
    if (seconds == null ||
        seconds < 0
    ) {
        ""
    } else {
        EnglishStrings.DURATION_NOTE.replace("{text}", readableDuration(seconds))
    }
