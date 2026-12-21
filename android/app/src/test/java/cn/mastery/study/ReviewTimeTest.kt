package cn.mastery.study

import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReviewTimeTest {
    private val display = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)
        .withZone(ZoneOffset.ofHours(8))

    @Test fun microsecondsAndNumericUtcOffset() {
        assertEquals("2026-12-22 17:38", display.reviewTime("2026-12-22T09:38:10.739708+00:00"))
    }

    @Test fun offsetsAndDayBoundary() {
        for (value in listOf("2026-01-31T18:00:00Z", "2026-01-31T13:00:00-05:00", "2026-02-01T02:00:00+08:00")) {
            assertEquals("2026-02-01 02:00", display.reviewTime(value))
        }
    }

    @Test fun invalidAndMissingAreSafe() {
        for (value in listOf(null, "", "invalid", "2026-01-01T09:38:10")) {
            assertNull(display.reviewTime(value))
        }
    }
}
