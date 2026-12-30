package com.music.aalap.core

import com.music.aalap.Kv
import com.music.aalap.MemoryKeyValueStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AalapLibraryTest {
    private val a = AalapTrack("4ry", "Kesariya", "Pritam, Arijit Singh", "Brahmastra", "https://i/k.jpg", 268000, false)
    private val b = AalapTrack("7xy", "Tum Hi Ho", "Arijit Singh", "Aashiqui 2", "https://i/t.jpg", 262000, false)

    @BeforeTest fun fresh() { val stores = HashMap<String, MemoryKeyValueStore>(); Kv.install { stores.getOrPut(it) { MemoryKeyValueStore() } } }

    @Test fun likesNewestFirstAndUnlike() {
        AalapLibrary.setLiked(a, true); AalapLibrary.setLiked(b, true)
        assertEquals(listOf("7xy", "4ry"), AalapLibrary.likes().map { it.id })
        AalapLibrary.setLiked(a, false)
        assertFalse(AalapLibrary.isLiked("4ry")); assertTrue(AalapLibrary.isLiked("7xy"))
        assertEquals(1, AalapLibrary.likedAppIds().size)
    }

    @Test fun storedLikeAndroidDoes() {
        AalapLibrary.setLiked(a, true)
        val o = Json.parseToJsonElement(Kv.named("aalap_likes").getString("songs", null)!!).jsonArray[0].jsonObject
        assertEquals("4ry", o["sid"]!!.jsonPrimitive.content)
        assertEquals("Pritam, Arijit Singh", o["singer"]!!.jsonPrimitive.content)
        assertEquals("spotify:track:4ry|Kesariya Pritam, Arijit Singh", o["url"]!!.jsonPrimitive.content)
        assertEquals(268000, o["dur"]!!.jsonPrimitive.content.toInt())
    }

    @Test fun playlistsCreateAddMoveRenameDelete() {
        val id = AalapLibrary.createPlaylist("Road trip", a)
        assertTrue(AalapLibrary.isLocalPlaylist(id))
        assertTrue(AalapLibrary.addToPlaylist(id, b))
        assertFalse(AalapLibrary.addToPlaylist(id, b), "a song is in a playlist once")
        AalapLibrary.moveInPlaylist(id, 1, 0)
        assertEquals(listOf("7xy", "4ry"), AalapLibrary.playlist(id)!!.tracks.map { it.id })
        AalapLibrary.removeFromPlaylist(id, "7xy")
        AalapLibrary.renamePlaylist(id, "  Drive  ")
        assertEquals("Drive", AalapLibrary.playlist(id)!!.name)
        assertEquals(listOf("4ry"), AalapLibrary.playlist(id)!!.tracks.map { it.id })
        val second = AalapLibrary.createPlaylist("", null)
        assertEquals(listOf(second, id), AalapLibrary.playlists().map { it.id }, "newest first")
        assertEquals("My playlist", AalapLibrary.playlist(second)!!.name)
        AalapLibrary.deletePlaylist(id)
        assertEquals(listOf(second), AalapLibrary.playlists().map { it.id })
    }

    @Test fun songWithoutSpotifyCopyKeepsItsId() {
        // A pick only YouTube Music suggested: "aalap:<app id>", stored with an empty sid like Android.
        val yt = AalapTrack("aalap:12345", "Ishq Bulaava", "Sanam Puri", "", "https://lh3/x", 240000, false)
        AalapLibrary.setLiked(yt, true)
        val stored = Json.parseToJsonElement(Kv.named("aalap_likes").getString("songs", null)!!).jsonArray[0].jsonObject
        assertEquals("", stored["sid"]!!.jsonPrimitive.content)
        assertEquals(12345, stored["id"]!!.jsonPrimitive.content.toInt())
        assertEquals("aalap:12345", AalapLibrary.likes().single().id)
        assertTrue(12345 in AalapLibrary.likedAppIds())
    }

    @Test fun ids() {
        assertTrue(AalapCore.isSpotifyId("4cOdK2wGLETKBW3PvgPWqT"))
        assertFalse(AalapCore.isSpotifyId("aalap:12345"))
        assertEquals(12345, AalapCore.appIdOf("aalap:12345"))
        assertEquals("track:4ry".hashCode() and 0x7fffffff, AalapCore.appIdOf("4ry"))
        assertEquals("aalap:9", AalapCore.trackIdOf("", 9))
        assertEquals("4ry", AalapCore.trackIdOf("4ry", 9))
    }
}
