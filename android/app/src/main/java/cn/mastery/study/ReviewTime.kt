package cn.mastery.study

import java.time.DateTimeException
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

// Older Android versions accept Z but reject numeric offsets in Instant.parse.
internal fun DateTimeFormatter.reviewTime(value: String?): String? {
    if (value.isNullOrBlank()) return null
    return try {
        format(OffsetDateTime.parse(value).toInstant())
    } catch (_: DateTimeException) {
        null
    }
}
