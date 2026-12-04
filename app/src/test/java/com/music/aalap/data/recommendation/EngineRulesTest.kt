package com.music.aalap.data.recommendation

import com.music.aalap.data.api.Discover
import com.music.aalap.data.api.Mood
import com.music.aalap.data.preferences.RecoPrefs
import com.music.aalap.data.recommendation.engine.Anchor
import com.music.aalap.data.recommendation.engine.Candidate
import com.music.aalap.data.recommendation.engine.Features
import com.music.aalap.data.recommendation.engine.Feel
import com.music.aalap.data.recommendation.engine.QueuePicker
import com.music.aalap.data.recommendation.engine.RecoDb
import com.music.aalap.data.recommendation.engine.Song
import com.music.aalap.data.recommendation.engine.Steer
import com.music.aalap.data.recommendation.engine.Trainer
import com.music.aalap.data.recommendation.engine.Vibe
import com.music.aalap.data.recommendation.engine.VibeStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineRulesTest {
    private fun v(energy: Double?, bpm: Double?, feel: Feel? = null) =
        Vibe(if (feel != null) mapOf(feel to 1.0) else emptyMap(), if (feel != null) 1.0 else 0.0, emptySet(), energy, bpm)
    private fun f(vibe: Vibe, familiar: Boolean = false, liked: Boolean = false) =
        Features(Song("x", Candidate("t", "a")), 0.5, 0.0, vibe, "hindi", 0.0, 0.0, familiar = familiar, liked = liked)

    // ── Languages ──
    private val mix = mapOf("hindi" to 0.6, "punjabi" to 0.4, "english" to 0.0)

    @Test fun offAndUnknownLanguagesNeverPlay() {
        assertTrue(RecoPrefs.languageAllowed(mix, "hindi"))
        assertTrue(RecoPrefs.languageAllowed(mix, "Punjabi"))
        assertTrue(RecoPrefs.languageAllowed(mix, "urdu")) // sung like Hindi
        assertFalse(RecoPrefs.languageAllowed(mix, "english"))
        assertFalse(RecoPrefs.languageAllowed(mix, "tamil"))
        assertFalse(RecoPrefs.languageAllowed(mix, ""))
        assertTrue(RecoPrefs.languageAllowed(emptyMap(), "english")) // before you choose
    }

    @Test fun mixOffKeepsEachQueueInTheStartingSongsLanguage() {
        val two = mapOf("hindi" to 0.6, "english" to 0.4)
        // Off (the default): a Hindi song gives a Hindi queue, an English one an English queue.
        assertEquals("hindi", RecoPrefs.queueLanguage(two, false, "hindi", ""))
        assertEquals("english", RecoPrefs.queueLanguage(two, false, "english", "hindi"))
        // Song's language unknown: the session's; a language you didn't pick: your main one.
        assertEquals("english", RecoPrefs.queueLanguage(two, false, "", "english"))
        assertEquals("hindi", RecoPrefs.queueLanguage(two, false, "tamil", ""))
        // On, with two languages: the queue blends them.
        assertEquals("", RecoPrefs.queueLanguage(two, true, "hindi", ""))
        assertTrue(RecoPrefs.mixing(true, two))
        // On but only one language turned on: nothing to mix.
        assertFalse(RecoPrefs.mixing(true, mapOf("hindi" to 1.0, "english" to 0.0)))
        assertEquals("hindi", RecoPrefs.queueLanguage(mapOf("hindi" to 1.0), true, "", ""))
        // Before you choose languages: the song's own, as before.
        assertEquals("tamil", RecoPrefs.queueLanguage(emptyMap(), false, "tamil", ""))
    }

    @Test fun anotherMixLanguageNeedNotKnowItsEraAfterARecentSong() {
        val romantic = v(0.4, 95.0, Feel.ROMANTIC)
        val english = Features(Song("e", Candidate("Until I Found You", "Stephen Sanchez")), 0.5, 0.0, romantic, "english", 0.0, 0.0)
        val hindi = english.copy(language = "hindi")
        val recentHindi = Anchor(romantic, era = 4, language = "hindi")
        // Mix on: an English song with no era yet may follow a 2010s Hindi song...
        assertTrue(QueuePicker.confirmed(recentHindi, english))
        // ...but a Hindi one still must know its era, and nothing unknown follows an old song.
        assertFalse(QueuePicker.confirmed(recentHindi, hindi))
        assertFalse(QueuePicker.confirmed(recentHindi.copy(era = 1), english))
        // Mix off (no anchor language): as before.
        assertFalse(QueuePicker.confirmed(recentHindi.copy(language = ""), english))
    }

    @Test fun youTubesTopTenAfterASongIsTrustedBeforeItsLabelsAreKnown() {
        val anchor = Anchor(v(0.4, 95.0, Feel.ROMANTIC), era = 4, language = "")
        val unknown = Features(Song("u", Candidate("New Song", "Someone")), 0.5, 0.0, Vibe.UNKNOWN, "hindi", 0.0, 0.0)
        assertFalse(QueuePicker.confirmed(anchor, unknown))
        assertTrue(QueuePicker.confirmed(anchor, unknown.copy(ytRank = 3)))
        assertFalse(QueuePicker.confirmed(anchor, unknown.copy(ytRank = 25)))
    }

    @Test fun aSongYouStartKeepsItsOwnLanguage() {
        val hindiOnly = mapOf("hindi" to 1.0, "punjabi" to 0.0)
        // Brown Rang (Punjabi) started by you with only Hindi on: the queue stays Punjabi.
        assertEquals("punjabi", RecoPrefs.queueLanguage(hindiOnly, false, "punjabi", "", youChose = true))
        // A radio or station seed (not your choice) still follows your languages.
        assertEquals("hindi", RecoPrefs.queueLanguage(hindiOnly, false, "punjabi", "", youChose = false))
        assertEquals("hindi", RecoPrefs.queueLanguage(hindiOnly, false, "hindi", "", youChose = true))
    }

    @Test fun versionsDontTeachTheirOriginal() {
        assertTrue(Trainer.isVersion("Brown Rang (LoFi Remix)"))
        assertTrue(Trainer.isVersion("Tum Hi Ho - Slowed + Reverb"))
        assertTrue(Trainer.isVersion("Kesariya (Unplugged)"))
        assertTrue(Trainer.isVersion("Dilbar Mere (The Unwind Mix)"))
        assertFalse(Trainer.isVersion("Brown Rang"))
        assertFalse(Trainer.isVersion("DJ Waley Babu"))
        assertFalse(Trainer.isVersion("Lover"))
    }

    @Test fun trainsTheLanguagesYouPlayAndEnglishHasItsOwnFeeds() {
        assertEquals(listOf("hindi", "punjabi", "english"),
            Trainer.trainLanguages(listOf("hindi"), mapOf("hindi" to 60.0, "punjabi" to 25.0, "english" to 10.0, "tamil" to 2.0)))
        assertEquals(listOf("hindi"), Trainer.trainLanguages(listOf("Hindi"), emptyMap()))
        val en = Trainer.feeds("english")
        assertTrue(en.any { it.tag == "G_ROCK" } && en.any { it.tag == "G_RNB" } && en.any { it.tag == "G_RAP" })
        assertTrue(en.none { "bollywood" in it.query })
    }

    @Test fun anUnknownLanguageIsReadFromWhatPlaysNext() {
        assertEquals("gujarati", QueuePicker.stationLanguage(listOf("gujarati", "gujarati", "gujarati", "hindi", "", "gujarati")))
        assertEquals(null, QueuePicker.stationLanguage(listOf("gujarati", "hindi", "hindi", "gujarati")))
        assertEquals(null, QueuePicker.stationLanguage(listOf("gujarati", "gujarati", "")))
    }

    @Test fun eachLanguageLearnsItsOwnDevotionalDanceAndRap() {
        assertTrue(Trainer.feeds("gujarati").any { "garba" in it.query })
        assertTrue(Trainer.feeds("hindi").any { it.query == "bhajan" && it.tag == "DEVOTIONAL" })
        assertTrue(Trainer.feeds("hindi").any { it.tag == "G_RAP" && "desi" in it.query })
        assertTrue(Trainer.feeds("punjabi").any { "bhangra" in it.query })
    }

    @Test fun afterRapAnUntaggedSongNeedsYouTubesWord() {
        val untagged = Features(Song("u", Candidate("Hai Hukku", "Someone")), 0.5, 0.0, v(0.8, 120.0, Feel.PARTY), "hindi", 0.0, 0.0)
        assertFalse(QueuePicker.provesStrongGenre(setOf("rap"), untagged))
        assertTrue(QueuePicker.provesStrongGenre(setOf("rap"), untagged.copy(ytRank = 4)))
        assertTrue(QueuePicker.provesStrongGenre(setOf("rap"), untagged.copy(genres = setOf("rap"))))
        assertTrue(QueuePicker.provesStrongGenre(setOf("pop"), untagged)) // pop isn't a strong genre
    }

    @Test fun afterADevotionalSongEveryPickSoundsDevotional() {
        val bhajan = Anchor(v(0.35, 90.0, Feel.DEVOTIONAL), genres = setOf("devotional"))
        fun pick(feel: Feel?, genres: Set<String>) =
            Features(Song("p", Candidate("x", "y")), 0.5, 0.0, if (feel == null) Vibe.UNKNOWN else v(0.4, 90.0, feel), "hindi", 0.0, 0.0, genres = genres)
        assertTrue(QueuePicker.keepsDevotion(bhajan, pick(Feel.DEVOTIONAL, setOf("devotional"))))
        assertFalse(QueuePicker.keepsDevotion(bhajan, pick(Feel.ROMANTIC, setOf("devotional")))) // a mislabelled love song
        assertFalse(QueuePicker.keepsDevotion(bhajan, pick(Feel.CHILL, setOf("pop"))))
        assertTrue(QueuePicker.keepsDevotion(bhajan, pick(null, setOf("devotional"))))
        assertFalse(QueuePicker.keepsDevotion(bhajan, pick(null, emptySet())))
        // A start song only labelled devotional (its feel unknown, a Gujarati garba): no rule.
        assertTrue(QueuePicker.keepsDevotion(Anchor(null, genres = setOf("devotional")), pick(Feel.PARTY, setOf("folk"))))
    }

    @Test fun bhajanTitlesReadAsHindi() {
        assertEquals("hindi", com.music.aalap.data.recommendation.engine.LanguageGuess.of("Achyutam Keshavam Krishna Damodaram"))
        assertEquals("hindi", com.music.aalap.data.recommendation.engine.LanguageGuess.of("Shree Hanuman Chalisa"))
        assertEquals("hindi", com.music.aalap.data.recommendation.engine.LanguageGuess.of("Om Jai Jagdish Hare"))
        assertEquals("english", com.music.aalap.data.recommendation.engine.LanguageGuess.of("Shape of You"))
    }

    @Test fun theModelLiftsTheSameKindOfSongAndKeyFlow() {
        val base = f(v(0.6, 110.0, Feel.PARTY))
        val state = com.music.aalap.data.recommendation.engine.PickState()
        val session = com.music.aalap.data.recommendation.engine.Session(emptyList())
        val targets = com.music.aalap.data.recommendation.engine.Targets()
        val plain = QueuePicker.score(base, session, false, state, targets).final
        assertTrue(QueuePicker.score(base.copy(modelRoot = 0.8, modelCur = 0.6), session, false, state, targets).final > plain)
        assertTrue(QueuePicker.score(base.copy(modelSteer = -0.8), session, false, state, targets).final < plain) // you skipped its kind
        assertTrue(QueuePicker.score(base.copy(harmony = 1.0), session, false, state, targets).final >
            QueuePicker.score(base.copy(harmony = 0.0), session, false, state, targets).final)
    }

    @Test fun clashingGenresDontFollowEachOther() {
        // A party/dance start: no acoustic, sufi or lofi after it, unless it shares a genre.
        assertTrue(QueuePicker.clashes(setOf("dance", "rap"), setOf("acoustic")))
        assertTrue(QueuePicker.clashes(setOf("rock"), setOf("lofi")))
        assertTrue(QueuePicker.clashes(setOf("acoustic"), setOf("rap")))
        assertFalse(QueuePicker.clashes(setOf("dance", "pop"), setOf("pop", "acoustic")))
        assertFalse(QueuePicker.clashes(setOf("dance"), setOf("pop")))
        assertFalse(QueuePicker.clashes(emptySet(), setOf("acoustic")))
        assertFalse(QueuePicker.keepsGenre(setOf("dance", "pop"), setOf("sufi"), strict = false))
    }

    @Test fun sameSongInAnotherReleaseIsOneSong() {
        assertTrue(QueuePicker.sameTune("Dhadak Title Track", "Ajay Gogavale, Shreya Ghoshal", "Dhadak - Title Track", "Shreya Ghoshal, Ajay Gogavale"))
        assertFalse(QueuePicker.sameTune("Tum Hi Ho", "Arijit Singh", "Tum Se Hi", "Mohit Chauhan"))
        assertFalse(QueuePicker.sameTune("Kesariya", "Arijit Singh", "Tum Hi Ho", "Arijit Singh"))
        assertTrue(QueuePicker.sameTune("Karpur Gauram Karunavtaram", "Singer A", "Karpur Gauram Karunavtaram", "Singer B"))
        assertFalse(QueuePicker.sameTune("Intro", "Singer A", "Intro", "Singer B"))
    }

    @Test fun mainLanguageIsTheOneSetHighest() {
        assertEquals("punjabi", RecoPrefs.mainLanguage(mapOf("hindi" to 0.4, "punjabi" to 0.6)))
        assertEquals("english", RecoPrefs.mainLanguage(mapOf("hindi" to 0.5, "english" to 0.5))) // tie: steady
        assertEquals("", RecoPrefs.mainLanguage(emptyMap()))
    }

    @Test fun gymSearchNamesYourLanguage() {
        assertEquals("hindi gym workout", Discover.queryFor(Mood.GYM, "hindi"))
        assertEquals("punjabi gym workout", Discover.queryFor(Mood.GYM, "punjabi"))
        assertEquals("romantic hindi songs", Discover.queryFor(Mood.ROMANTIC, "hindi"))
        assertEquals("bhakti devotional songs", Discover.queryFor(Mood.DEVOTIONAL, "hindi"))
    }

    // ── Staying with the song you started from ──
    private val romantic = Anchor(v(0.44, 90.0, Feel.ROMANTIC), era = 1)

    @Test fun anchorKeepsEnergyFeelAndEra() {
        assertTrue(QueuePicker.fitsAnchor(romantic, v(0.50, 95.0, Feel.ROMANTIC), era = 1, strict = true, steer = null))
        assertFalse("party after romantic", QueuePicker.fitsAnchor(romantic, v(0.62, 120.0, Feel.PARTY), 1, true, null))
        assertFalse("far in energy", QueuePicker.fitsAnchor(romantic, v(0.80, 100.0, Feel.HAPPY), 1, true, null))
        assertFalse("90s to new jumps two eras", QueuePicker.fitsAnchor(romantic, v(0.45, 90.0, Feel.ROMANTIC), era = 4, strict = true, steer = null))
        assertTrue("one era step is fine", QueuePicker.fitsAnchor(romantic, v(0.45, 90.0, Feel.ROMANTIC), era = 2, strict = true, steer = null))
        assertFalse("unknown era waits after an old song", QueuePicker.fitsAnchor(romantic, v(0.45, 90.0, Feel.ROMANTIC), era = null, strict = true, steer = null))
        // Calmer / More energy move away on purpose.
        assertTrue(QueuePicker.fitsAnchor(romantic, v(0.80, 100.0, Feel.ROMANTIC), 1, true, Steer.ENERGY))
    }

    // ── Steer ranges ──
    private val prev = v(0.70, 120.0, Feel.HAPPY)

    @Test fun steerButtonsHaveExactRanges() {
        assertTrue(QueuePicker.steerFits(Steer.CALMER, prev, f(v(0.58, null, Feel.HAPPY))))
        assertFalse("too small a step", QueuePicker.steerFits(Steer.CALMER, prev, f(v(0.68, null, Feel.HAPPY))))
        assertFalse("too big a drop", QueuePicker.steerFits(Steer.CALMER, prev, f(v(0.40, null, Feel.CHILL))))
        assertTrue("10% slower", QueuePicker.steerFits(Steer.CALMER, prev, f(v(0.69, 108.0, Feel.HAPPY))))
        assertTrue(QueuePicker.steerFits(Steer.ENERGY, prev, f(v(0.82, null, Feel.HAPPY))))
        assertFalse(QueuePicker.steerFits(Steer.ENERGY, prev, f(v(0.98, null, Feel.PARTY))))
        assertTrue(QueuePicker.steerFits(Steer.SAME, prev, f(v(0.74, 125.0, Feel.HAPPY))))
        assertFalse("tempo 15% off", QueuePicker.steerFits(Steer.SAME, prev, f(v(0.72, 138.0, Feel.HAPPY))))
        assertTrue(QueuePicker.steerFits(Steer.NEW, prev, f(v(0.7, null))))
        assertFalse(QueuePicker.steerFits(Steer.NEW, prev, f(v(0.7, null), familiar = true)))
    }

    // ── Labels from the trained playlists ──
    private fun t(tag: String, w: Double = 1.0) = RecoDb.Tag(tag, "era", w, 0)

    @Test fun labelsReadEraGenreAndLanguage() {
        val l = VibeStore.labelsOf(listOf(t("ERA_90"), t("G_SUFI"), t("LANG_hindi", 0.6), t("ROMANTIC")))
        assertEquals(2, l.era); assertEquals(setOf("sufi"), l.genres); assertEquals("hindi", l.language)
        // On a "new this week" playlist: new, even if a decade playlist also has it.
        assertEquals(5, VibeStore.labelsOf(listOf(t("ERA_00", 1.0), t("ERA_NEW", 0.8))).era)
        assertEquals(4, VibeStore.labelsOf(listOf(t("ERA_90", 1.0), t("ERA_10", 0.7))).era) // a 2015 hit on a 90s list
    }

    @Test fun everyLanguageLearnsMoodsErasAndGenres() {
        val feeds = Trainer.feeds("hindi")
        assertTrue(feeds.any { it.query == "90s bollywood songs" && it.tag == "ERA_90" })
        assertTrue(feeds.any { it.query == "hindi rap hip hop" && it.kind == "genre" })
        assertEquals(8, feeds.count { it.kind == "mood" }) // 7 + bhajan
        assertEquals(6, feeds.count { it.kind == "era" })
        assertTrue(feeds.any { it.tag == "ERA_5060" })
        assertTrue(Trainer.feeds("punjabi").any { it.query == "90s punjabi songs" })
    }

    // ── Rap after rap, classics after classics ──
    @Test fun strongGenreCarriesOn() {
        assertTrue(QueuePicker.keepsGenre(setOf("rap"), setOf("rap", "pop"), strict = true))
        assertFalse("romantic pop after rap", QueuePicker.keepsGenre(setOf("rap"), setOf("pop"), strict = true))
        assertTrue("unknown genre can't fail", QueuePicker.keepsGenre(setOf("rap"), emptySet(), strict = true))
        assertTrue("looser step lets go", QueuePicker.keepsGenre(setOf("rap"), setOf("pop"), strict = false))
        assertTrue("pop isn't a strong genre", QueuePicker.keepsGenre(setOf("pop"), setOf("folk"), strict = true))
    }

    @Test fun eraAndGenreReadFromSuggestions() {
        assertEquals(0, QueuePicker.stationEra(listOf(0, 0, 1, 0, 0)))
        assertEquals(null, QueuePicker.stationEra(listOf(0, 0, 1, 1, 2))) // 2 of 5 isn't enough
        assertEquals(null, QueuePicker.stationEra(listOf(0, 3)))
        assertEquals(null, QueuePicker.stationEra(listOf(0, 1, 2, 3, 4)))
        assertEquals(setOf("rap"), QueuePicker.stationGenres(listOf(setOf("rap"), setOf("rap", "pop"), setOf("rap"), emptySet())))
    }

    @Test fun devotionalAndRapNeverSlipIntoADanceQueue() {
        val dance = setOf("dance", "pop")
        assertFalse("chant after dance", QueuePicker.keepsGenre(dance, setOf("devotional"), strict = false))
        assertFalse("ghazal after dance", QueuePicker.keepsGenre(dance, setOf("ghazal"), strict = false))
        assertTrue("chant after chant", QueuePicker.keepsGenre(setOf("devotional"), setOf("devotional"), strict = true))
        assertFalse("rap after dance (strict)", QueuePicker.keepsGenre(dance, setOf("rap"), strict = true))
        assertTrue("rap after an unknown genre", QueuePicker.keepsGenre(emptySet(), setOf("rap"), strict = true))
        // A stotram's main feel makes it devotional even without a label.
        assertEquals(setOf("devotional"), Trainer.genresOf(emptySet(), v(0.8, null, Feel.DEVOTIONAL)))
    }

    @Test fun steeringKeepsTheKindOfSong() {
        // More energy from a romantic song may go livelier, but not to a party song.
        assertFalse(QueuePicker.fitsAnchor(romantic, v(0.80, 120.0, Feel.PARTY), 1, true, Steer.ENERGY))
        assertTrue(QueuePicker.fitsAnchor(romantic, v(0.70, 110.0, Feel.ROMANTIC), 1, true, Steer.ENERGY))
    }

    @Test fun unknownEraWaitsAfterAClassic() {
        val classic = Anchor(v(0.5, 100.0, Feel.ROMANTIC), era = 1)
        assertFalse(QueuePicker.fitsAnchor(classic, v(0.5, 100.0, Feel.ROMANTIC), era = null, strict = true, steer = null))
        assertTrue(QueuePicker.fitsAnchor(classic, v(0.5, 100.0, Feel.ROMANTIC), era = null, strict = false, steer = null))
        // After a new song an unknown era is fine.
        assertTrue(QueuePicker.fitsAnchor(Anchor(v(0.5, 100.0, Feel.ROMANTIC), era = 5), v(0.5, 100.0, Feel.ROMANTIC), null, true, null))
    }

    @Test fun onlyConfirmedSongsJoin() {
        val start = Anchor(v(0.5, 100.0, Feel.ROMANTIC), era = 2)
        fun c(vibe: Vibe, era: Int?) = Features(Song("x", Candidate("t", "a")), 0.5, 0.0, vibe, "hindi", 0.0, 0.0, era = era)
        assertTrue(QueuePicker.confirmed(start, c(v(0.5, null, Feel.ROMANTIC), 2)))
        assertFalse("era unknown", QueuePicker.confirmed(start, c(v(0.5, null, Feel.ROMANTIC), null)))
        assertFalse("feel unknown", QueuePicker.confirmed(start, c(v(null, null), 2)))
        // A start with nothing known asks nothing.
        assertTrue(QueuePicker.confirmed(Anchor(null), c(v(null, null), null)))
    }
}
