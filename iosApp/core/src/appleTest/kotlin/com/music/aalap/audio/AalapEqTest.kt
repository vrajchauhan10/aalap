package com.music.aalap.audio

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AalapEqTest {
    private val sr = 44_100.0
    private fun near(expected: Double, actual: Double, tol: Double = 0.15) =
        assertTrue(abs(expected - actual) <= tol, "expected $expected got $actual")

    @Test fun peakingBoostsItsCentreAndLeavesFarFrequenciesAlone() {
        val c = AalapEq.peaking(910.0, 6.0, sr)
        near(6.0, AalapEq.responseDb(c, 910.0, sr))
        near(0.0, AalapEq.responseDb(c, 40.0, sr), 0.5)
        near(0.0, AalapEq.responseDb(c, 15_000.0, sr), 0.5)
    }

    @Test fun peakingCutsWithNegativeGain() = near(-4.0, AalapEq.responseDb(AalapEq.peaking(3600.0, -4.0, sr), 3600.0, sr))

    @Test fun lowShelfLiftsBassOnly() {
        val c = AalapEq.lowShelf(100.0, 9.0, sr)
        near(9.0, AalapEq.responseDb(c, 20.0, sr), 0.5)
        near(0.0, AalapEq.responseDb(c, 5_000.0, sr), 0.3)
    }

    @Test fun flatSettingsNeedNoFilters() {
        assertEquals(0, AalapEq.filters(listOf(0f, 0f, 0f, 0f, 0f), 0, sr).size)
        assertEquals(2, AalapEq.filters(listOf(6f, 0f, 0f, 0f, 0f), 500, sr).size)   // one band + the bass shelf
    }

    @Test fun bassPresetRaisesTheLowEndOfTheCombinedCurve() {
        val fs = AalapEq.filters(listOf(6f, 4f, 0f, 0f, 0f), 0, sr)
        val low = fs.sumOf { AalapEq.responseDb(it, 60.0, sr) }; val high = fs.sumOf { AalapEq.responseDb(it, 10_000.0, sr) }
        assertTrue(low > 5.0 && abs(high) < 1.0, "low $low high $high")
    }
}
