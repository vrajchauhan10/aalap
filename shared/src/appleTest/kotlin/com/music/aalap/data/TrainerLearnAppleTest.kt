package com.music.aalap.data

import com.music.aalap.Kv
import com.music.aalap.MemoryKeyValueStore
import com.music.aalap.data.entity.SongsModel
import com.music.aalap.data.recommendation.engine.PlaylistSource
import com.music.aalap.data.recommendation.engine.RecoDb
import com.music.aalap.data.recommendation.engine.TrainerFeed
import com.music.aalap.data.recommendation.engine.TrainerRules
import com.music.aalap.data.sql.AppleSqlDb
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The Trainer's learning step on real sqlite3: a mood playlist labels its songs and is kept as a sentence. */
class TrainerLearnAppleTest {
    private fun song(id: Int, title: String, artist: String) =
        SongsModel(id, title, "Album", artist, "", "q$id", spotifyTrackId = "sp$id", durationMs = 200_000)

    private val source = object : PlaylistSource {
        override suspend fun categoryPlaylists(query: String, max: Int) = listOf("plA")
        override suspend fun playlistSongs(id: String, max: Int) = listOf(
            song(1, "Dard Bhari Raat", "Arijit Singh"), song(2, "Sad Ghazal", "Jagjit Singh"), song(4, "Tanha Dil", "Atif Aslam"),
            song(3, "Dard Bhari Raat (Lofi Remix)", "DJ X"),   // a version: must not teach the original
        )
    }

    @Test fun aMoodPlaylistLabelsItsSongsAndBecomesASequence() = runBlocking {
        Kv.install { MemoryKeyValueStore() }
        RecoDb.reset()
        RecoDb.install(open = { AppleSqlDb(NSTemporaryDirectory() + "trainer-" + NSUUID().UUIDString + ".db", RecoDb.VERSION, RecoDb.SCHEMA) }, user = { "t" })
        val db = RecoDb.get()
        TrainerRules.learn(source, db, "hindi", TrainerFeed("sad hindi songs", "SAD", "mood"), unmetered = true)
        assertEquals(1, db.seqCount())
        val a = db.resolve(com.music.aalap.data.recommendation.engine.Candidate(title = "Dard Bhari Raat", artists = "Arijit Singh", durationSec = 200))
        val tags = db.tags(listOf(a.id))[a.id].orEmpty()
        assertTrue(tags.any { it.tag == "SAD" }, "tags: $tags")
        assertTrue(tags.any { it.tag == "LANG_hindi" }, "tags: $tags")
    }
}
