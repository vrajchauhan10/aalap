package com.music.aalap.core

import com.metrolist.spotify.Spotify
import com.metrolist.spotify.SpotifyAuth
import com.metrolist.spotify.models.SpotifyHomeFeedItem
import com.metrolist.spotify.models.SpotifyImage
import com.metrolist.spotify.models.SpotifyTrack
import com.music.aalap.core.Web.s
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.cancellation.CancellationException

/** A song, as the iOS screens show and play it. */
data class AalapTrack(
    val id: String,
    val title: String,
    val artists: String,
    val album: String,
    val imageUrl: String,
    val durationMs: Long,
    val explicit: Boolean,
    /** The first credited artist's id, for "Go to artist" (empty when unknown). */
    val artistId: String = "",
)

/** Something that opens to a list of songs: a playlist, album, artist, or Liked Songs. */
data class AalapCollection(
    val id: String,
    /** "playlist", "album", "artist" or "liked". */
    val kind: String,
    val title: String,
    val subtitle: String,
    val imageUrl: String,
)

data class AalapSection(val title: String, val items: List<AalapCollection>)

data class AalapSearch(val tracks: List<AalapTrack>, val collections: List<AalapCollection>)

data class AalapStream(val url: String, val kbps: Int)

/**
 * The iOS app's door into the shared Kotlin code: Spotify (metadata, your library) and the
 * audio source. Plain types only, and nothing throws to Swift: failures come back as empty
 * lists / null, with [lastError] saying why.
 *
 * Mirrors Android's SpotifyTokenProvider: your sp_dc cookie is exchanged for a short-lived
 * web token, refreshed a minute before it expires; without an account, a signed-out token
 * still gives search, playlists, albums and artists.
 */
object AalapCore {
    private val mutex = Mutex()
    private var spDc: String = ""
    private var expiresAtMs = 0L
    private var anonymous = false

    /** The last failure, for a short message on screen. */
    var lastError: String? = null
        private set

    /** Spotify's login page; the app watches it for the sp_dc cookie. */
    val spotifyLoginUrl: String = SpotifyAuth.LOGIN_URL

    /** Streaming quality cap (320 / 160 / 96 kbps), from Settings. */
    var maxKbps: Int = 320

    fun isLoggedIn(): Boolean = spDc.isNotBlank()

    /** Sets (or clears, with "") the Spotify login cookie. The app keeps it in the Keychain. */
    fun setSpotifyCookie(cookie: String) {
        spDc = cookie.trim()
        Spotify.accessToken = null
        expiresAtMs = 0L
    }

    private suspend fun ensureToken(): Boolean = mutex.withLock {
        val now = com.music.aalap.nowMs()
        val wantAccount = spDc.isNotBlank()
        if (Spotify.accessToken != null && now < expiresAtMs - 60_000 && anonymous != wantAccount) return@withLock true
        val r = if (wantAccount) SpotifyAuth.fetchAccessToken(spDc) else SpotifyAuth.fetchAnonymousToken()
        r.fold(
            onSuccess = {
                Spotify.accessToken = it.accessToken
                expiresAtMs = it.accessTokenExpirationTimestampMs
                anonymous = !wantAccount
                true
            },
            onFailure = { lastError = it.message; false },
        )
    }

    /** Runs a Spotify call with a fresh token, turning any failure into [fallback]. */
    private suspend fun <T> call(fallback: T, block: suspend () -> T): T {
        if (!ensureToken()) return fallback
        return try {
            block().also { lastError = null }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            lastError = e.message ?: e::class.simpleName
            fallback
        }
    }

    // ── Spotify → plain types ────────────────────────────────────────────

    private fun List<SpotifyImage>.best(): String =
        (filter { (it.width ?: 0) in 250..700 }.minByOrNull { it.width ?: 0 } ?: firstOrNull())?.url.orEmpty()

    private fun SpotifyTrack.plain(albumImage: String = ""): AalapTrack = AalapTrack(
        id = id,
        title = name,
        artists = artists.joinToString(", ") { it.name },
        album = album?.name.orEmpty(),
        imageUrl = album?.images?.best()?.ifBlank { null } ?: albumImage,
        durationMs = durationMs.toLong(),
        explicit = explicit,
        artistId = artists.firstOrNull()?.id.orEmpty(),
    )

    private fun tracks(list: List<SpotifyTrack?>, albumImage: String = "") =
        list.filterNotNull().filter { it.id.isNotBlank() && !it.isLocal }.map { it.plain(albumImage) }

    // ── What the screens ask for ─────────────────────────────────────────

    suspend fun userName(): String? = if (!isLoggedIn()) null else call(null) { Spotify.me().getOrThrow().displayName }

    /** Home: your Spotify home feed (signed in), as rows of playlists / albums / artists. */
    suspend fun home(): List<AalapSection> = call(emptyList()) {
        Spotify.home(sectionItemsLimit = 12).getOrThrow().sections.mapNotNull { s ->
            val items = s.items.map { item ->
                when (item) {
                    is SpotifyHomeFeedItem.Playlist -> AalapCollection(item.id, "playlist", item.name, item.ownerName.orEmpty(), item.imageUrl.orEmpty())
                    is SpotifyHomeFeedItem.Album -> AalapCollection(item.id, "album", item.name, item.artists.joinToString(", ") { it.name }, item.imageUrl.orEmpty())
                    is SpotifyHomeFeedItem.Artist -> AalapCollection(item.id, "artist", item.name, "Artist", item.imageUrl.orEmpty())
                }
            }.filter { it.id.isNotBlank() }
            // Spotify-owned playlists are shown as Aalap's, as on Android.
                .map { if (it.subtitle == "Spotify") it.copy(subtitle = "Aalap") else it }
            if (items.isEmpty() || s.title.isNullOrBlank()) null else AalapSection(s.title!!, items)
        }
    }

    /** Library: Liked Songs first, then your playlists. */
    suspend fun library(): List<AalapCollection> = call(emptyList()) {
        val liked = AalapCollection("liked", "liked", "Liked Songs", "Your likes", "")
        val lists = Spotify.myPlaylists(limit = 50).getOrThrow().items.map {
            val owner = it.owner?.displayName.orEmpty().let { o -> if (o == "Spotify") "Aalap" else o }
            AalapCollection(it.id, "playlist", it.name, listOf(owner, it.tracks?.total?.let { n -> "$n songs" }).filterNotNull().filter { s -> s.isNotBlank() }.joinToString(" · "), it.images.best())
        }
        // Saved albums and followed artists, as on Android's Library (best effort: a failure
        // here shouldn't hide your playlists).
        val albums = runCatching { Spotify.myAlbums(limit = 50).getOrThrow().items }.getOrDefault(emptyList())
            .map { AalapCollection(it.id, "album", it.name, "Album · " + it.artists.joinToString(", ") { a -> a.name }, it.images.best()) }
        val artists = runCatching { Spotify.myArtists(limit = 50).getOrThrow().items }.getOrDefault(emptyList())
            .map { AalapCollection(it.id, "artist", it.name, "Artist", it.images.best()) }
        listOf(liked) + lists + albums + artists
    }

    /** The songs inside a collection, in order. */
    suspend fun open(c: AalapCollection): List<AalapTrack> = call(emptyList()) {
        when (c.kind) {
            "liked" -> {
                val out = mutableListOf<AalapTrack>()
                var offset = 0
                while (offset < 500) {
                    val page = Spotify.likedSongs(limit = 50, offset = offset).getOrThrow()
                    out += tracks(page.items.map { it.track })
                    if (page.items.size < 50) break
                    offset += 50
                }
                likedIds.clear(); likedIds += out.map { it.id }; likedLoaded = true
                out
            }
            "playlist" -> {
                val out = mutableListOf<AalapTrack>()
                var offset = 0
                while (offset < 1000) {
                    val page = Spotify.playlistTracks(c.id, limit = 100, offset = offset).getOrThrow()
                    out += tracks(page.items.map { it.track })
                    if (page.items.size < 100) break
                    offset += 100
                }
                out
            }
            "album" -> {
                val a = Spotify.album(c.id).getOrThrow()
                tracks(a.tracks?.items.orEmpty(), a.images.best().ifBlank { c.imageUrl })
            }
            "artist" -> tracks(Spotify.artistTopTracks(c.id).getOrThrow().tracks)
            else -> emptyList()
        }
    }

    // ── Likes, playlists, lyrics, artists, song videos, updates ──────────

    private val likedIds = mutableSetOf<String>()
    private var likedLoaded = false

    /** True when [trackId] is in your Liked Songs (loaded once, then kept up to date here). */
    suspend fun isLiked(trackId: String): Boolean {
        if (!isLoggedIn()) return false
        if (!likedLoaded) open(AalapCollection("liked", "liked", "Liked Songs", "", ""))
        return trackId in likedIds
    }

    /** Likes or unlikes [track] on Spotify; returns the new state (unchanged on failure). */
    suspend fun setLiked(track: AalapTrack, liked: Boolean): Boolean = call(!liked) {
        val uri = listOf("spotify:track:${track.id}")
        if (liked) Spotify.addToLibrary(uri).getOrThrow() else Spotify.removeFromLibrary(uri).getOrThrow()
        if (liked) likedIds += track.id else likedIds -= track.id
        liked
    }

    /** Your own playlists (the ones you can add songs to). */
    suspend fun editablePlaylists(): List<AalapCollection> = call(emptyList()) {
        val me = Spotify.me().getOrThrow().id
        Spotify.myPlaylists(limit = 50).getOrThrow().items
            .filter { it.owner?.id == me || it.collaborative }
            .map { AalapCollection(it.id, "playlist", it.name, "${it.tracks?.total ?: 0} songs", it.images.best()) }
    }

    suspend fun addToPlaylist(playlistId: String, track: AalapTrack): Boolean = call(false) {
        Spotify.addTracksToPlaylist(playlistId, listOf("spotify:track:${track.id}")).getOrThrow()
        true
    }

    /** Makes a new playlist (with [track] in it, when given). */
    suspend fun createPlaylist(name: String, track: AalapTrack?): AalapCollection? = call(null) {
        val p = Spotify.createPlaylist(name).getOrThrow()
        if (track != null) Spotify.addTracksToPlaylist(p.id, listOf("spotify:track:${track.id}")).getOrThrow()
        AalapCollection(p.id, "playlist", p.name, "Your playlist", p.images.best())
    }

    /** Whether [playlistId] is one of yours (or collaborative), so it can be edited. */
    suspend fun canEdit(playlistId: String): Boolean = editablePlaylists().any { it.id == playlistId }

    suspend fun renamePlaylist(playlistId: String, name: String): Boolean = call(false) {
        Spotify.editPlaylistAttributes(playlistId, newName = name.trim()).getOrThrow()
        true
    }

    /** The playlist's items as (track id, playlist-scoped uid): what Spotify's edit calls need. */
    private suspend fun playlistItems(playlistId: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        var offset = 0
        while (offset < 1000) {
            val page = Spotify.playlistTracks(playlistId, limit = 100, offset = offset).getOrThrow()
            page.items.forEach { i -> val id = i.track?.id; val uid = i.uid; if (id != null && uid != null) out += id to uid }
            if (page.items.size < 100) break
            offset += 100
        }
        return out
    }

    suspend fun removeFromPlaylist(playlistId: String, trackId: String): Boolean = call(false) {
        val uids = playlistItems(playlistId).filter { it.first == trackId }.map { it.second }
        if (uids.isEmpty()) return@call false
        Spotify.removeTracksFromPlaylist(playlistId, uids.map { Spotify.PlaylistItemRef("spotify:track:$trackId", it) }).getOrThrow()
        true
    }

    /** Moves [trackId] to just before [beforeTrackId] (the end when null). */
    suspend fun moveInPlaylist(playlistId: String, trackId: String, beforeTrackId: String?): Boolean = call(false) {
        val items = playlistItems(playlistId)
        val uid = items.firstOrNull { it.first == trackId }?.second ?: return@call false
        val before = beforeTrackId?.let { b -> items.firstOrNull { it.first == b }?.second }
        Spotify.moveItemsInPlaylist(playlistId, listOf(uid), before).getOrThrow()
        true
    }

    /** Lyrics: Spotify's own (signed in) first, then LRCLIB — the same order as Android. */
    suspend fun lyrics(track: AalapTrack): AalapLyrics? {
        if (isLoggedIn()) {
            call(null) { Spotify.lyrics(track.id).getOrNull() }?.takeIf { it.lines.isNotEmpty() }?.let { l ->
                return AalapLyrics(l.synced, l.lines.map { AalapLyricLine(it.startMs, it.words) }, "Spotify")
            }
        }
        return try {
            Lrclib.find(track.title, track.artists, track.album, (track.durationMs / 1000).toInt())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        }
    }

    /** An artist's page: popular songs, releases and similar artists. */
    suspend fun artist(id: String): AalapArtistPage? = call(null) {
        val o = Spotify.artistOverview(id).getOrThrow()
        AalapArtistPage(
            id = id,
            name = o.name,
            imageUrl = o.avatarImages.best().ifBlank { o.headerImages.best() },
            monthlyListeners = o.monthlyListeners ?: 0,
            biography = o.biography.orEmpty().replace(Regex("<[^>]+>"), "").let { SaavnResolver.clean(it) },
            topTracks = tracks(o.topTracks.map { it.track }),
            releases = (o.popularReleases + o.appearsOn).distinctBy { it.id }.map {
                AalapCollection(it.id, "album", it.name, listOfNotNull(it.albumType?.lowercase()?.replaceFirstChar { c -> c.uppercase() }, it.releaseDate?.take(4)).joinToString(" · "), it.images.best())
            },
            related = o.relatedArtists.map { AalapCollection(it.id, "artist", it.name, "Artist", it.images.best()) },
        )
    }

    /** The song's short looping video (Spotify Canvas), or null. */
    suspend fun songVideo(track: AalapTrack): String? = call(null) { Spotify.canvasUrl(track.id) }

    /**
     * A newer iOS build in Aalap's GitHub releases (the same place Android updates come
     * from): a release with an `Aalap-<version>.ipa` file, newer than [currentVersion].
     */
    suspend fun checkForUpdate(currentVersion: String): AalapUpdate? = try {
        with(Web) {
            val o = getJson("https://api.github.com/repos/$UPDATE_REPO/releases/latest", "Aalap-iOS") as? JsonObject ?: return null
            val version = o.s("tag_name")?.removePrefix("v") ?: return null
            if (!isNewer(version, currentVersion)) return null
            val ipa = (o["assets"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                .firstOrNull { it.s("name") == "Aalap-$version.ipa" }?.s("browser_download_url")
                ?.takeIf { it.startsWith("https://github.com/$UPDATE_REPO/releases/") } ?: return null
            AalapUpdate(version, o.s("body").orEmpty().take(600), ipa, o.s("html_url") ?: "https://github.com/$UPDATE_REPO/releases/latest")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        null
    }

    const val UPDATE_REPO = "vrajchauhan10/aalap"

    /** "9.10.0" > "9.9.2": compares numbers part by part. */
    fun isNewer(candidate: String, current: String): Boolean {
        val a = candidate.split('.').map { it.toIntOrNull() ?: 0 }
        val b = current.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    suspend fun search(query: String): AalapSearch = call(AalapSearch(emptyList(), emptyList())) {
        if (query.isBlank()) return@call AalapSearch(emptyList(), emptyList())
        val r = Spotify.search(query, types = listOf("track", "artist", "album", "playlist"), limit = 20).getOrThrow()
        val artists = r.artists?.items.orEmpty().take(3).map { AalapCollection(it.id, "artist", it.name, "Artist", it.images.best()) }
        val albums = r.albums?.items.orEmpty().take(6).map { AalapCollection(it.id, "album", it.name, it.artists.joinToString(", ") { a -> a.name }, it.images.best()) }
        val lists = r.playlists?.items.orEmpty().filterNotNull().take(6).map { AalapCollection(it.id, "playlist", it.name, it.owner?.displayName.orEmpty().let { o -> if (o == "Spotify") "Aalap" else o }, it.images.best()) }
        AalapSearch(tracks(r.tracks?.items.orEmpty()), artists + albums + lists)
    }

    /** What to play after [track] when the queue runs out (Spotify's song radio). */
    suspend fun upNext(track: AalapTrack): List<AalapTrack> = call(emptyList()) {
        tracks(Spotify.trackRadio(track.id, limit = 30).getOrThrow()).filter { it.id != track.id }
    }

    /**
     * A playable audio link for [track]: JioSaavn (AAC, up to 320 kbps), strict match first,
     * then the looser one; then Gaana (HLS); then, when [YouTubeStream.enabled], YouTube (m4a ~128 kbps).
     * Null when neither does.
     */
    suspend fun stream(track: AalapTrack): AalapStream? = try {
        val sec = (track.durationMs / 1000).toInt()
        (SaavnResolver.resolve(track.title, track.artists, sec, maxKbps = maxKbps)
            ?: SaavnResolver.resolve(track.title, track.artists, sec, relaxed = true, maxKbps = maxKbps))
            ?.let { AalapStream(it.url, it.kbps) }
            ?: GaanaSource.resolve(track.title, track.artists, sec)?.let { AalapStream(it, 128) }
            ?: (if (YouTubeStream.enabled) youTubeStream(track) else null)
            .also { if (it == null) lastError = "Not found on the music source" }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        lastError = e.message
        null
    }

    private suspend fun youTubeStream(track: AalapTrack): AalapStream? {
        return YouTubeStream.resolve(track.title, track.artists, track.durationMs)?.let { AalapStream(it.url, it.bitrate / 1000) }
    }

    // ── The recommendation engine (shared with Android) ───────────────────

    private fun appIdOf(spotifyId: String): Int = ("track:$spotifyId".hashCode() and 0x7fffffff)

    internal fun modelOf(t: AalapTrack) = t.model()

    private fun AalapTrack.model() = com.music.aalap.data.entity.SongsModel(
        id = appIdOf(id), title = title, album = album, singer = artists, coverUri = imageUrl,
        url = com.music.aalap.PlayQuery.build(id, title, artists), spotifyTrackId = id, explicit = explicit,
        durationMs = durationMs.toInt(),
    )

    private fun SpotifyTrack.candidate() = com.music.aalap.data.recommendation.engine.Candidate(
        title = name, artists = artists.joinToString(", ") { it.name }, durationSec = durationMs / 1000,
        album = album?.name.orEmpty(), cover = album?.images?.best().orEmpty(), isrc = isrc.orEmpty(),
        spotifyId = id, explicit = explicit,
    )

    /** Spotify's radio after a track (its real queue), else its recommender. As engine candidates. */
    internal suspend fun radioCandidates(spotifyId: String): List<com.music.aalap.data.recommendation.engine.Candidate> =
        call(emptyList()) {
            val radio = Spotify.trackRadio(spotifyId).getOrNull()?.filter { it.id != spotifyId }?.takeIf { it.isNotEmpty() }
                ?: Spotify.recommendedTracks(spotifyId).getOrNull().orEmpty()
            radio.filter { it.id.isNotBlank() && !it.isLocal }.map { it.candidate() }
        }

    internal suspend fun findTrack(c: com.music.aalap.data.recommendation.engine.Candidate): com.music.aalap.data.recommendation.engine.Candidate? =
        call(null) {
            val q = "${c.title} ${c.artists.substringBefore(",")}".trim()
            Spotify.search(q, listOf("track"), limit = 8).getOrNull()?.tracks?.items.orEmpty().map { it.candidate() }
                .firstOrNull { com.music.aalap.data.recommendation.engine.SongMatcher.sameSong(it, c.copy(spotifyId = "")) }
        }

    internal suspend fun searchCandidate(query: String): com.music.aalap.data.recommendation.engine.Candidate? =
        if (query.isBlank()) null else call(null) {
            Spotify.search(query, listOf("track"), limit = 1).getOrNull()?.tracks?.items?.firstOrNull()?.candidate()
        }

    internal suspend fun artistTopCandidates(name: String): List<com.music.aalap.data.recommendation.engine.Candidate> =
        if (name.isBlank()) emptyList() else call(emptyList()) {
            val artist = Spotify.search(name, listOf("artist"), limit = 3).getOrNull()?.artists?.items?.firstOrNull()
                ?: return@call emptyList()
            Spotify.artistTopTracks(artist.id).getOrNull()?.tracks.orEmpty().map { it.candidate() }
        }

    /**
     * The next [count] songs after [seed], chosen by the same engine as Android: what Spotify plays
     * next, ranked by your taste, the feel and pace of the session, your languages and habits,
     * skipping [excludeIds] (Spotify track ids already in the queue). Empty when nothing came back.
     */
    suspend fun smartNext(seed: AalapTrack, count: Int = 10, excludeIds: List<String> = emptyList()): List<AalapTrack> = try {
        com.music.aalap.data.recommendation.engine.QueueEngine
            .queueSongs(null, seed.model(), count, excludeIds.map(::appIdOf).toSet())
            .toList()
            .filter { it.spotifyTrackId.isNotBlank() }
            .map { AalapTrack(it.spotifyTrackId, it.title, it.singer, it.album, it.coverUri, it.durationMs.toLong(), it.explicit) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        lastError = e.message
        emptyList()
    }

    /**
     * Logs that [t] just started playing: the plays, skips and habits the taste is built from, in the
     * same on-device learning database and rules as Android. Never throws; work happens in the background.
     */
    fun recordPlay(t: AalapTrack) {
        com.music.aalap.data.recommendation.engine.QueueEngine.onPlay(null, t.model())
    }
}
