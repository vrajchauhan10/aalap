package com.music.aalap.data

import com.music.aalap.data.recommendation.engine.Candidate
import com.music.aalap.data.recommendation.engine.RecoDb
import com.music.aalap.data.recommendation.engine.Source
import com.music.aalap.data.recommendation.engine.bytesToFloats
import com.music.aalap.data.recommendation.engine.floatsToBytes
import com.music.aalap.data.sql.AppleSqlDb
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** RecoDb on the real system sqlite3 (the same engine an iPhone uses). */
class RecoDbAppleTest {
    private fun db(): RecoDb =
        RecoDb(AppleSqlDb(NSTemporaryDirectory() + "reco-" + NSUUID().UUIDString + ".db", RecoDb.VERSION, RecoDb.SCHEMA))

    private fun cand(title: String, artist: String, isrc: String = "", dur: Int = 200, yt: String = "") =
        Candidate(title = title, artists = artist, durationSec = dur, isrc = isrc, ytId = yt)

    @Test fun resolveMergesIdsOfTheSameSong() {
        val r = db()
        val a = r.resolve(cand("Tum Hi Ho", "Arijit Singh", isrc = "INH101300001"))
        val b = r.resolve(cand("Tum Hi Ho", "Arijit Singh", yt = "abc123"))
        assertEquals(a.id, b.id)
        assertEquals("abc123", r.song(a.id)!!.info.ytId)
        assertEquals("INH101300001", r.song(a.id)!!.info.isrc)
    }

    @Test fun playsSkipsAndTransitions() {
        val r = db()
        val s1 = r.resolve(cand("One", "A", dur = 200)).id
        val s2 = r.resolve(cand("Two", "B", dur = 200)).id
        val s3 = r.resolve(cand("Three", "C", dur = 200)).id
        r.recordPlay("u", s1, 1_000_000)
        r.recordPlay("u", s2, 1_000_000 + 120_000)   // s1 heard 2 min: kept, s1 -> s2
        r.recordPlay("u", s3, 1_000_000 + 130_000)   // s2 heard 10 s: skipped
        val plays = r.plays("u").associateBy { it.songId }
        assertFalse(plays.getValue(s1).skipped)
        assertTrue(plays.getValue(s2).skipped)
        assertEquals(3, r.playCount("u"))
        // Skipping s2 takes back the habit that led to it (s1 -> s2); s2 -> s3 is still recorded.
        assertTrue(r.transitionsFrom("u", s1).isEmpty())
        assertEquals(listOf(s3), r.transitionsFrom("u", s2).map { it.toId })
    }

    @Test fun tagsKeepTheHigherWeight() {
        val r = db()
        val id = r.resolve(cand("Song", "X")).id
        r.putTags(listOf(id), "ROMANTIC", "mood", 0.4)
        r.putTags(listOf(id), "ROMANTIC", "mood", 0.9)
        r.putTags(listOf(id), "ROMANTIC", "mood", 0.2)
        assertEquals(0.9, r.tags(listOf(id)).getValue(id).single().weight)
        assertEquals(listOf(id), r.songsWithTags(listOf("ROMANTIC"), emptyList()).map { it.id })
        assertEquals(1, r.tagCount("mood"))
    }

    @Test fun vectorsAndModelDataRoundTrip() {
        val r = db()
        val v = floatArrayOf(0.5f, -1.25f, 3.0f, 1e-3f)
        assertTrue(bytesToFloats(floatsToBytes(v)).contentEquals(v))
        r.putVecs(mapOf("a" to v, "b" to floatArrayOf(1f, 2f)))
        assertTrue(r.vecs().getValue("a").contentEquals(v))
        r.putKey("a", 7); r.putKey("b", -1)
        assertEquals(mapOf("a" to 7), r.keys(listOf("a", "b")))
        r.putSeq("pl1", listOf("a", "b", "c"))
        assertEquals(listOf(listOf("a", "b", "c")), r.seqs())
        r.putAudio("a", 120.0, 0.7, -9.0, 0.5)
        assertEquals(120.0, r.audio(listOf("a")).getValue("a").bpm)
    }

    @Test fun feedbackLikedAndCache() {
        val r = db()
        r.putFeedback("u", "BLOCK_SONG", "s1"); r.putFeedback("u", "MORE", "s2")
        assertEquals(setOf("BLOCK_SONG" to "s1", "MORE" to "s2"), r.feedback("u").toSet())
        r.removeFeedback("u", "BLOCK_SONG", "s1")
        assertEquals(listOf("MORE" to "s2"), r.feedback("u"))
        r.clearFeedback("u"); assertTrue(r.feedback("u").isEmpty())
        r.addLiked("u", listOf("x", "y")); r.addLiked("u", listOf("y", "z"))
        assertEquals(setOf("x", "y", "z"), r.likedIds("u"))
        r.putList("seed", Source.entries.first(), listOf("p", "q"))
        assertEquals(listOf("p", "q"), r.cachedList("seed", Source.entries.first(), 60_000))
    }

    @Test fun backupRestoresIntoAnotherDatabaseAndIsIdempotent() {
        val a = db()
        val id = a.resolve(cand("Kesariya", "Arijit Singh", dur = 268)).id
        a.recordPlay("me", id, 5_000_000); a.putTags(listOf(id), "ROMANTIC", "mood", 0.8)
        val json = a.exportJson()
        val b = db()
        b.importJson(json); b.importJson(json)
        assertNotNull(b.song(id))
        assertEquals(1, b.playCount("me"))
        assertEquals(0.8, b.tags(listOf(id)).getValue(id).single().weight)
        b.adoptUser("me", "new@x")
        assertEquals(1, b.playCount("new@x"))
    }

    @Test fun aFailedTransactionLeavesNothingBehind() {
        val sql = AppleSqlDb(NSTemporaryDirectory() + "tx-" + NSUUID().UUIDString + ".db", 1, listOf("CREATE TABLE t(x INTEGER)"))
        runCatching { sql.transaction { sql.exec("INSERT INTO t VALUES(1)"); error("boom") } }
        assertEquals(0, sql.query("SELECT COUNT(*) FROM t").single().int(0))
        sql.transaction { sql.exec("INSERT INTO t VALUES(2)"); sql.transaction { sql.exec("INSERT INTO t VALUES(3)") } }
        assertEquals(2, sql.query("SELECT COUNT(*) FROM t").single().int(0))
    }
}
