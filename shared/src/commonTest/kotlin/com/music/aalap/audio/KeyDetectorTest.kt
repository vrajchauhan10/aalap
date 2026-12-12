package com.music.aalap.audio

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.Test
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

class KeyDetectorTest {
    private val rate = 22_050

    /** Chords (MIDI notes), each for [secs] seconds, as summed sine tones. */
    private fun play(chords: List<List<Int>>, secs: Double): FloatArray {
        val per = (rate * secs).toInt()
        val out = FloatArray(per * chords.size)
        chords.forEachIndexed { c, notes ->
            for (i in 0 until per) {
                var x = 0.0
                for (m in notes) x += sin(2 * PI * 440.0 * 2.0.pow((m - 69) / 12.0) * i / rate)
                out[c * per + i] = (x / notes.size * 0.5).toFloat()
            }
        }
        return out
    }

    @Test fun hearsCMajor() {
        // C, F, G, C (I IV V I), twice.
        val prog = listOf(listOf(60, 64, 67), listOf(65, 69, 72), listOf(67, 71, 74), listOf(60, 64, 67))
        val k = KeyDetector(rate); val audio = play(prog + prog, 2.5); k.add(audio)
        assertEquals(0, k.result()) // C major
    }

    @Test fun hearsAMinor() {
        // Am, Dm, E, Am.
        val prog = listOf(listOf(57, 60, 64), listOf(62, 65, 69), listOf(64, 68, 71), listOf(57, 60, 64))
        val k = KeyDetector(rate); k.add(play(prog + prog, 2.5))
        assertEquals(9 * 2 + 1, k.result()) // A minor
    }

    @Test fun tooShortIsUnknown() {
        val k = KeyDetector(rate); k.add(play(listOf(listOf(60, 64, 67)), 1.0))
        assertNull(k.result())
    }
}
