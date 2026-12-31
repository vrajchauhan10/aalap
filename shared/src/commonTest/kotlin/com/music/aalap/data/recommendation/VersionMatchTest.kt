package com.music.aalap.data.recommendation

import com.music.aalap.data.recommendation.engine.Candidate
import com.music.aalap.data.recommendation.engine.SongMatcher
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Asking for Kesariya played "Kesariya - Dance Mix": same artist, same 4:28, counted as one song. */
class VersionMatchTest {
    private val original = Candidate(title = "Kesariya (From \"Brahmastra\")", artists = "Pritam, Arijit Singh, Amitabh Bhattacharya", durationSec = 268)
    private val danceMix = Candidate(title = "Kesariya - Dance Mix", artists = "Pritam, Shashwat Singh, Antara Mitra", durationSec = 268)

    @Test fun aVersionIsNotTheOriginal() {
        assertFalse(SongMatcher.sameSong(danceMix, original))
        assertFalse(SongMatcher.sameSong(original.copy(title = "Kesariya (Lofi Remix)"), original))
    }

    @Test fun theSameVersionStillMatches() {
        assertTrue(SongMatcher.sameSong(original.copy(title = "Kesariya"), original))
        assertTrue(SongMatcher.sameSong(danceMix.copy(title = "Kesariya (Dance Mix)"), danceMix))
    }

    @Test fun versionsHaveKeysOfTheirOwnAndOriginalsKeepTheirs() {
        assertNotEquals(SongMatcher.canonicalKey(original), SongMatcher.canonicalKey(danceMix))
        assertEquals("key:kesariya|pritam", SongMatcher.canonicalKey(original))
    }
}
