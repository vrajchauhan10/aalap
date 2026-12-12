package com.music.aalap.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExtrasTest {
    @Test
    fun parsesLrc() {
        val l = Lrclib.parseLrc("[ar: x]\n[00:12.34] Tum hi ho\n[01:02.5]Ab tum hi ho\n[02:03] \nplain")
        assertEquals(listOf(12_340L, 62_500L, 123_000L), l.map { it.startMs })
        assertEquals("Tum hi ho", l[0].text)
    }

    @Test
    fun cleansTitlesForLrclib() {
        assertEquals("Song", Lrclib.cleanTitle("Song - 2011 Remaster"))
        assertEquals("Song", Lrclib.cleanTitle("Song (feat. X)"))
    }

    @Test
    fun comparesVersions() {
        assertTrue(AalapCore.isNewer("9.10.0", "9.9.2"))
        assertFalse(AalapCore.isNewer("9.9.0", "9.9.0"))
        assertFalse(AalapCore.isNewer("1.0", "1.0.1"))
    }
}
