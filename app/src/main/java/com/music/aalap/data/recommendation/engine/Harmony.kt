package com.music.aalap.data.recommendation.engine

/**
 * Which keys flow into each other, as DJs mix (the "Camelot wheel"): the same key, one step
 * round the wheel (a fifth up or down), or the relative major/minor sound smooth; far keys
 * clash. Keys are 0..23 as [com.music.aalap.audio.KeyDetector] gives them (note × 2, +1 minor).
 * Pure, unit-tested.
 */
object Harmony {
    /** Camelot number 1..12 for a key; letter A (minor) or B (major). */
    fun camelot(key: Int): Pair<Int, Char> {
        val note = key / 2; val minor = key % 2 == 1
        // Major keys on the wheel: C=8B, G=9B, D=10B … (each fifth up is one step).
        // A minor key sits with its relative major (three semitones up): A minor = 8A.
        val major = if (minor) (note + 3) % 12 else note
        val num = ((major * 7) % 12 + 7) % 12 + 1
        return num to if (minor) 'A' else 'B'
    }

    /**
     * How well [b] follows [a]: 1 same key, 0.85 one step or relative major/minor, 0.5 two steps,
     * 0 otherwise; null when either key is unknown.
     */
    fun flow(a: Int?, b: Int?): Double? {
        if (a == null || b == null || a !in 0..23 || b !in 0..23) return null
        if (a == b) return 1.0
        val (na, la) = camelot(a); val (nb, lb) = camelot(b)
        val d = minOf((na - nb + 12) % 12, (nb - na + 12) % 12)
        return when {
            la == lb && d == 1 -> 0.85
            la != lb && d == 0 -> 0.85
            la == lb && d == 2 -> 0.5
            else -> 0.0
        }
    }

    private val NAMES = listOf("C", "C♯", "D", "E♭", "E", "F", "F♯", "G", "A♭", "A", "B♭", "B")

    /** "A minor", "C major". */
    fun name(key: Int): String = NAMES[key / 2] + if (key % 2 == 1) " minor" else " major"
}
