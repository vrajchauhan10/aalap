package com.music.aalap.data.recommendation

import com.music.aalap.data.recommendation.engine.ContextNow
import com.music.aalap.data.recommendation.engine.Harmony
import com.music.aalap.data.recommendation.engine.MusicModel
import com.music.aalap.data.recommendation.engine.RecoDb
import com.music.aalap.data.recommendation.engine.SongVec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class MusicModelTest {
    @Test fun camelotWheel() {
        assertEquals(8 to 'B', Harmony.camelot(0))       // C major = 8B
        assertEquals(9 to 'B', Harmony.camelot(14))      // G major = 9B
        assertEquals(8 to 'A', Harmony.camelot(19))      // A minor = 8A
        assertEquals(1.0, Harmony.flow(0, 0)!!, 0.0)
        assertEquals(0.85, Harmony.flow(0, 14)!!, 0.0)   // C → G, one step
        assertEquals(0.85, Harmony.flow(0, 19)!!, 0.0)   // C → A minor, relative
        assertEquals(0.0, Harmony.flow(0, 12)!!, 0.0)    // C → F♯, far
        assertNull(Harmony.flow(null, 3))
        assertEquals("A minor", Harmony.name(19))
    }

    /** Two styles that never share a playlist, plus night sessions of style B. */
    private fun corpus(): List<List<String>> {
        val r = Random(1)
        val a = (1..30).map { "rap$it" }; val b = (1..30).map { "bhajan$it" }
        val playlists = (1..120).map { i -> (if (i % 2 == 0) a else b).shuffled(r).take(12) }
        val nights = (1..40).map { listOf("ctx:night") + b.shuffled(r).take(6) }
        return playlists + nights
    }

    @Test fun songsThatShareListsLandTogether() {
        val m = SongVec.train(corpus())
        val sameRap = SongVec.cos(m["rap1"], m["rap2"]); val cross = SongVec.cos(m["rap1"], m["bhajan1"])
        assertTrue("rap-rap $sameRap vs rap-bhajan $cross", sameRap > cross + 0.3)
        // Nearest songs to a rap song are rap songs.
        val near = SongVec.nearest(m["rap3"]!!, m, 8, setOf("rap3"))
        assertTrue(near.joinToString(), near.all { it.first.startsWith("rap") })
    }

    @Test fun contextIsLearnedToo() {
        val m = SongVec.train(corpus())
        val night = m["ctx:night"]!!
        assertTrue(SongVec.cos(night, m["bhajan5"]) > SongVec.cos(night, m["rap5"]))
        // Context words never come back as songs.
        assertTrue(SongVec.nearest(m["bhajan5"]!!, m, 20).none { it.first.startsWith("ctx:") })
    }

    @Test fun skipsSteerAway() {
        val m = SongVec.train(corpus())
        // Finished a bhajan, skipped two rap songs: the session leans to bhajans.
        val s = SongVec.steer(listOf(m["bhajan2"]!!), listOf(m["rap2"]!!, m["rap4"]!!))!!
        assertTrue(SongVec.cos(s, m["bhajan9"]) > SongVec.cos(s, m["rap9"]))
        assertNull(SongVec.steer(emptyList(), emptyList()))
    }

    @Test fun vectorsSurviveStorage() {
        val v = floatArrayOf(0.1f, -0.5f, 0.25f)
        assertTrue(SongVec.fromBytes(SongVec.toBytes(v)).contentEquals(v))
    }

    @Test fun contextWords() {
        assertEquals(listOf("ctx:night", "ctx:weekend", "ctx:bt"), ContextNow.tokens(22, true, "bt"))
        assertEquals(listOf("ctx:morning", "ctx:weekday"), ContextNow.tokens(10, false, null))
        assertEquals("ctx:late", ContextNow.tokens(3, false, null).first())
    }

    @Test fun listeningSplitsIntoSessionsWithTheirContext() {
        val m = 60_000L
        val plays = listOf(
            RecoDb.Play(1, "a", 0, false, 0), RecoDb.Play(2, "b", 3 * m, false, 0), RecoDb.Play(3, "x", 6 * m, true, 0),
            RecoDb.Play(4, "c", 9 * m, false, 0),
            // An hour later: a new session.
            RecoDb.Play(5, "d", 70 * m, false, 0), RecoDb.Play(6, "e", 74 * m, false, 0),
        ).reversed() // newest first, as stored
        val s = MusicModel.sessions(plays, mapOf(0L to "ctx:night ctx:bt", 70 * m to "ctx:morning"))
        assertEquals(listOf(listOf("ctx:night", "ctx:bt", "a", "b", "c"), listOf("ctx:morning", "d", "e")), s) // the skip left out
    }
}
