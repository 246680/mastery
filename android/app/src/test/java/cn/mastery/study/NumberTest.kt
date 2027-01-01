package cn.mastery.study

import org.junit.Assert.*
import org.junit.Test

class NumberTest {
    @Test fun validResults() {
        listOf("0", "-.25", "−5", "9.81", "2.5e-3", "+12E9").forEach {
            assertTrue(it, validNumber(it))
        }
    }

    @Test fun invalidResults() {
        listOf("", "NaN", "Infinity", "-", "9.81 m/s", "2e", "1e999", "1/2", "1.2.3").forEach {
            assertFalse(it, validNumber(it))
        }
    }
}
