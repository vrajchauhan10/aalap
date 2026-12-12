package com.music.aalap.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A song's musical key, heard from the audio as it plays: how strongly each of the 12 notes
 * sounds (a "chroma"), matched against the classic major and minor key profiles
 * (Krumhansl–Kessler). Used so the next song can be in a key that flows from this one, as DJs
 * mix (see [com.music.aalap.data.recommendation.engine.Harmony]).
 *
 * Light: the audio is thinned to ~11 kHz and read in 4096-sample blocks (one every ~0.4 s), so
 * 40 seconds of a song is about a hundred small FFTs, once per song (songs measured before are
 * skipped). Pure (no Android), tested with generated tones.
 */
class KeyDetector(sampleRate: Int) {
    private val step = maxOf(1, sampleRate / 11_025)
    private val rate = sampleRate.toDouble() / step
    private val buf = DoubleArray(N)
    private var fill = 0
    private var skip = 0
    private val chroma = DoubleArray(12)
    private var blocks = 0

    /** Mono samples (-1..1) at the original rate. */
    fun add(samples: FloatArray, count: Int = samples.size) {
        for (i in 0 until count) {
            if (skip++ % step != 0) continue
            buf[fill++] = samples[i].toDouble()
            if (fill == N) { block(); fill = 0 }
        }
    }

    private fun block() {
        val re = DoubleArray(N) { buf[it] * WINDOW[it] }
        val im = DoubleArray(N)
        fft(re, im)
        // Notes from C2 (65 Hz) to B6 (~2 kHz): where the harmony lives.
        for (k in 1 until N / 2) {
            val hz = k * rate / N
            if (hz < 65.0 || hz > 2_000.0) continue
            val mag = sqrt(re[k] * re[k] + im[k] * im[k])
            val midi = 69 + 12 * ln(hz / 440.0) / ln(2.0)
            val pc = ((floor(midi + 0.5).toLong().toInt() % 12) + 12) % 12
            chroma[pc] += mag
        }
        blocks++
    }

    /**
     * The key as 0..23 (note × 2, + 1 for minor; 0 = C major, 1 = C minor, 18 = A major…), or
     * null when unsure (too little audio, or no key clearly better than its neighbours).
     */
    fun result(): Int? {
        if (blocks < 20) return null
        val total = chroma.sum()
        if (total <= 0) return null
        var best = -1; var bestR = -2.0; var second = -2.0
        for (tonic in 0 until 12) for (minor in 0..1) {
            val r = correlate(chroma, if (minor == 1) MINOR else MAJOR, tonic)
            if (r > bestR) { second = bestR; bestR = r; best = tonic * 2 + minor } else if (r > second) second = r
        }
        // Unclear (spoken word, noise, drones): no key rather than a guess.
        return best.takeIf { bestR > 0.5 && bestR - second > 0.02 }
    }

    companion object {
        private const val N = 4096
        private val WINDOW = DoubleArray(N) { 0.5 - 0.5 * cos(2 * PI * it / (N - 1)) }
        // Krumhansl–Kessler key profiles, from C.
        private val MAJOR = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
        private val MINOR = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)

        /** Pearson correlation of [chroma] with [profile] turned to start on [tonic]. */
        fun correlate(chroma: DoubleArray, profile: DoubleArray, tonic: Int): Double {
            val x = DoubleArray(12) { chroma[it] }
            val y = DoubleArray(12) { profile[((it - tonic) % 12 + 12) % 12] }
            val mx = x.average(); val my = y.average()
            var num = 0.0; var dx = 0.0; var dy = 0.0
            for (i in 0 until 12) { num += (x[i] - mx) * (y[i] - my); dx += (x[i] - mx) * (x[i] - mx); dy += (y[i] - my) * (y[i] - my) }
            return if (dx <= 0 || dy <= 0) 0.0 else num / sqrt(dx * dy)
        }

        /** In-place radix-2 FFT (size a power of two). */
        fun fft(re: DoubleArray, im: DoubleArray) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
            }
            var len = 2
            while (len <= n) {
                val ang = -2 * PI / len
                val wr = cos(ang); val wi = sin(ang)
                var i = 0
                while (i < n) {
                    var cr = 1.0; var ci = 0.0
                    for (k in 0 until len / 2) {
                        val a = i + k; val b = a + len / 2
                        val tr = re[b] * cr - im[b] * ci; val ti = re[b] * ci + im[b] * cr
                        re[b] = re[a] - tr; im[b] = im[a] - ti; re[a] += tr; im[a] += ti
                        val nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr
                    }
                    i += len
                }
                len = len shl 1
            }
        }
    }
}
