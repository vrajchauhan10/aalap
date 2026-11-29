package com.music.aalap.data.preferences

import com.music.aalap.data.recommendation.engine.Feel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WrappedStatsTest {
    @Test fun moodsBecomeRasas() {
        val r = WrappedStats.rasas(mapOf(Feel.ROMANTIC to 4.0, Feel.SAD to 2.0, Feel.PARTY to 1.0, Feel.HAPPY to 1.0))
        assertEquals(WrappedStats.Rasa.SHRINGAR, r.first().first)
        assertEquals(0.5, r.first().second, 1e-9)
        // Party and happy are both joy.
        assertEquals(0.25, r.first { it.first == WrappedStats.Rasa.HASYA }.second, 1e-9)
        assertTrue(WrappedStats.rasas(emptyMap()).isEmpty())
    }

    @Test fun hoursReadLikeAClock() {
        assertEquals("12 am", WrappedStats.hourLabel(0))
        assertEquals("6 am", WrappedStats.hourLabel(6))
        assertEquals("12 pm", WrappedStats.hourLabel(12))
        assertEquals("11 pm", WrappedStats.hourLabel(23))
    }

    @Test fun peakAndListenerFromHours() {
        val h = IntArray(24).also { it[23] = 5; it[22] = 3; it[9] = 2 }
        assertEquals(23, WrappedStats.peakHour(h))
        assertEquals("Raat ka raahi", WrappedStats.listener(h).first)
        assertNull(WrappedStats.peakHour(IntArray(24)))
        assertEquals("Subah ka saathi", WrappedStats.listener(IntArray(24).also { it[8] = 4 }).first)
    }
}

class YearEndWrappedTest {
    private fun d(y: Int, m: Int, day: Int) = java.time.LocalDate.of(y, m, day)

    @org.junit.Test fun opensInTheLastWeekOfTheYearOnce() {
        assertNull(WrappedStats.yearEndDue(d(2026, 12, 23), 0))
        assertEquals(2026, WrappedStats.yearEndDue(d(2026, 12, 24), 0))
        assertEquals(2026, WrappedStats.yearEndDue(d(2026, 12, 31), 2025))
        assertNull(WrappedStats.yearEndDue(d(2026, 12, 28), 2026)) // already shown
        // Missed it in December: the first week of January still opens last year's.
        assertEquals(2026, WrappedStats.yearEndDue(d(2027, 1, 3), 2025))
        assertNull(WrappedStats.yearEndDue(d(2027, 1, 3), 2026))
        assertNull(WrappedStats.yearEndDue(d(2027, 1, 8), 0))
        assertNull(WrappedStats.yearEndDue(d(2026, 6, 1), 0))
    }

    @org.junit.Test fun aYearPeriodCoversTheYear() {
        val y = ListeningPeriod.year(2026)
        assertTrue(d(2026, 1, 1) in y && d(2026, 12, 31) in y)
        assertTrue(d(2027, 1, 1) !in y)
        assertEquals(2025, y.previous().from.year)
        assertEquals("year", y.unit)
        assertEquals("week", ListeningPeriod.week(d(2026, 11, 29)).unit)
    }
}
