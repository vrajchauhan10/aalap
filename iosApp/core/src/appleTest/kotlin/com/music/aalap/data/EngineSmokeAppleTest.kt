package com.music.aalap.data

import com.music.aalap.Kv
import com.music.aalap.MemoryKeyValueStore
import com.music.aalap.data.preferences.RecoPrefs
import com.music.aalap.data.recommendation.engine.Candidate
import com.music.aalap.data.recommendation.PlayContext
import com.music.aalap.data.recommendation.engine.Feedback
import com.music.aalap.data.recommendation.engine.Personalizer
import com.music.aalap.data.recommendation.engine.QueueEngine
import com.music.aalap.data.recommendation.engine.RecoDb
import com.music.aalap.data.recommendation.engine.VibeStore
import com.music.aalap.data.sql.AppleSqlDb
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The moved engine pieces working together on the iPhone's runtime and sqlite3. */
class EngineSmokeAppleTest {
    private fun setUp(): RecoDb {
        Kv.install { MemoryKeyValueStore() }
        RecoDb.reset()
        RecoDb.install(
            open = { AppleSqlDb(NSTemporaryDirectory() + "smoke-" + NSUUID().UUIDString + ".db", RecoDb.VERSION, RecoDb.SCHEMA) },
            user = { "tester" },
        )
        return RecoDb.get()
    }

    @Test fun settingsPersistInTheKeyValueStore() {
        setUp()
        assertEquals(RecoPrefs.Discovery.BALANCED, RecoPrefs.discovery(null))
        RecoPrefs.setDiscovery(null, RecoPrefs.Discovery.EXPLORE)
        RecoPrefs.setLanguageLevels(null, mapOf("hindi" to 3, "english" to 1))
        assertEquals(RecoPrefs.Discovery.EXPLORE, RecoPrefs.discovery(null))
        assertEquals(mapOf("hindi" to 3, "english" to 1), RecoPrefs.languageLevels(null))
        assertEquals(0.75, RecoPrefs.languageMix(null).getValue("hindi"))
        assertTrue(RecoPrefs.languageAllowed(null, "Hindi"))
        assertTrue(!RecoPrefs.languageAllowed(null, "tamil"))
    }

    @Test fun tasteAndVibesFromPlays() {
        val db = setUp()
        val songs = listOf("Dard Bhari Raat" to "Arijit Singh", "Sad Ghazal" to "Arijit Singh", "Party Anthem" to "Badshah")
            .map { (t, a) -> db.resolve(Candidate(title = t, artists = a, durationSec = 200, language = "hindi")) }
        var t = 10_000_000_000L
        repeat(4) { songs.take(2).forEach { s -> db.recordPlay("tester", s.id, t); t += 200_000 } }
        db.recordPlay("tester", songs[2].id, t); t += 5_000   // skipped
        db.recordPlay("tester", songs[0].id, t)
        Personalizer.invalidate()
        val profile = Personalizer.profile(null, "tester")
        val arijit = profile.artistWeight.entries.firstOrNull { it.key.contains("arijit") }?.value ?: 0.0
        val badshah = profile.artistWeight.entries.firstOrNull { it.key.contains("badshah") }?.value ?: 0.0
        assertTrue(arijit > badshah, "played artist outweighs skipped one ($arijit vs $badshah)")
        val vibes = VibeStore.vibes(null, songs)
        assertEquals(3, vibes.size)
        assertEquals("hindi", VibeStore.language(null, songs[0]))
    }

    /** Feels are worked out before languages while a queue is built; that order must not change the language. */
    @Test fun aSongsOwnLabelSurvivesWorkingOutItsFeelFirst() {
        val db = setUp()
        VibeStore.invalidate()
        repeat(4) { db.resolve(Candidate(title = "Hindi Gaana $it", artists = "Javed Ali", durationSec = 200, language = "hindi")) }
        val dubbed = db.resolve(Candidate(title = "Srivalli (Telugu)", artists = "Javed Ali", durationSec = 210))
        VibeStore.vibes(null, listOf(dubbed))
        assertEquals("telugu", VibeStore.language(null, dubbed))
        val urdu = db.resolve(Candidate(title = "Aadat Ghazal", artists = "Jal", durationSec = 210, language = "urdu"))
        assertEquals("hindi", VibeStore.language(null, urdu))
    }

    /** Languages, per-language favourites and artist links, learned from real rows. */
    @Test fun tasteLearnsLanguagesAndArtistsWhoBelongTogether() {
        val db = setUp()
        VibeStore.invalidate()
        fun song(t: String, a: String, l: String = "") = db.resolve(Candidate(title = t, artists = a, durationSec = 200, language = l))
        val hindi = (0 until 8).map { song("Raat $it", "Arijit Singh, Pritam", "hindi") }
        // No service label: the title's words say Punjabi. These used to teach the profile nothing.
        val punjabi = listOf("Mainu", "Tenu", "Gabru", "Jatt", "Mitran", "Kudi").map { song(it, "New Singer") }
        val tamil = (0 until 4).map { song("Paadal $it", "Some Band", "tamil") }
        var t = com.music.aalap.nowMs() - 6 * 3_600_000L
        (hindi + hindi + punjabi).forEach { db.recordPlay("tester", it.id, t); t += 200_000 }
        tamil.forEach { db.recordPlay("tester", it.id, t); t += 5_000 }            // all skipped
        db.recordPlay("tester", hindi[0].id, t)
        Personalizer.invalidate()
        val p = Personalizer.profile(null, "tester")
        assertEquals(1.0, p.language["hindi"])
        assertTrue((p.language["punjabi"] ?: 0.0) > 0.1, "unlabelled songs count too: ${p.language}")
        assertTrue("tamil" !in p.language, "skipped language left out: ${p.language}")
        assertEquals(1.0, p.artistByLanguage["punjabi"]?.values?.max())
        val arijit = p.artistWeight.keys.first { "arijit" in it }; val pritam = p.artistWeight.keys.first { "pritam" in it }
        assertTrue(p.links.closeness(arijit, pritam) > 0.5)
        assertTrue((p.artistToday[arijit] ?: 0) >= 16)
    }

    private fun model(id: Int, title: String, singer: String) =
        com.music.aalap.data.entity.SongsModel(id, title, "", singer, "", "$title $singer", "sp$id", false, 200_000)

    /** A station never plays what you blocked, freshly made or opened from a saved copy. */
    @Test fun stationsLeaveOutBlockedSongsAndArtists() {
        setUp(); VibeStore.invalidate(); Feedback.invalidate(); Personalizer.invalidate()
        val songs = listOf(model(1, "Pehla", "Good Singer"), model(2, "Doosra", "Bad Singer"),
            model(3, "Teesra", "Good Singer, Bad Singer"), model(4, "Chautha", "Other Singer"), model(5, "Paanchva", "Third Singer"))
        assertEquals(5, QueueEngine.rerank(null, songs, 0.3f).size)
        Feedback.record(null, songs[1], Feedback.Kind.BLOCK_ARTIST)
        Feedback.record(null, songs[3], Feedback.Kind.BLOCK_SONG)
        assertEquals(setOf(1, 5), QueueEngine.rerank(null, songs, 0.3f).map { it.id }.toSet())
        assertEquals(listOf(1, 5), Feedback.keep(null, songs).map { it.id })
        Feedback.clearAll(null)
        assertEquals(5, Feedback.keep(null, songs).size)
    }

    /** "Less like this" moves a song down its station; "more" moves it up. */
    @Test fun feedbackMovesSongsWithinAStation() {
        setUp(); VibeStore.invalidate(); Feedback.invalidate(); Personalizer.invalidate()
        val songs = (1..6).map { model(it, "Gaana $it", "Singer $it") }
        Feedback.record(null, songs[0], Feedback.Kind.LESS)
        Feedback.record(null, songs[3], Feedback.Kind.MORE)
        val order = QueueEngine.rerank(null, songs, 0f).map { it.id }
        assertTrue(order.indexOf(1) > 1, "less: $order")
        assertTrue(order.indexOf(4) < 3, "more: $order")
    }

    /** One chosen song leads its radio; a list you start doesn't keep the last song's feel. */
    @Test fun theQueueTellsTheEngineWhatYouChose() {
        val q = com.music.aalap.core.AalapQueue()
        fun t(n: String) = com.music.aalap.core.AalapTrack(n, n, "Singer", "", "", 200_000, false)
        q.start(listOf(t("a")))
        assertEquals("a", PlayContext.current.anchor?.title)
        q.start(listOf(t("b"), t("c")))
        assertEquals(null, PlayContext.current.anchor)
    }
}
