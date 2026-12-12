package com.music.aalap.data

import com.music.aalap.Kv
import com.music.aalap.MemoryKeyValueStore
import com.music.aalap.core.AalapWrapped
import com.music.aalap.data.recommendation.engine.Candidate
import com.music.aalap.data.recommendation.engine.RecoDb
import com.music.aalap.data.sql.AppleSqlDb
import com.music.aalap.nowMs
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WrappedAppleTest {
    @Test fun countsFullListensTopSongsAndArtistsAndLeavesSkipsOut() {
        Kv.install { MemoryKeyValueStore() }
        RecoDb.reset()
        RecoDb.install(open = { AppleSqlDb(NSTemporaryDirectory() + "wrapped-" + NSUUID().UUIDString + ".db", RecoDb.VERSION, RecoDb.SCHEMA) }, user = { "w" })
        val db = RecoDb.get()
        val a = db.resolve(Candidate(title = "Song A", artists = "Artist One", durationSec = 200))
        val b = db.resolve(Candidate(title = "Song B", artists = "Artist Two", durationSec = 200))
        var t = nowMs() - 3_600_000L
        repeat(3) { db.recordPlay("w", a.id, t); t += 200_000 }   // three full plays of A
        db.recordPlay("w", b.id, t); t += 200_000                  // one full play of B
        db.recordPlay("w", a.id, t); t += 5_000                    // skipped after 5 s
        db.recordPlay("w", b.id, t)                                // closes the skip; this one is still open
        val w = AalapWrapped.build(days = 7)
        assertEquals("Song A", w.topSongs.first().name)
        assertEquals(3, w.topSongs.first().plays)
        assertEquals("Artist One", w.topArtists.first().name)
        assertTrue(w.minutes >= 10, "minutes ${w.minutes}")
        assertEquals(1, w.activeDays)
    }
}
