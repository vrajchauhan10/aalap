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

/** An audio link, its bitrate, and which service it's from (shown on the player, as on Android). */
data class AalapStream(val url: String, val kbps: Int, val source: String = "")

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
    /** The backup sources can be switched off, as on Android's "Connect your music" page. */
    var saavnOn: Boolean = true
    var gaanaOn: Boolean = true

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

    /** A cover at the size the full player needs (640 px on Spotify). Lists keep the small one. */
    fun coverHd(url: String): String = com.music.aalap.data.api.Covers.hd(url)

    /** The biggest copy (1500 px on Spotify; some old covers lack it, so keep [coverHd] as fallback). */
    fun coverFull(url: String): String = com.music.aalap.data.api.Covers.full(url)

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
        }.also { if (it.isNotEmpty()) saveHome(it) }
    }

    // Home's rows from last time, shown at once on opening while Spotify is asked again (Home was
    // empty until Spotify answered, which after days away meant a new login token first).
    private val homeStore get() = com.music.aalap.Kv.named("aalap_home")

    fun homeCached(): List<AalapSection> = runCatching {
        (kotlinx.serialization.json.Json.parseToJsonElement(homeStore.getString("rows") ?: "[]") as kotlinx.serialization.json.JsonArray).map { e ->
            val o = e as kotlinx.serialization.json.JsonObject
            AalapSection((o["t"] as kotlinx.serialization.json.JsonPrimitive).content,
                (o["i"] as kotlinx.serialization.json.JsonArray).map { it ->
                    val a = it as kotlinx.serialization.json.JsonArray
                    fun s(i: Int) = (a[i] as kotlinx.serialization.json.JsonPrimitive).content
                    AalapCollection(s(0), s(1), s(2), s(3), s(4))
                })
        }
    }.getOrDefault(emptyList())

    private fun saveHome(rows: List<AalapSection>) = homeStore.putString("rows", kotlinx.serialization.json.JsonArray(rows.map { r ->
        kotlinx.serialization.json.JsonObject(mapOf(
            "t" to kotlinx.serialization.json.JsonPrimitive(r.title),
            "i" to kotlinx.serialization.json.JsonArray(r.items.map { c ->
                kotlinx.serialization.json.JsonArray(listOf(c.id, c.kind, c.title, c.subtitle, c.imageUrl).map { kotlinx.serialization.json.JsonPrimitive(it) })
            }),
        ))
    }).toString())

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
        if (!isLoggedIn() || !isSpotifyId(trackId)) return false
        if (!likedLoaded) open(AalapCollection("liked", "liked", "Liked Songs", "", ""))
        return trackId in likedIds
    }

    /** Likes or unlikes [track] on Spotify; returns the new state (unchanged on failure). */
    suspend fun setLiked(track: AalapTrack, liked: Boolean): Boolean = if (!isSpotifyId(track.id)) !liked else call(!liked) {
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

    suspend fun addToPlaylist(playlistId: String, track: AalapTrack): Boolean = if (!isSpotifyId(track.id)) false else call(false) {
        Spotify.addTracksToPlaylist(playlistId, listOf("spotify:track:${track.id}")).getOrThrow()
        true
    }

    /** Makes a new playlist (with [track] in it, when given). */
    suspend fun createPlaylist(name: String, track: AalapTrack?): AalapCollection? = call(null) {
        val p = Spotify.createPlaylist(name).getOrThrow()
        if (track != null && isSpotifyId(track.id)) Spotify.addTracksToPlaylist(p.id, listOf("spotify:track:${track.id}")).getOrThrow()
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
        if (isLoggedIn() && isSpotifyId(track.id)) {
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
    suspend fun songVideo(track: AalapTrack): String? = if (!isSpotifyId(track.id)) null else call(null) { Spotify.canvasUrl(track.id) }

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

    /**
     * The Spotify id of the artist called [name] (the first credited one), for "Go to artist" on songs
     * that came without it (the engine's picks and songs saved before artist ids were kept).
     */
    suspend fun artistIdByName(name: String): String? {
        val first = name.split(",", "&").firstOrNull()?.trim().orEmpty()
        if (first.isBlank()) return null
        return call(null) {
            val hits = Spotify.search(first, listOf("artist"), limit = 5).getOrThrow().artists?.items.orEmpty()
            (hits.firstOrNull { it.name.equals(first, ignoreCase = true) } ?: hits.firstOrNull())?.id
        }
    }

    /** What to play after [track] when the queue runs out (Spotify's song radio). */
    suspend fun upNext(track: AalapTrack): List<AalapTrack> = if (!isSpotifyId(track.id)) emptyList() else call(emptyList()) {
        // The engine's own picks already leave out what you blocked; this fallback has to as well.
        com.music.aalap.data.recommendation.engine.Feedback.keepBy(null,
            tracks(Spotify.trackRadio(track.id, limit = 30).getOrThrow()).filter { it.id != track.id }) { it.model() }
    }

    /**
     * A playable audio link for [track], in Android's order: JioSaavn when it has the exact song
     * (AAC up to 320 kbps, the label's own upload), then YouTube (m4a ~130 kbps; the exact video
     * when YouTube Music suggested the song), then Gaana (HLS), then a looser JioSaavn match.
     * Null when none has it.
     */
    suspend fun stream(track: AalapTrack): AalapStream? = streamAvoiding(track, "")

    /**
     * Same as [stream] but without the source named [avoid] ("JioSaavn", "YouTube", "Gaana"): the
     * player asks again this way when the link it got wouldn't play (expired, blocked, wrong format).
     */
    suspend fun streamAvoiding(track: AalapTrack, avoid: String): AalapStream? = kotlinx.coroutines.withContext(streams) { try {
        val sec = (track.durationMs / 1000).toInt()
        val saavn = saavnOn && avoid != "JioSaavn"
        // Each source gets a limit of its own, so one that hangs can't hold the song for minutes.
        suspend fun <T> capped(ms: Long, find: suspend () -> T?): T? =
            try { kotlinx.coroutines.withTimeoutOrNull(ms) { find() } } catch (e: CancellationException) { throw e } catch (e: Throwable) { lastError = e.message; null }
        (if (saavn) capped(9_000) { SaavnResolver.resolve(track.title, track.artists, sec, maxKbps = maxKbps)?.let { AalapStream(it.url, it.kbps, "JioSaavn") } } else null)
            ?: (if (YouTubeStream.enabled && avoid != "YouTube") capped(20_000) { youTubeStream(track) } else null)
            ?: (if (gaanaOn && avoid != "Gaana") capped(10_000) { GaanaSource.resolve(track.title, track.artists, sec)?.let { AalapStream(it, 128, "Gaana") } } else null)
            ?: (if (saavn) capped(9_000) { SaavnResolver.resolve(track.title, track.artists, sec, relaxed = true, maxKbps = maxKbps)
                ?.let { AalapStream(it.url, it.kbps, "JioSaavn") } } else null)
            .also { if (it == null) lastError = "Not found on the music source" }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        lastError = e.message
        null
    } }

    /**
     * Where finding a song's audio and picking the next songs run: off the screen's thread (reading
     * big search answers and matching songs there made the cover and buttons stutter on every
     * change of song, 40–90 ms on an iPhone 11), and one job at a time, as on the main thread before,
     * so the sources' small caches are never touched by two at once.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val work = kotlinx.coroutines.Dispatchers.Default.limitedParallelism(1)

    /**
     * Finding audio has a lane of its own. It shared [work] with picking the next songs, which
     * takes up to ~4 s a song for 20 songs (much longer on a slow network after days away): the
     * song you tapped, and the next song's link, waited behind it, for minutes at worst. The two
     * share only YouTube's remembered-video list, which has its own lock.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val streams = kotlinx.coroutines.Dispatchers.Default.limitedParallelism(1)

    private suspend fun youTubeStream(track: AalapTrack): AalapStream? {
        val known = YouTubeStream.knownVideo(com.music.aalap.PlayQuery.build(spotifyIdOf(track.id), track.title, track.artists))
        val audio = known?.let { YouTubeStream.audioUrl(it) }
            ?: YouTubeStream.resolve(track.title, track.artists, track.durationMs)
        return audio?.let { AalapStream(it.url, it.bitrate / 1000, "YouTube") }
    }

    // ── The recommendation engine (shared with Android) ───────────────────

    /**
     * Songs the engine found only on YouTube Music (no Spotify copy) get the id "aalap:<number>",
     * the number being the app id Android gives the same song. They play by title and artist like
     * any other; Spotify-only extras (song video, Spotify likes and playlists) skip them.
     */
    private const val LOCAL_ID = "aalap:"

    /** A Spotify track id (22 letters and digits), not one of Aalap's own "aalap:" ids. */
    fun isSpotifyId(id: String): Boolean = id.isNotBlank() && ':' !in id

    /** The number the shared engine, likes and history know a song by (same formula as Android). */
    internal fun appIdOf(id: String): Int =
        id.removePrefix(LOCAL_ID).takeIf { id.startsWith(LOCAL_ID) }?.toIntOrNull()
            ?: ("track:$id".hashCode() and 0x7fffffff)

    internal fun spotifyIdOf(id: String): String = if (isSpotifyId(id)) id else ""

    /** The iPhone id for an engine song: its Spotify id, else "aalap:<app id>". */
    internal fun trackIdOf(spotifyId: String, appId: Int): String = spotifyId.ifBlank { "$LOCAL_ID$appId" }

    internal fun modelOf(t: AalapTrack) = t.model()

    private fun AalapTrack.model() = com.music.aalap.data.entity.SongsModel(
        id = appIdOf(id), title = title, album = album, singer = artists, coverUri = imageUrl,
        url = com.music.aalap.PlayQuery.build(spotifyIdOf(id), title, artists), spotifyTrackId = spotifyIdOf(id), explicit = explicit,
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
     * skipping [excludeIds] (the ids of songs already in the queue). Empty when nothing came back.
     */
    suspend fun smartNext(seed: AalapTrack, count: Int = 10, excludeIds: List<String> = emptyList()): List<AalapTrack> = try {
        com.music.aalap.data.recommendation.engine.QueueEngine
            .queueSongs(null, seed.model(), count, excludeIds.map(::appIdOf).toSet())
            .toList()
            // Songs only YouTube Music suggested (no Spotify copy) used to be dropped here, leaving the
            // iPhone with fewer and different picks than Android; they play by title and artist.
            .map { AalapTrack(trackIdOf(it.spotifyTrackId, it.id), it.title, it.singer, it.album, it.coverUri, it.durationMs.toLong(), it.explicit) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        lastError = e.message
        emptyList()
    }

    /**
     * Like [smartNext], but hands each song to [onSong] the moment the engine picks it, as Android's
     * queue does. The engine takes up to ~4 s per song, so waiting for all 20 left the iPhone's
     * "Up next" empty for about 40 s after starting a song (measured in the simulator). Returns how
     * many songs came.
     */
    suspend fun smartNextEach(seed: AalapTrack, count: Int, excludeIds: List<String>, onSong: (AalapTrack) -> Unit): Int =
        kotlinx.coroutines.withContext(work) { smartNextEachHere(seed, count, excludeIds, onSong) }

    private suspend fun smartNextEachHere(seed: AalapTrack, count: Int, excludeIds: List<String>, onSong: (AalapTrack) -> Unit): Int {
        var n = 0
        try {
            com.music.aalap.data.recommendation.engine.QueueEngine
                .queueSongs(null, seed.model(), count, excludeIds.map(::appIdOf).toSet())
                .collect {
                    n++
                    onSong(AalapTrack(trackIdOf(it.spotifyTrackId, it.id), it.title, it.singer, it.album, it.coverUri, it.durationMs.toLong(), it.explicit))
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            lastError = e.message
        }
        return n
    }

    /**
     * The player's steer buttons, as on Android: 0 calmer, 1 more energy, 2 same vibe, 3 something new,
     * -1 back to the usual mix. The next picks (`smartNext`) go that way for an hour or until you
     * choose a song yourself.
     */
    fun steer(kind: Int) {
        val all = com.music.aalap.data.recommendation.engine.Steer.entries
        com.music.aalap.data.recommendation.PlayContext.steerTo(all.getOrNull(kind))
    }

    /** Which steer button is on (-1: none). */
    fun currentSteer(): Int = com.music.aalap.data.recommendation.PlayContext.steer()?.ordinal ?: -1

    /** You chose [t] yourself (search, a list): a new queue starts, so an old steer no longer applies. */
    fun choseSong(t: AalapTrack) {
        com.music.aalap.data.recommendation.PlayContext.chose(t.model())
    }

    /**
     * Logs that [t] just started playing: the plays, skips and habits the taste is built from, in the
     * same on-device learning database and rules as Android. Never throws; work happens in the background.
     */
    fun recordPlay(t: AalapTrack) = recordPlay(t, emptyList()) {}

    /**
     * As [recordPlay], with what's queued after it ([upcoming]). If the song before was one the
     * engine picked and you skipped it, [onDrop] gets the queued songs too much like it (same
     * artist, or the same feel and tempo), to take out: Android's skip steering, same rule.
     */
    fun recordPlay(t: AalapTrack, upcoming: List<AalapTrack>, onDrop: (List<String>) -> Unit) {
        val next = upcoming.map { it.model() }
        com.music.aalap.data.recommendation.engine.QueueEngine.onPlay(null, t.model(), upcoming = next) { drop ->
            onDrop(upcoming.filterIndexed { i, _ -> next[i].id in drop }.map { it.id })
        }
    }

    /** You tapped [t] in [list] (Liked, Downloads, an artist): its radio mixes in songs from the list that fit, as on Android. */
    fun choseFromList(t: AalapTrack, list: List<AalapTrack>, name: String) {
        com.music.aalap.data.recommendation.PlayContext.choseFromList(t.model(), list.map { it.model() }, name)
    }

    /** You played a whole list in order (its Play or Shuffle button). */
    fun playingList(list: List<AalapTrack>, name: String) {
        com.music.aalap.data.recommendation.PlayContext.playingList(list.map { it.model() }, name)
    }

    /** True when [a] and [b] share their main artist (the rule "Don't play this artist" uses). */
    fun sameMainArtist(a: String, b: String): Boolean {
        val k = com.music.aalap.data.recommendation.engine.SongMatcher.artistKeys(a).firstOrNull() ?: return false
        return k in com.music.aalap.data.recommendation.engine.SongMatcher.artistKeys(b)
    }
}
