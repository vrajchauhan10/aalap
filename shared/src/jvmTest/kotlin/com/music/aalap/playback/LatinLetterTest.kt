package com.music.aalap.playback

import kotlin.test.Test
import kotlin.test.assertEquals

// PodcastMatch.isLatinLetter stands in for Java's \p{IsLatin} on iOS: check it agrees with
// Java on every letter of the Basic Multilingual Plane (Hindi, Gujarati, Arabic, accents…).
class LatinLetterTest {
    @Test
    fun agreesWithJavaIsLatinForLetters() {
        val java = Regex("\\p{IsLatin}")
        val wrong = (0..0xFFFF).map { it.toChar() }.filter { it.isLetter() && !it.isSurrogate() }
            .filter { PodcastMatch.isLatinLetter(it) != java.matches(it.toString()) }
        assertEquals("", wrong.take(20).joinToString(" ") { "U+%04X".format(it.code) })
    }
}
