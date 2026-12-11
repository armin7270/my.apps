package com.tipstopnetwork.app.engine.auto

/**
 * The Auto country lock could not be satisfied: no engine could exit in
 * [lockCountry]. Thrown instead of silently connecting through another
 * country; the message is bilingual so the failure toast reads correctly
 * in both UI languages.
 */
class AutoCountryLockException(
    val lockCountry: String,
    cause: Throwable? = null,
) : IllegalStateException(
    "هیچ موتوری نتونست از کشور قفل‌شده ($lockCountry) خارج بشه؛ " +
        "قفل کشور رو عوض کن یا برش دار. " +
        "(No engine could exit in locked country $lockCountry)",
    cause,
)
