package com.music.aalap.data.recommendation

import com.music.aalap.data.recommendation.engine.Feel
import com.music.aalap.data.recommendation.engine.TrainerFeed
import com.music.aalap.data.recommendation.engine.TrainerRules
import com.music.aalap.data.recommendation.engine.Vibe
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TrainingScaleTest {
    private val feed = TrainerFeed("romantic hindi songs", "ROMANTIC", "mood")

    @Test fun eachFeedIsSearchedThreeWays() =
        assertEquals(listOf("romantic hindi songs", "best romantic hindi songs", "top romantic hindi songs hits"), TrainerRules.wordings(feed))

    @Test fun eachRoundReadsNewPlaylists() {
        val found = (1..60).map { "p$it" }
        val seen = (0 until 5).flatMap { TrainerRules.window(found, it, 12) }
        // Five rounds of 12 cover all 60 playlists, none twice.
        assertEquals(60, seen.toSet().size)
        assertEquals(found.take(4), TrainerRules.window(found.take(4), 3, 12))
    }

    @Test fun keepsLearningUntilItKnowsEnough() {
        assertTrue(TrainerRules.growing(11_700, 7 * 3_600_000L, unmetered = true))
        assertFalse(TrainerRules.growing(11_700, 7 * 3_600_000L, unmetered = false))
        assertFalse(TrainerRules.growing(11_700, 2 * 3_600_000L, unmetered = true))
        assertFalse(TrainerRules.growing(TrainerRules.GROW_TARGET, 7 * 3_600_000L, unmetered = true))
    }

    @Test fun aCalmSongOnAGymPlaylistIsNotEnergetic() {
        // Nazar Na Lag Jaaye: on gym and party playlists, measured calm (energy 0.30), romantic neighbours.
        val raw = hashMapOf(Feel.ENERGETIC to 1.6, Feel.PARTY to 1.28, Feel.ROMANTIC to 0.96 + 1.2)
        assertEquals(Feel.ENERGETIC, Vibe.of(hashMapOf(Feel.ENERGETIC to 1.6, Feel.PARTY to 1.28, Feel.ROMANTIC to 0.96)).dominant)
        Vibe.agreeWithSound(raw, 0.30)
        assertEquals(Feel.ROMANTIC, Vibe.of(raw).dominant)
    }

    @Test fun theSoundOnlyActsWhenItClearlyDisagrees() {
        val mid = hashMapOf(Feel.ENERGETIC to 1.0, Feel.SAD to 1.0)
        Vibe.agreeWithSound(mid, 0.55)
        assertEquals(mapOf(Feel.ENERGETIC to 1.0, Feel.SAD to 1.0), mid)
        val loud = hashMapOf(Feel.SAD to 1.0, Feel.PARTY to 0.8)
        Vibe.agreeWithSound(loud, 0.9)
        assertEquals(Feel.PARTY, Vibe.of(loud).dominant)
    }
}
