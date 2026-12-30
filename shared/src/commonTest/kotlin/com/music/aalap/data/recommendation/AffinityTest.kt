package com.music.aalap.data.recommendation

import com.music.aalap.data.recommendation.engine.Affinity
import com.music.aalap.data.recommendation.engine.ArtistLinks
import com.music.aalap.data.recommendation.engine.Candidate
import com.music.aalap.data.recommendation.engine.Features
import com.music.aalap.data.recommendation.engine.LanguageGuess
import com.music.aalap.data.recommendation.engine.PickState
import com.music.aalap.data.recommendation.engine.QueuePicker
import com.music.aalap.data.recommendation.engine.Session
import com.music.aalap.data.recommendation.engine.Song
import com.music.aalap.data.recommendation.engine.Targets
import com.music.aalap.data.recommendation.engine.TasteProfile
import com.music.aalap.data.recommendation.engine.Vibe
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AffinityTest {
    private fun profile(
        artists: Map<String, Double> = emptyMap(), language: Map<String, Double> = emptyMap(), now: Map<String, Double> = emptyMap(),
        byLanguage: Map<String, Map<String, Double>> = emptyMap(), links: ArtistLinks = ArtistLinks.NONE,
        skip: Map<String, Double> = emptyMap(), era: Map<Int, Double> = emptyMap(), genre: Map<String, Double> = emptyMap(),
    ) = TasteProfile(
        artistWeight = artists, skipRate = skip, songAffinity = emptyMap(), liked = emptySet(), followed = emptySet(), language = language,
        dayPart = emptyMap(), playCount = 100, recentIds = emptySet(), recentSkips = emptySet(),
        artistByLanguage = byLanguage, languageNow = now, links = links, eraPref = era, genrePref = genre,
    )

    @Test fun duetsAndListeningTogetherMakeArtistsClose() {
        val l = ArtistLinks.build(credits = List(4) { listOf("a", "b") } + listOf(listOf("a", "c")), inARow = listOf("a" to "d"))
        assertEquals(1.0, l.closeness("a", "a"))
        assertTrue(l.closeness("a", "b") > l.closeness("a", "c"))
        assertTrue(l.closeness("a", "c") > l.closeness("a", "d"))
        assertEquals(l.closeness("a", "b"), l.closeness("b", "a"))
        assertEquals(0.0, l.closeness("a", "nobody"))
        assertEquals(0.0, l.closeness("", ""))
    }

    /** Two artists you play a lot end up next to each other now and then; that's chance, not closeness. */
    @Test fun popularArtistsArentCloseByChance() {
        val others = (0 until 40).flatMap { listOf("star1" to "x$it", "star2" to "y$it") }
        val l = ArtistLinks.build(credits = emptyList(), inARow = others + listOf("star1" to "star2"))
        assertTrue(l.closeness("star1", "star2") < 0.15)
    }

    @Test fun linksAreBounded() {
        val l = ArtistLinks.build(credits = (0 until 200).map { listOf("hub", "a$it") }, inARow = emptyList())
        assertTrue(l.around("hub").size <= 12)
    }

    @Test fun skippingALanguageLowersIt() {
        fun play(skipped: Boolean) = Affinity.Heard(skipped, heard = 1.0, weight = 1.0)
        val a = Affinity.of(List(10) { "hindi" to play(false) } + List(6) { "punjabi" to play(false) } + List(6) { "punjabi" to play(true) } + List(4) { "tamil" to play(true) })
        assertEquals(1.0, a["hindi"])
        assertEquals(0.3, a.getValue("punjabi"), 1e-9)   // 6 finished, 6 skipped at half weight = 3 of 10
        assertFalse("tamil" in a)
        assertTrue(Affinity.of(emptyList<Pair<String, Affinity.Heard>>()).isEmpty())
    }

    @Test fun aFewSkipsSayLessThanMany() {
        assertTrue(Affinity.skipRate(2.0, 3.0) < Affinity.skipRate(20.0, 30.0))
        assertEquals(0.0, Affinity.skipRate(0.0, 0.0))
    }

    /** A Punjabi favourite used to score like a minor artist beside your biggest Hindi one. */
    @Test fun eachLanguageHasItsOwnFavourites() {
        val c = Candidate("New Song", "diljit dosanjh")
        val key = com.music.aalap.data.recommendation.engine.SongMatcher.artistKeys("diljit dosanjh").first()
        val p = profile(artists = mapOf("arijit singh" to 1.0, key to 0.3), language = mapOf("hindi" to 1.0, "punjabi" to 0.4),
            byLanguage = mapOf("punjabi" to mapOf(key to 1.0)))
        val before = profile(artists = mapOf("arijit singh" to 1.0, key to 0.3), language = mapOf("hindi" to 1.0, "punjabi" to 0.4))
        assertTrue(p.taste(c, null, songLanguage = "punjabi") > before.taste(c, null, songLanguage = "punjabi") + 0.2)
        // Only in that language.
        assertEquals(before.taste(c, null, songLanguage = "hindi"), p.taste(c, null, songLanguage = "hindi"))
    }

    @Test fun aNewArtistCloseToAFavouriteFitsButLessThanTheFavourite() {
        val links = ArtistLinks.build(credits = List(6) { listOf("fav", "nu") }, inARow = emptyList())
        val p = profile(artists = mapOf("fav" to 1.0), links = links)
        val fav = p.taste(Candidate("x", "fav"), null); val near = p.taste(Candidate("x", "nu"), null); val far = p.taste(Candidate("x", "stranger"), null)
        assertTrue(fav > near && near > far, "$fav > $near > $far")
        // …unless you keep skipping them.
        val skipper = profile(artists = mapOf("fav" to 1.0), links = links, skip = mapOf("nu" to 0.6))
        assertEquals(0.0, skipper.taste(Candidate("x", "nu"), null))
    }

    @Test fun languageAtThisTimeOfDayCounts() {
        val p = profile(language = mapOf("hindi" to 1.0, "gujarati" to 0.4), now = mapOf("gujarati" to 1.0, "hindi" to 0.2))
        assertTrue(p.languageScore("gujarati") > 0.4)
        assertTrue(p.languageScore("hindi") < 1.0)
        assertEquals(p.languageScore("hindi"), p.languageScore("Urdu"))
    }

    @Test fun eraAndGenreYouFinishCount() {
        val p = profile(artists = mapOf("a" to 0.5), era = mapOf(2 to 1.0), genre = mapOf("rap" to 1.0))
        val c = Candidate("x", "a")
        assertTrue(p.taste(c, null, era = 2) > p.taste(c, null, era = 5))
        assertTrue(p.taste(c, null, genres = setOf("rap")) > p.taste(c, null, genres = setOf("rock")))
    }

    // ── a song's language ──────────────────────────────────────────────────

    private fun lang(title: String, artists: String, usual: String, share: Double, tag: String = "") =
        LanguageGuess.resolve(title, "", artists, usual, share) { tag }

    @Test fun whatTheSongSaysBeatsItsSinger() {
        assertEquals("telugu", lang("Srivalli (Telugu)", "Javed Ali", "hindi", 1.0))
        assertEquals("tamil", lang("காதல்", "Sonu Nigam", "hindi", 1.0))
    }

    @Test fun singersOfSeveralLanguagesDontDecideAlone() {
        // 55% of this singer's songs are Hindi; the title reads Punjabi.
        assertEquals("punjabi", lang("Mainu Tenu Lagda", "B Praak", "hindi", 0.55))
        assertEquals("bengali", lang("Bojhena", "Shreya Ghoshal", "hindi", 0.5, tag = "bengali"))
        assertEquals("hindi", lang("Xyz", "Shreya Ghoshal", "hindi", 0.5))     // nothing else to go on
        assertEquals("hindi", lang("Mainu Vida Karo", "Arijit Singh", "hindi", 0.9)) // sings mostly Hindi
    }

    @Test fun urduIsHindi() = assertEquals("hindi", lang("Xyz", "Someone", "urdu", 1.0))

    // ── the picker ─────────────────────────────────────────────────────────

    private fun score(f: Features) = QueuePicker.score(f, Session.EMPTY, isNew = false, state = PickState(), targets = Targets())
    private val base = Features(Song("s", Candidate("t", "someone")), 0.5, 0.0, Vibe.UNKNOWN, "hindi", 0.3, 0.0)

    @Test fun closeArtistsRankHigherAndOverplayedOnesLower() {
        val plain = score(base)
        val close = score(base.copy(artistClose = 0.8))
        val tired = score(base.copy(artistToday = 7))
        assertTrue(close.final > plain.final && "artist-close" in close.tags)
        assertTrue(tired.final < plain.final && "artist-all-day" in tired.tags)
        assertEquals(plain.final, score(base.copy(artistToday = 5)).final)
    }
}
