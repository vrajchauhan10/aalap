package com.music.aalap.data.local

import android.content.Context
import com.music.aalap.data.entity.LibraryEntry
import com.music.aalap.data.entity.SongsModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Playlists you make in Aalap. They live on the phone and can hold any song, from
 * Spotify or YouTube Music alike, so they work across the whole unified library.
 */
object AalapPlaylists {
    private const val PREF = "aalap_playlists"
    const val PREFIX = "aalap-pl:"

    data class Playlist(val id: String, val name: String, val createdAt: Long, val songs: List<SongsModel>)

    /** Bumped on every change, so screens showing playlists refresh. */
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version

    fun isLocal(id: String) = id.startsWith(PREFIX)

    /** Re-read after the stored playlists changed underneath (switching user). */
    fun reload() { _version.value++ }

    private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    internal fun toJson(s: SongsModel) = JSONObject().apply {
        put("id", s.id); put("title", s.title); put("album", s.album); put("singer", s.singer); put("cover", s.coverUri)
        put("url", s.url); put("sid", s.spotifyTrackId); put("explicit", s.explicit); put("dur", s.durationMs)
    }

    internal fun toSong(o: JSONObject) = SongsModel(
        o.getInt("id"), o.optString("title"), o.optString("album"), o.optString("singer"), o.optString("cover"),
        o.optString("url"), o.optString("sid"), o.optBoolean("explicit"), o.optInt("dur"),
    )

    @Synchronized
    fun all(c: Context): List<Playlist> = runCatching {
        val a = JSONArray(prefs(c).getString("list", "[]"))
        (0 until a.length()).map { i ->
            a.getJSONObject(i).let { o ->
                val s = o.optJSONArray("songs") ?: JSONArray()
                Playlist(o.getString("id"), o.optString("name"), o.optLong("created"), (0 until s.length()).map { toSong(s.getJSONObject(it)) })
            }
        }
    }.getOrDefault(emptyList())

    fun get(c: Context, id: String): Playlist? = all(c).firstOrNull { it.id == id }

    /** Playlists brought by your Google sign-in: saved without being noted as a change you made. */
    internal fun replaceFromCloud(c: Context, list: List<Playlist>) = write(c, list)

    @Synchronized
    private fun save(c: Context, list: List<Playlist>) {
        val before = all(c)
        write(c, list)
        com.music.aalap.data.cloud.CloudLibrary.playlistsChanged(c, before, list)
    }

    @Synchronized
    private fun write(c: Context, list: List<Playlist>) {
        val a = JSONArray()
        list.forEach { p ->
            a.put(JSONObject().apply {
                put("id", p.id); put("name", p.name); put("created", p.createdAt)
                put("songs", JSONArray().also { s -> p.songs.forEach { s.put(toJson(it)) } })
            })
        }
        prefs(c).edit().putString("list", a.toString()).commit()
        _version.value++
    }

    /** Creates a playlist (newest first) and returns its id. */
    fun create(c: Context, name: String, first: SongsModel? = null): String {
        val id = PREFIX + java.util.UUID.randomUUID()
        save(c, listOf(Playlist(id, name.trim().ifBlank { "My playlist" }, System.currentTimeMillis(), listOfNotNull(first))) + all(c))
        return id
    }

    fun rename(c: Context, id: String, name: String) =
        save(c, all(c).map { if (it.id == id) it.copy(name = name.trim().ifBlank { it.name }) else it })

    fun delete(c: Context, id: String) = save(c, all(c).filterNot { it.id == id })

    fun contains(c: Context, id: String, song: SongsModel) = get(c, id)?.songs?.any { it.id == song.id } == true

    fun add(c: Context, id: String, song: SongsModel) =
        save(c, all(c).map { if (it.id == id && it.songs.none { s -> s.id == song.id }) it.copy(songs = it.songs + song) else it })

    fun remove(c: Context, id: String, songId: Int) =
        save(c, all(c).map { if (it.id == id) it.copy(songs = it.songs.filterNot { s -> s.id == songId }) else it })

    /** Replaces a playlist's songs (and name), e.g. a Blend's daily refresh. */
    fun replaceSongs(c: Context, id: String, songs: List<SongsModel>, name: String? = null) =
        save(c, all(c).map { if (it.id == id) it.copy(songs = songs.distinctBy { s -> s.id }, name = name ?: it.name) else it })

    fun toggle(c: Context, id: String, song: SongsModel) = if (contains(c, id, song)) remove(c, id, song.id) else add(c, id, song)

    fun asLibraryEntries(c: Context): List<LibraryEntry> = all(c).map { p ->
        LibraryEntry(
            spotifyId = p.id,
            name = p.name,
            subtitle = "${p.songs.size} ${if (p.songs.size == 1) "song" else "songs"} · You",
            coverUri = p.songs.firstOrNull()?.coverUri.orEmpty(),
            isPlaylist = true,
        )
    }
}
