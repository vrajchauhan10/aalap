package com.music.aalap.audio

import com.music.aalap.data.preferences.EQ_REFERENCE_HZ
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The equalizer's filter maths, once, for the iPhone's audio tap (Android uses the system equalizer
 * with the same five bands and presets). Biquad coefficients from Robert Bristow-Johnson's Audio EQ
 * Cookbook, returned as flat arrays [b0, b1, b2, a1, a2] per filter, already divided by a0.
 */
object AalapEq {
    /** Quality of each band: wide enough that neighbouring bands blend into one curve. */
    private const val BAND_Q = 0.9
    /** Bass boost: a low shelf at 100 Hz, up to this many dB at full strength. */
    private const val BASS_MAX_DB = 9.0
    private const val BASS_HZ = 100.0

    /** Peaking filter: [gainDb] at [hz], nothing far from it. */
    fun peaking(hz: Double, gainDb: Double, sampleRate: Double, q: Double = BAND_Q): DoubleArray {
        val a = 10.0.pow(gainDb / 40.0)
        val w = 2.0 * PI * hz.coerceIn(20.0, sampleRate / 2 - 1) / sampleRate
        val alpha = sin(w) / (2.0 * q)
        val a0 = 1.0 + alpha / a
        return doubleArrayOf(
            (1.0 + alpha * a) / a0, (-2.0 * cos(w)) / a0, (1.0 - alpha * a) / a0,
            (-2.0 * cos(w)) / a0, (1.0 - alpha / a) / a0,
        )
    }

    /** Low shelf: [gainDb] below [hz]. */
    fun lowShelf(hz: Double, gainDb: Double, sampleRate: Double): DoubleArray {
        val a = 10.0.pow(gainDb / 40.0)
        val w = 2.0 * PI * hz / sampleRate
        val cosw = cos(w)
        val alpha = sin(w) / 2.0 * sqrt(2.0)   // shelf slope 1
        val t = 2.0 * sqrt(a) * alpha
        val a0 = (a + 1) + (a - 1) * cosw + t
        return doubleArrayOf(
            a * ((a + 1) - (a - 1) * cosw + t) / a0,
            2 * a * ((a - 1) - (a + 1) * cosw) / a0,
            a * ((a + 1) - (a - 1) * cosw - t) / a0,
            -2 * ((a - 1) + (a + 1) * cosw) / a0,
            ((a + 1) + (a - 1) * cosw - t) / a0,
        )
    }

    /**
     * Every filter the current settings need, in order: one peaking filter per band that isn't flat,
     * then the bass shelf. [bassStrength] is Android's 0..1000. Empty when everything is flat (the
     * tap then does nothing at all).
     */
    fun filters(gainsDb: List<Float>, bassStrength: Int, sampleRate: Double): List<DoubleArray> {
        val out = ArrayList<DoubleArray>()
        gainsDb.forEachIndexed { i, g -> if (kotlin.math.abs(g) >= 0.05f) out += peaking(EQ_REFERENCE_HZ[i].toDouble(), g.toDouble(), sampleRate) }
        if (bassStrength > 0) out += lowShelf(BASS_HZ, BASS_MAX_DB * bassStrength.coerceIn(0, 1000) / 1000.0, sampleRate)
        return out
    }

    /** Gain in dB of one filter (cookbook coefficients) at [hz]: used by tests and the EQ screen's curve. */
    fun responseDb(c: DoubleArray, hz: Double, sampleRate: Double): Double {
        val w = 2.0 * PI * hz / sampleRate
        val cw = cos(w); val sw = sin(w); val c2 = cos(2 * w); val s2 = sin(2 * w)
        val nr = c[0] + c[1] * cw + c[2] * c2; val ni = -(c[1] * sw + c[2] * s2)
        val dr = 1.0 + c[3] * cw + c[4] * c2; val di = -(c[3] * sw + c[4] * s2)
        val mag = sqrt((nr * nr + ni * ni) / (dr * dr + di * di))
        return 20.0 * kotlin.math.log10(mag)
    }
}
