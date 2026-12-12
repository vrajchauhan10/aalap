package com.music.aalap.data

import com.music.aalap.Kv
import com.music.aalap.MemoryKeyValueStore
import com.music.aalap.data.preferences.RecoPrefs
import com.music.aalap.data.recommendation.engine.Candidate
import com.music.aalap.data.recommendation.engine.Personalizer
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
}
