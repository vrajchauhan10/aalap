package com.music.aalap.playback

import com.music.aalap.di.WatchPace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchPaceTest {
    @Test fun restsInTheMiddleOfASongOnlyWithTheScreenOff() {
        assertEquals(10_000L, WatchPace.waitMs(180_000, 1f, onScreen = false))
        assertEquals(1_000L, WatchPace.waitMs(180_000, 1f, onScreen = true))
    }

    @Test fun nearTheEndItIsAsQuickAsBefore() {
        assertEquals(250L, WatchPace.waitMs(19_000, 1f, onScreen = false))
        assertEquals(250L, WatchPace.waitMs(19_000, 1f, onScreen = true))
        assertEquals(1_000L, WatchPace.waitMs(30_000, 1f, onScreen = false))
        assertEquals(1_000L, WatchPace.waitMs(null, 1f, onScreen = false))
    }

    /** Whatever the speed or the place it starts from, it never sleeps past the moment the next song is needed. */
    @Test fun neverSleepsPastTheNextSongsLookUp() {
        for (speed in listOf(0.5f, 1f, 1.5f, 2f, 3f)) for (start in 46_000L..300_000L step 777L) {
            val left = start - (WatchPace.waitMs(start, speed, onScreen = false) * speed).toLong()
            assertTrue("from $start at $speed× woke with $left left", left >= 30_000L)
        }
    }

    @Test fun farFewerWakeUpsOverASong() {
        var left = 240_000L; var wakes = 0
        while (left > 0) { left -= WatchPace.waitMs(left, 1f, onScreen = false); wakes++ }
        var before = 0; left = 240_000L
        while (left > 0) { left -= if (left < 20_000) 250 else 1_000; before++ }
        println("wake-ups in a 4-minute song, screen off: $before before, $wakes now")
        assertTrue(wakes * 2 < before)
    }
}
