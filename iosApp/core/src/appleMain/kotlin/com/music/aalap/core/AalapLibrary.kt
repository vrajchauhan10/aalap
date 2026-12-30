package com.music.aalap.core

import com.music.aalap.Kv
import com.music.aalap.nowMs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/** One playlist you made in Aalap on the iPhone. */
data class AalapPlaylist(val id: String, val name: String, val createdAt: Long, val tracks: List<AalapTrack>)

/**
 * Your likes and the playlists you make in Aalap, kept on the iPhone with no account needed, as on
 * Android. Same files and JSON as Android's `AalapLikes` ("aalap_likes"/"songs") and `AalapPlaylists`
 * ("aalap_playlists"/"list"), so a later Google sync or backup reads both phones the same way.
 */
object AalapLibrary {
    private const val PREFIX = "aalap-pl:"
    private val json = Json { ignoreUnknownKeys = true }

    internal fun songJson(t: AalapTrack) = buildJsonObject {
        // A song with no Spotify copy keeps an empty "sid", as on Android; its "id" brings it back.
        val sid = AalapCore.spotifyIdOf(t.id)
        put("id", AalapCore.appIdOf(t.id)); put("title", t.title); put("album", t.album)
        put("singer", t.artists); put("cover", t.imageUrl); put("url", com.music.aalap.PlayQuery.build(sid, t.title, t.artists))
        put("sid", sid); put("explicit", t.explicit); put("dur", t.durationMs.toInt())
    }

    internal fun track(o: JsonObject): AalapTrack? {
        val appId = o["id"]?.jsonPrimitive?.content?.toIntOrNull()
        val sid = o["sid"]?.jsonPrimitive?.content.orEmpty()
        if (sid.isBlank() && appId == null) return null
        return AalapTrack(
            AalapCore.trackIdOf(sid, appId ?: 0), o["title"]?.jsonPrimitive?.content.orEmpty(), o["singer"]?.jsonPrimitive?.content.orEmpty(),
            o["album"]?.jsonPrimitive?.content.orEmpty(), o["cover"]?.jsonPrimitive?.content.orEmpty(),
            (o["dur"]?.jsonPrimitive?.int ?: 0).toLong(), o["explicit"]?.jsonPrimitive?.boolean ?: false,
        )
    }

    private fun read(file: String, key: String): JsonArray = runCatching {
        json.parseToJsonElement(Kv.named(file).getString(key, null) ?: "[]").jsonArray
    }.getOrDefault(JsonArray(emptyList()))

    // MARK: Likes (newest first)

    fun likes(): List<AalapTrack> = read("aalap_likes", "songs").mapNotNull { track(it.jsonObject) }

    fun isLiked(id: String): Boolean = likes().any { it.id == id }

    /** Likes or unlikes [t]; returns whether it is liked now. */
    fun setLiked(t: AalapTrack, liked: Boolean): Boolean {
        val rest = likes().filterNot { it.id == t.id }
        saveLikes(if (liked) listOf(t) + rest else rest)
        return liked
    }

    private fun saveLikes(list: List<AalapTrack>) {
        likedIdsCache = null
        Kv.named("aalap_likes").putString("songs", buildJsonArray { list.forEach { add(songJson(it)) } }.toString())
    }

    /** The engine asks about every candidate song: kept in memory, cleared when likes change. */
    private var likedIdsCache: Set<Int>? = null

    /** Liked songs as app ids, for the taste engine (liked songs weigh more, as on Android). */
    internal fun likedAppIds(): Set<Int> =
        likedIdsCache ?: likes().mapTo(HashSet()) { AalapCore.appIdOf(it.id) }.also { likedIdsCache = it }

    // MARK: Playlists (newest first)

    fun playlists(): List<AalapPlaylist> = read("aalap_playlists", "list").mapNotNull { e ->
        val o = e.jsonObject
        val id = o["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
        AalapPlaylist(
            id, o["name"]?.jsonPrimitive?.content.orEmpty(), o["created"]?.jsonPrimitive?.long ?: 0L,
            (o["songs"] as? JsonArray).orEmpty().mapNotNull { track(it.jsonObject) },
        )
    }

    fun playlist(id: String): AalapPlaylist? = playlists().firstOrNull { it.id == id }

    fun isLocalPlaylist(id: String) = id.startsWith(PREFIX)

    private fun savePlaylists(list: List<AalapPlaylist>) = Kv.named("aalap_playlists").putString("list", buildJsonArray {
        list.forEach { p ->
            add(buildJsonObject {
                put("id", p.id); put("name", p.name); put("created", p.createdAt)
                put("songs", buildJsonArray { p.tracks.forEach { add(songJson(it)) } })
            })
        }
    }.toString())

    /** Makes a playlist (on top), with [first] in it if given; returns its id. */
    fun createPlaylist(name: String, first: AalapTrack?): String {
        val id = PREFIX + kotlin.random.Random.nextLong().toULong().toString(16) + nowMs().toString(16)
        savePlaylists(listOf(AalapPlaylist(id, name.trim().ifBlank { "My playlist" }, nowMs(), listOfNotNull(first))) + playlists())
        return id
    }

    /** Adds [t] to the playlist; false when it was already there. */
    fun addToPlaylist(id: String, t: AalapTrack): Boolean {
        val all = playlists()
        if (all.firstOrNull { it.id == id }?.tracks?.any { it.id == t.id } != false) return false
        savePlaylists(all.map { if (it.id == id) it.copy(tracks = it.tracks + t) else it })
        return true
    }

    fun removeFromPlaylist(id: String, trackId: String) =
        savePlaylists(playlists().map { if (it.id == id) it.copy(tracks = it.tracks.filterNot { s -> s.id == trackId }) else it })

    fun moveInPlaylist(id: String, from: Int, to: Int) = savePlaylists(playlists().map { p ->
        if (p.id != id || from !in p.tracks.indices) p else {
            val l = p.tracks.toMutableList(); val t = l.removeAt(from); l.add(to.coerceIn(0, l.size), t); p.copy(tracks = l)
        }
    })

    fun renamePlaylist(id: String, name: String) =
        savePlaylists(playlists().map { if (it.id == id) it.copy(name = name.trim().ifBlank { it.name }) else it })

    fun deletePlaylist(id: String) = savePlaylists(playlists().filterNot { it.id == id })
}
