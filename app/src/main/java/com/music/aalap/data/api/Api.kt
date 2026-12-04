package com.music.aalap.data.api

import android.content.Context
import android.util.Log
import com.metrolist.spotify.Spotify
import com.metrolist.spotify.models.SpotifyAlbum
import com.metrolist.spotify.models.SpotifyArtist
import com.metrolist.spotify.models.SpotifyTrack
import com.music.aalap.data.entity.AlbumsModel
import com.music.aalap.data.entity.PodcastModel
import com.music.aalap.data.entity.ArtistOverviewModel
import com.music.aalap.data.entity.ArtistTrackUi
import com.metrolist.spotify.models.SpotifyHomeFeedItem
import com.music.aalap.data.entity.ArtistsModel
import com.music.aalap.data.entity.HomeFeedModel
import com.music.aalap.data.entity.HomeItem
import com.music.aalap.data.entity.HomeSection
import com.music.aalap.data.entity.SearchResults
import com.music.aalap.data.entity.SongsModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import javax.inject.Inject

/**
 * Spotify-backed replacement for the original Firebase Firestore data source.
 * Preserves the original `Flow<Response<List<...>>>` contract so the existing
 * ViewModels / UI keep working unchanged.
 *
 * Metadata (albums, artists, songs) comes from Spotify's web API; actual audio
 * is resolved from YouTube at playback time (see SongPlayer), so [SongsModel.url]
 * carries a stable playback key with the Spotify id plus the title/artist search
 * text, rather than a direct stream URL.
 */
class Api @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private fun stableId(key: String): Int = key.hashCode() and 0x7fffffff

        /** Users never see the backend's name: Spotify-owned playlists show as Aalap's. */
        fun brandOwner(name: String?): String? =
            name?.let { if (it.equals("Spotify", ignoreCase = true)) "Aalap" else it }

    /**
     * Process-level cache for the Home feeds. The Home ViewModel is recreated on
     * every navigation back to Home and would otherwise re-hit the network each
     * time (slow). Once loaded we emit the cached result instantly, then refresh
     * in the background so the list stays fresh without blocking the UI.
     */
    companion object HomeCache {
        /** Sentinel id for the special pinned "Liked Songs" library entry. */
        const val LIKED_SONGS_ID = "liked-songs"
        /** Sentinel id for the special pinned "Downloaded" library entry. */
        const val DOWNLOADS_ID = "downloaded-offline"

        /** Pinned "Downloaded" shortcut to the offline tracks, like Spotify's library. */
        val DOWNLOADED_ENTRY = com.music.aalap.data.entity.LibraryEntry(
            spotifyId = DOWNLOADS_ID,
            name = "Downloaded",
            subtitle = "Available offline",
            coverUri = "",
            isPlaylist = true,
        )

        @Volatile var albums: List<AlbumsModel>? = null
        @Volatile var artists: List<ArtistsModel>? = null
        @Volatile var home: HomeFeedModel? = null
        @Volatile var library: List<com.music.aalap.data.entity.LibraryEntry>? = null

        /** Drop all cached feeds (e.g. on logout / account switch). */
        fun clear() {
            albums = null; artists = null; home = null; library = null
            fetchedAt.clear(); failedAt.clear()
        }

        // One request per feed at a time, and none again within a minute of the last good one:
        // at launch the app warm-up and Home asked for the same three feeds at once (and Home
        // asks again each time it opens), and Spotify answered "rate limited", which left Home
        // and the picks empty.
        private const val FRESH_MS = 60_000L
        private val locks = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()
        private val fetchedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
        internal fun lock(key: String) = locks.getOrPut(key) { kotlinx.coroutines.sync.Mutex() }
        internal fun fresh(key: String) = (fetchedAt[key] ?: 0L) > System.currentTimeMillis() - FRESH_MS
        internal fun fetched(key: String) { fetchedAt[key] = System.currentTimeMillis(); failedAt.remove(key) }
        // A request that just failed (Spotify busy, no connection) isn't sent again by whoever
        // was waiting for it; the next screen visit after a short pause tries again.
        private const val BACKOFF_MS = 20_000L
        private val failedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
        internal fun failed(key: String) { failedAt[key] = System.currentTimeMillis() }
        internal fun backingOff(key: String) = (failedAt[key] ?: 0L) > System.currentTimeMillis() - BACKOFF_MS
    }

    private fun SpotifyTrack.toSongModel(): SongsModel {
        val singer = artists.joinToString(", ") { it.name }
        val cover = Covers.hd(album?.images?.maxByOrNull { it.width ?: 0 }?.url ?: album?.images?.firstOrNull()?.url ?: "")
        return SongsModel(
            // Local files in a playlist have no track id; keyed by name they would all
            // share one id, which crashed lists keyed by id (#88, #91).
            id = stableId(if (id.isNotBlank()) "track:$id" else "local:$name|$singer"),
            title = name.take(128),
            album = album?.name ?: "",
            singer = singer,
            coverUri = cover,
            // Playback resolves the search text in this key against YouTube, but
            // keeps the Spotify id in the cache key so same-named tracks do not
            // reuse each other's stream.
            url = com.music.aalap.di.SongPlayer.buildSpotifyPlayQuery(id, name, singer),
            spotifyTrackId = id,
            explicit = explicit,
            durationMs = durationMs,
        )
    }

    private fun SpotifyAlbum.toAlbumModel(): AlbumsModel = AlbumsModel(
        id = stableId("album:$id"),
        artists = artists.joinToString(", ") { it.name },
        coverUri = images.firstOrNull()?.url ?: "",
        name = name,
        time = releaseDate ?: "",
        type = albumType.orEmpty(),
    )

    private fun SpotifyArtist.toArtistModel(): ArtistsModel = ArtistsModel(
        name = name,
        coverUri = images.firstOrNull()?.url ?: "",
        id = id,
    )

    suspend fun getAlbums(): Flow<Response<List<AlbumsModel>>> = flow {
        HomeCache.albums?.let { emit(Response.Success(it)) } ?: emit(Response.Loading())
        if (HomeCache.fresh("albums") && HomeCache.albums != null) return@flow
        HomeCache.lock("albums").lock()
        try {
            if (HomeCache.fresh("albums") && HomeCache.albums != null) { emit(Response.Success(HomeCache.albums!!)); return@flow }
            if (HomeCache.backingOff("albums")) {
                if (HomeCache.albums == null) emit(Response.Error("Spotify is busy. Try again in a moment."))
                return@flow
            }
            if (!SpotifyTokenProvider.ensureToken(context)) {
                if (HomeCache.albums == null) emit(Response.Error("Spotify not authenticated — set sp_dc cookie"))
                return@flow
            }
            Spotify.newReleases(limit = 20).fold(
                onSuccess = { resp ->
                    val list = resp.albums?.items.orEmpty().map { it.toAlbumModel() }
                    HomeCache.albums = list
                    HomeCache.fetched("albums")
                    emit(Response.Success(list))
                },
                onFailure = {
                    Log.e("Api", "getAlbums failed", it)
                    HomeCache.failed("albums")
                    if (HomeCache.albums == null) emit(Response.Error(it.message ?: "error"))
                },
            )
        } finally { HomeCache.lock("albums").unlock() }
    }

    /**
     * Retries a Spotify call a couple of times when the connection blips (a dropped
     * lookup right after launch used to leave moods and categories empty for the day).
     */
    private suspend fun <T> retrying(attempts: Int = 3, block: suspend () -> Result<T>): Result<T> {
        var last: Result<T> = block()
        var n = 1
        while (last.isFailure && n < attempts) {
            kotlinx.coroutines.delay(800L * n)
            last = block(); n++
        }
        return last
    }

    /** Artists matching [query] (artist picker search and name → id lookups). */
    suspend fun searchArtists(query: String, limit: Int = 12): List<ArtistsModel> {
        if (query.isBlank() || !SpotifyTokenProvider.ensureCatalogToken(context)) return emptyList()
        return Spotify.search(query, listOf("artist"), limit = limit).getOrNull()?.artists?.items.orEmpty().map { it.toArtistModel() }
    }

    /** An artist's popular releases as Library entries (albums first, then singles/EPs). */
    suspend fun artistReleases(artistId: String, newestFirst: Boolean = false): List<com.music.aalap.data.entity.LibraryEntry> {
        if (artistId.isBlank() || !SpotifyTokenProvider.ensureCatalogToken(context)) return emptyList()
        val o = Spotify.artistOverview(artistId).getOrNull() ?: return emptyList()
        // Only the artist's own records: not label compilations ("Happy Vibes", "The Winter
        // Playlist"…) that merely include one of their songs.
        val own = o.popularReleases.filter { a ->
            !a.albumType.equals("compilation", true) &&
                (a.artists.isEmpty() || a.artists.any { it.name.equals(o.name, true) || it.id == artistId })
        }
        return own
            .let { r -> if (newestFirst) r.sortedByDescending { it.releaseDate.orEmpty() } else r.sortedBy { if (it.albumType.equals("album", true)) 0 else 1 } }
            .map { a ->
                val artists = a.artists.joinToString(", ") { it.name }.ifBlank { o.name }
                com.music.aalap.data.entity.LibraryEntry(
                    spotifyId = a.id,
                    name = a.name,
                    subtitle = listOfNotNull(a.releaseDate?.take(4), o.name).joinToString(" · "),
                    coverUri = a.images.firstOrNull()?.url.orEmpty(),
                    isPlaylist = false,
                    artists = artists,
                )
            }
    }

    /** A release's date ("2026-11-14", or just a year) and its songs, each with the release's cover. */
    suspend fun releaseWithSongs(albumId: String): Pair<String, List<SongsModel>>? {
        if (albumId.isBlank() || !SpotifyTokenProvider.ensureCatalogToken(context)) return null
        val a = Spotify.album(albumId).getOrNull() ?: return null
        val cover = Covers.hd(a.images.maxByOrNull { it.width ?: 0 }?.url ?: a.images.firstOrNull()?.url ?: "")
        val songs = a.tracks?.items.orEmpty().map { t ->
            t.toSongModel().let { m -> if (m.coverUri.isBlank()) m.copy(coverUri = cover, album = m.album.ifBlank { a.name }) else m }
        }
        return a.releaseDate.orEmpty() to songs
    }

    /** Artists similar to [artistId] ("fans also like"). */
    suspend fun relatedArtists(artistId: String): List<ArtistsModel> {
        if (artistId.isBlank() || !SpotifyTokenProvider.ensureCatalogToken(context)) return emptyList()
        return Spotify.artistRelatedArtists(artistId).getOrNull().orEmpty().map { it.toArtistModel() }
    }

    /** Artists the user follows on Spotify (library "Artists" filter). */
    suspend fun getFollowedArtists(): List<ArtistsModel> {
        if (!SpotifyTokenProvider.ensureToken(context)) return emptyList()
        return fetchAllPages { offset -> Spotify.myArtists(limit = 50, offset = offset) }
            .map { it.toArtistModel() }
            .also { if (it.isEmpty()) Log.d("Api", "getFollowedArtists: none") }
    }

    suspend fun getArtists(): Flow<Response<List<ArtistsModel>>> = flow {
        HomeCache.artists?.let { emit(Response.Success(it)) } ?: emit(Response.Loading())
        if (HomeCache.fresh("artists") && HomeCache.artists != null) return@flow
        HomeCache.lock("artists").lock()
        try {
            if (HomeCache.fresh("artists") && HomeCache.artists != null) { emit(Response.Success(HomeCache.artists!!)); return@flow }
            if (HomeCache.backingOff("artists")) {
                if (HomeCache.artists == null) emit(Response.Error("Spotify is busy. Try again in a moment."))
                return@flow
            }
            if (!SpotifyTokenProvider.ensureToken(context)) {
                if (HomeCache.artists == null) emit(Response.Error("Spotify not authenticated — set sp_dc cookie"))
                return@flow
            }
            Spotify.topArtists(limit = 20).fold(
                onSuccess = { paging ->
                    val list = paging.items.map { it.toArtistModel() }
                    HomeCache.artists = list
                    HomeCache.fetched("artists")
                    emit(Response.Success(list))
                },
                onFailure = {
                    Log.e("Api", "getArtists failed", it)
                    HomeCache.failed("artists")
                    if (HomeCache.artists == null) emit(Response.Error(it.message ?: "error"))
                },
            )
        } finally { HomeCache.lock("artists").unlock() }
    }

    suspend fun getSongs(): Flow<Response<List<SongsModel>>> = flow {
        emit(Response.Loading())
        if (!SpotifyTokenProvider.ensureToken(context)) {
            emit(Response.Error("Spotify not authenticated — set sp_dc cookie")); return@flow
        }
        Spotify.topTracks(limit = 50).fold(
            onSuccess = { paging -> emit(Response.Success(paging.items.map { it.toSongModel() })) },
            onFailure = { Log.e("Api", "getSongs failed", it); emit(Response.Error(it.message ?: "error")) },
        )
    }

    /**
     * Personalized Spotify home feed (the `home` GQL operation) — the real
     * landing page: "Your top mixes", "Jump back in", "Your favorite artists",
     * etc. Process-cached like the other home feeds for instant re-entry.
     */
    suspend fun getHomeFeed(): Flow<Response<HomeFeedModel>> = flow {
        HomeCache.home?.let { emit(Response.Success(it)) } ?: emit(Response.Loading())
        if (HomeCache.fresh("home") && HomeCache.home != null) return@flow
        HomeCache.lock("home").lock()
        try {
            if (HomeCache.fresh("home") && HomeCache.home != null) { emit(Response.Success(HomeCache.home!!)); return@flow }
            if (HomeCache.backingOff("home")) {
                if (HomeCache.home == null) emit(Response.Error("Spotify is busy. Try again in a moment."))
                return@flow
            }
            if (!SpotifyTokenProvider.ensureToken(context)) {
                if (HomeCache.home == null) emit(Response.Error("Spotify not authenticated — set sp_dc cookie"))
                return@flow
            }
            Spotify.home(sectionItemsLimit = 20).fold(
                onSuccess = { feed ->
                    val sections = feed.sections.mapNotNull { section ->
                        // The GQL feed can repeat an item inside one section (and
                        // repeat whole sections, e.g. two "New releases" rows) —
                        // that showed up as duplicated album cards on Home.
                        val items = section.items
                            .distinctBy { it.uri }
                            .mapNotNull { it.toHomeItem() }
                            .distinctBy { it::class.simpleName + "|" + it.name.lowercase() }
                        if (items.isEmpty()) null
                        else HomeSection(title = section.title ?: "", items = items)
                    }.distinctBy { it.title.lowercase().ifBlank { it.hashCode().toString() } }
                    val model = HomeFeedModel(greeting = feed.greeting ?: "", sections = sections)
                    HomeCache.home = model
                    HomeCache.fetched("home")
                    emit(Response.Success(model))
                },
                onFailure = {
                    Log.e("Api", "getHomeFeed failed", it)
                    HomeCache.failed("home")
                    if (HomeCache.home == null) emit(Response.Error(it.message ?: "error"))
                },
            )
        } finally { HomeCache.lock("home").unlock() }
    }

    private fun SpotifyHomeFeedItem.toHomeItem(): HomeItem? = when (this) {
        is SpotifyHomeFeedItem.Album -> HomeItem.Album(
            name = name,
            imageUrl = imageUrl ?: "",
            subtitle = artists.joinToString(", ") { it.name }.ifBlank { "Album" },
            artists = artists.joinToString(", ") { it.name },
        )
        is SpotifyHomeFeedItem.Artist -> HomeItem.Artist(
            name = name,
            imageUrl = imageUrl ?: "",
            id = id,
        )
        is SpotifyHomeFeedItem.Playlist -> HomeItem.Playlist(
            name = name,
            imageUrl = imageUrl ?: "",
            subtitle = brandOwner(madeForUsername ?: ownerName)?.let { "Playlist • $it" } ?: "Playlist",
            id = id,
        )
    }

    /**
     * Live track search via Spotify's GraphQL search (not the rate-limited
     * personalized endpoints). Blank query yields an empty list.
     */
    suspend fun searchTracks(query: String): Flow<Response<List<SongsModel>>> = flow {
        emit(Response.Loading())
        if (query.isBlank()) {
            emit(Response.Success(emptyList())); return@flow
        }
        if (!SpotifyTokenProvider.ensureCatalogToken(context)) {
            emit(Response.Error("Spotify not authenticated — set sp_dc cookie")); return@flow
        }
        Spotify.search(query, types = listOf("track"), limit = 30).fold(
            onSuccess = { res -> emit(Response.Success(res.tracks?.items.orEmpty().map { it.toSongModel() })) },
            onFailure = { Log.e("Api", "searchTracks failed", it); emit(Response.Error(it.message ?: "error")) },
        )
    }

    /**
     * Combined search: tracks + albums + artists in a single GraphQL call
     * (searchDesktop, not rate-limited). Powers the Search screen so users can
     * find albums and artists, not just songs.
     */
    suspend fun searchEverything(query: String): Flow<Response<SearchResults>> = flow {
        emit(Response.Loading())
        if (query.isBlank()) {
            emit(Response.Success(SearchResults())); return@flow
        }
        // Without Spotify (it's optional), YouTube Music finds the songs.
        if (!SpotifyTokenProvider.ensureCatalogToken(context)) {
            emit(youTubeSongSearch(query)); return@flow
        }
        Spotify.search(query, types = listOf("track", "album", "artist"), limit = 20).fold(
            onSuccess = { res ->
                // Spotify lists one song several times (single, album, "From …" release) with
                // different ids; show each song, album and artist once. Remixes and other
                // versions keep their own row ("Kalyani - Remix" ≠ "Kalyani").
                fun same(t: String) = t.lowercase().replace(Regex("""\(.*?\)|\[.*?\]"""), " ").replace(Regex("""\s+"""), " ").trim()
                fun firstArtist(a: String) = com.music.aalap.data.recommendation.engine.SongMatcher.artistKeys(a).firstOrNull().orEmpty()
                // Spotify can return entries with no name; they can't be shown or opened.
                val music = SearchResults(
                    songs = SearchRank.rank(query, res.tracks?.items.orEmpty().map { it.toSongModel() }.filter { it.title.isNotBlank() }.distinctBy { "${same(it.title)}|${firstArtist(it.singer)}" }),
                    albums = res.albums?.items.orEmpty().map { it.toAlbumModel() }.filter { it.name.isNotBlank() }.distinctBy { "${same(it.name)}|${firstArtist(it.artists)}" },
                    artists = res.artists?.items.orEmpty().map { it.toArtistModel() }.filter { it.name.isNotBlank() }.distinctBy { it.name.lowercase().trim() },
                )
                // Songs, albums and artists show at once, while you type; YouTube Music's songs (they
                // match lyrics too, and have the original) and podcasts join when they arrive.
                val mix = com.music.aalap.data.preferences.RecoPrefs.languageMix(context)
                val first = SearchTop.merge(query, music.songs, emptyList(), mix)
                emit(Response.Success(music.copy(songs = first.songs, topSong = first.top)))
                val yt = runCatching { youTubeSongs(query) }.getOrDefault(emptyList())
                val merged = SearchTop.merge(query, music.songs, yt, mix)
                var withYt = music.copy(songs = merged.songs, topSong = merged.top, topByLyrics = merged.byLyrics)
                if (yt.isNotEmpty()) emit(Response.Success(withYt))
                // Like YouTube's search: the song a typed lyric line is really from (checked against
                // its lyrics), that line, and songs that go with the top one.
                val checked = runCatching { lyricCheck(query, withYt.topSong, yt, music.songs) }.getOrNull()
                if (checked != null) {
                    withYt = withYt.copy(
                        topSong = checked.first, topByLyrics = checked.second.isNotBlank(), lyricLine = checked.second,
                        songs = listOf(checked.first) + withYt.songs.filter { it.id != checked.first.id },
                    )
                    emit(Response.Success(withYt))
                } else if (withYt.topByLyrics) {
                    // Called a lyrics match, but its lyrics don't have the line: don't claim it.
                    withYt = withYt.copy(topByLyrics = false)
                }
                withYt.topSong?.let { top ->
                    val related = runCatching { relatedTo(top) }.getOrDefault(emptyList())
                    if (related.isNotEmpty()) {
                        withYt = withYt.copy(related = related)
                        emit(Response.Success(withYt))
                    }
                }
                val podcasts = Spotify.searchPodcasts(query, limit = 12)
                    .onFailure { Log.e("Api", "searchPodcasts FAILED: ${it.message}", it) }
                    .getOrNull()
                if (podcasts != null && (!podcasts.shows?.items.isNullOrEmpty() || !podcasts.episodes?.items.isNullOrEmpty())) emit(Response.Success(withYt.copy(
                    shows = podcasts.shows?.items.orEmpty().map { it.toPodcastModel() },
                    episodes = podcasts.episodes?.items.orEmpty().map { it.toEpisodeSongModel(null) },
                )))
            },
            onFailure = {
                // Spotify busy or down: YouTube Music's songs rather than an empty page.
                Log.e("Api", "searchEverything failed", it)
                emit(youTubeSongSearch(query).let { r -> if (r is Response.Success) r else Response.Error(it.message ?: "error") })
            },
        )
    }

    /**
     * Songs from YouTube Music's search (no albums, artists or podcasts: those pages are
     * Spotify's). Each song plays the exact recording found, like a YouTube Music like does.
     */
    // ── YouTube Music backup ──────────────────────────────────────────────
    // Charts, artists and search come from Spotify's signed-out access, which depends on a
    // secret Spotify changes now and then. When that fails, YouTube Music answers instead,
    // so a user with no login never loses charts, artist pages or search.

    /** Spotify chart → the matching YouTube Music chart (Top 100 India / Global). */
    private val youTubeCharts = mapOf(
        "37i9dQZEVXbLZ52XmnySJg" to "PL4fGSI1pDJn40WjZ6utkIuj2rNg-7iGsq", // Top 50 India
        "37i9dQZF1DXbVhgADFy3im" to "PL4fGSI1pDJn40WjZ6utkIuj2rNg-7iGsq", // Trending India
        "37i9dQZEVXbMDoHDwVN2tF" to "PL4fGSI1pDJn6puJdseH2Rt9sMvt9E2M4i", // Top 50 Global
        "37i9dQZF1DX2L0iB23Enbq" to "PL4fGSI1pDJn6puJdseH2Rt9sMvt9E2M4i", // Viral Global
    )

    private fun ytToSongs(list: List<com.metrolist.innertube.YouTube.LibrarySong>): List<SongsModel> {
        val db = com.music.aalap.data.recommendation.engine.RecoDb.get(context)
        return db.resolveAll(list.map {
            com.music.aalap.data.recommendation.engine.Candidate(
                title = it.title, artists = it.artists, durationSec = it.durationSec, album = it.album,
                cover = it.thumbnail, ytId = it.videoId,
            )
        }).map(com.music.aalap.data.recommendation.engine.SongBridge::toSongsModel).filter { it.title.isNotBlank() }.distinctBy { it.id }
    }

    /** A chart from YouTube Music when Spotify can't give it; null for other playlists. */
    private suspend fun youTubeChart(playlistId: String): List<SongsModel>? {
        val yt = youTubeCharts[playlistId] ?: return null
        return com.metrolist.innertube.YouTube.playlistSongs(yt).getOrNull()?.let(::ytToSongs)?.take(50)?.takeIf { it.isNotEmpty() }
    }

    /** An artist page from YouTube Music: photo, name and up to 16 songs. */
    private suspend fun youTubeArtist(name: String): ArtistOverviewModel? {
        val a = com.metrolist.innertube.YouTube.artistByName(name).getOrNull() ?: return null
        val top = ytToSongs(a.songs)
        val more = (youTubeSongSearch(a.name) as? Response.Success)?.data?.songs.orEmpty()
            .filter { s -> s.singer.split(",").any { it.trim().equals(a.name, true) } }
        val songs = (top + more).distinctBy { it.title.lowercase().substringBefore(" (") }.take(16)
        if (songs.isEmpty()) return null
        return ArtistOverviewModel(
            name = a.name, headerImage = a.thumbnail, avatarImage = a.thumbnail,
            topTracks = songs.map { ArtistTrackUi(song = it, playcount = null) },
        )
    }

    /** YouTube Music's songs for [query] (its search matches lyrics too), in its own order. */
    /**
     * For a query that looks like a lyric line (3+ words): the song it's really from, checked
     * against the lyrics of up to three candidates (YouTube Music's top result first, then our top
     * pick and YouTube's first song), with the matching line. A title match from a small upload
     * ("Tere Bina Kya Wajood Mera" by someone else) no longer beats the song the line is from (Tum
     * Hi Ho). With no lyrics confirming any of them, YouTube's top result when our top only matched
     * loosely, with no line. Null: keep what we have.
     */
    private suspend fun lyricCheck(query: String, ourTop: SongsModel?, yt: List<SongsModel>, spotify: List<SongsModel> = emptyList()): Pair<SongsModel, String>? = coroutineScope {
        if (LyricMatch.words(query).size < 3) return@coroutineScope null
        val ytTop = runCatching { com.metrolist.innertube.YouTube.searchTop(query).getOrNull() }.getOrNull()?.let { t ->
            val db = com.music.aalap.data.recommendation.engine.RecoDb.get(context)
            com.music.aalap.data.recommendation.engine.SongBridge.toSongsModel(db.resolve(
                com.music.aalap.data.recommendation.engine.Candidate(title = t.title, artists = t.artists, durationSec = t.durationSec, cover = t.thumbnail, ytId = t.videoId)))
        }
        // YouTube's top result is personalised (on one phone "Tere Liye" for a Tum Hi Ho line), so its
        // top videos join too: for a lyric line they're mostly the song's own video or lyric video.
        val videos = runCatching { youTubeVideoTitles(query) }.getOrDefault(emptyList())
        // Spotify's own top songs too: for "kesariya tera ishq hai piya" they hold the real Kesariya
        // when YouTube (personalised) only offers uploads titled with the line.
        val candidates = (listOfNotNull(ytTop, ourTop) + spotify.take(3) + yt.take(2) + videos)
            .filter { it.title.isNotBlank() }.distinctBy { LyricMatch.words(it.title).joinToString(" ") + "|" + it.singer.substringBefore(",").lowercase() }.take(8)
        val lines = candidates.map { c -> async { runCatching { lyricLineFor(c, query) }.getOrDefault("") } }.awaitAll()
        candidates.zip(lines).firstOrNull { it.second.isNotBlank() }?.let { (song, line) ->
            // A video won: play the song's own recording (found by its title), not the video.
            val playable = if (song.id != VIDEO_ID) song else runCatching { youTubeSongs(song.title) }.getOrDefault(emptyList())
                .firstOrNull { LyricMatch.words(it.title).take(3) == LyricMatch.words(song.title).take(3) } ?: return@let null
            return@coroutineScope playable to line
        }
        // Nothing confirmed: YouTube's top result beats a weak pick of ours.
        if (ytTop != null && ourTop != null && ytTop.id != ourTop.id &&
            LyricMatch.words(ourTop.title).toSet().let { t -> LyricMatch.words(query).count { it in t } } < 2) ytTop to "" else null
    }

    private val VIDEO_ID = Int.MIN_VALUE + 7 // marks a video's title, not a playable song

    /**
     * The titles of YouTube's top 3 videos for [query], cleaned to the song's name ("Tum Hi Ho
     * Aashiqui 2 Full Video Song | Aditya Roy Kapur" → "Tum Hi Ho Aashiqui 2"), for the lyrics check.
     */
    private suspend fun youTubeVideoTitles(query: String): List<SongsModel> {
        val items = com.metrolist.innertube.YouTube.search(query, com.metrolist.innertube.YouTube.SearchFilter.FILTER_VIDEO)
            .getOrNull()?.items.orEmpty().filterIsInstance<com.metrolist.innertube.models.SongItem>().take(3)
        val noise = Regex("(?i)\\b(full|video|song|songs|lyrical|lyrics|lyric|official|audio|hd|4k|with)\\b")
        return items.map { v ->
            val title = v.title.substringBefore("|").replace(Regex("\\(.*?\\)|\\[.*?\\]"), " ").replace(noise, " ")
                .replace(Regex("\\s+"), " ").trim().trimEnd('-', ':').trim()
            SongsModel(VIDEO_ID, title, "", v.artists.joinToString { it.name }, v.thumbnail, "", durationMs = (v.duration ?: 0) * 1000)
        }.filter { it.title.length >= 2 }
    }

    /** The line of [song]'s lyrics that [query] matches ("" when the lyrics aren't found). */
    private suspend fun lyricLineFor(song: SongsModel, query: String): String {
        // A video: its channel isn't the artist, so any song of that title whose lyrics have the line.
        if (song.id == VIDEO_ID) return LyricsApi.byTitle(song.title).firstNotNullOfOrNull { l ->
            LyricMatch.bestLine(l.lines.map { it.text }, query)
        }.orEmpty()
        val lyrics = LyricsApi.fetch(song.title, song.singer, song.album, song.durationMs / 1000) ?: return ""
        return LyricMatch.bestLine(lyrics.lines.map { it.text }, query).orEmpty()
    }

    /**
     * Five songs YouTube Music listeners play with [song] (its Up next). Official recordings only
     * (the artist's own audio or video): a user's upload may be a cut, a cover, or blocked in your
     * country, and a result that doesn't play is worse than none.
     */
    private suspend fun relatedTo(song: SongsModel): List<SongsModel> {
        val id = com.music.aalap.di.SongPlayer.youTubeIdFor(song.url) ?: return emptyList()
        val next = com.metrolist.innertube.YouTube.upNext(id).getOrNull().orEmpty()
            .filter { it.videoId != id && (it.videoType == "MUSIC_VIDEO_TYPE_ATV" || it.videoType == "MUSIC_VIDEO_TYPE_OMV") }
            .take(8)
        if (next.isEmpty()) return emptyList()
        val db = com.music.aalap.data.recommendation.engine.RecoDb.get(context)
        return db.resolveAll(next.map {
            com.music.aalap.data.recommendation.engine.Candidate(title = it.title, artists = it.artists, durationSec = it.durationSec, cover = it.thumbnail, ytId = it.videoId)
        }).map(com.music.aalap.data.recommendation.engine.SongBridge::toSongsModel)
            .filter { it.title.isNotBlank() && it.id != song.id && !com.music.aalap.data.recommendation.engine.QueuePicker.sameTune(it.title, it.singer, song.title, song.singer) }
            .distinctBy { it.id }.take(5)
    }

    private suspend fun youTubeSongs(query: String): List<SongsModel> {
        val items = com.metrolist.innertube.YouTube.search(query, com.metrolist.innertube.YouTube.SearchFilter.FILTER_SONG)
            .onFailure { Log.e("Api", "YouTube search failed", it) }
            .getOrNull()?.items.orEmpty()
            .filterIsInstance<com.metrolist.innertube.models.SongItem>()
            .take(12)
        if (items.isEmpty()) return emptyList()
        val db = com.music.aalap.data.recommendation.engine.RecoDb.get(context)
        return db.resolveAll(items.map {
            com.music.aalap.data.recommendation.engine.Candidate(
                title = it.title, artists = it.artists.joinToString { a -> a.name }, durationSec = it.duration ?: 0,
                album = it.album?.name.orEmpty(), cover = it.thumbnail, ytId = it.id, explicit = it.explicit,
            )
        }).map(com.music.aalap.data.recommendation.engine.SongBridge::toSongsModel).filter { it.title.isNotBlank() }.distinctBy { it.id }
    }

    private suspend fun youTubeSongSearch(query: String): Response<SearchResults> {
        val found = youTubeSongs(query)
        if (found.isEmpty()) return Response.Error("Nothing found. Check your connection and try again.")
        val top = SearchTop.merge(query, emptyList(), found, com.music.aalap.data.preferences.RecoPrefs.languageMix(context))
        val songs = top.songs
        // The artist too, so the artist card still shows when Spotify is down.
        val artist = com.metrolist.innertube.YouTube.artistByName(query).getOrNull()
            ?.let { listOf(com.music.aalap.data.entity.ArtistsModel(it.name, it.thumbnail)) }.orEmpty()
        return Response.Success(SearchResults(songs = songs, artists = artist, topSong = top.top, topByLyrics = top.byLyrics))
    }

    /** A podcast show's episodes, as playable [SongsModel] (url = "episode:<id>"). */
    suspend fun getShowEpisodes(showId: String, showName: String = ""): Flow<Response<List<SongsModel>>> = flow {
        emit(Response.Loading())
        if (!SpotifyTokenProvider.ensureCatalogToken(context)) {
            emit(Response.Error("Spotify not authenticated — set sp_dc cookie")); return@flow
        }
        val show = Spotify.show(showId).getOrNull()
        Spotify.showEpisodes(showId, limit = 50).fold(
            onSuccess = { paging ->
                emit(Response.Success(paging.items.map { it.toEpisodeSongModel(show?.name) }))
            },
            onFailure = {
                Log.e("Api", "getShowEpisodes failed", it)
                // Spotify often refuses the episode list ("Rate limited"): the main search still
                // answers, and searching the show's name brings its recent episodes.
                val name = show?.name ?: showName
                val found = if (name.isBlank()) emptyList() else
                    Spotify.searchPodcasts(name, 30).getOrNull()?.episodes?.items.orEmpty()
                        .filter { e -> e.show?.id == showId || (e.show?.id.isNullOrBlank() && e.show?.name.equals(name, true)) }
                        .sortedByDescending { e -> e.releaseDate }
                        .map { e -> e.toEpisodeSongModel(name) }
                if (found.isNotEmpty()) emit(Response.Success(found)) else emit(Response.Error(it.message ?: "error"))
            },
        )
    }

    /** Podcast shows for [query] (Spotify's order: the most popular matches first). */
    suspend fun searchShows(query: String, limit: Int = 12): List<PodcastModel> {
        if (query.isBlank() || !SpotifyTokenProvider.ensureCatalogToken(context)) return emptyList()
        return Spotify.searchPodcasts(query, limit).getOrNull()?.shows?.items.orEmpty()
            .map { it.toPodcastModel() }.filter { it.id.isNotBlank() && it.name.isNotBlank() }
    }

    /** Podcast episodes for [query], playable like songs. */
    suspend fun searchEpisodes(query: String, limit: Int = 12): List<SongsModel> {
        if (query.isBlank() || !SpotifyTokenProvider.ensureCatalogToken(context)) return emptyList()
        return Spotify.searchPodcasts(query, limit).getOrNull()?.episodes?.items.orEmpty().map { it.toEpisodeSongModel(null) }
    }

    /** Show header (name/publisher/cover) for the detail screen. */
    suspend fun getShow(showId: String, showName: String = ""): PodcastModel? {
        if (!SpotifyTokenProvider.ensureCatalogToken(context)) return null
        return Spotify.show(showId).getOrNull()?.toPodcastModel()
            // Refused ("Rate limited"): the same show from the search, by its name.
            ?: showName.takeIf { it.isNotBlank() }?.let { n -> searchShows(n, 10).firstOrNull { it.id == showId } }
    }

    private fun com.metrolist.spotify.models.SpotifyShow.toPodcastModel() = PodcastModel(
        id = id,
        name = name,
        publisher = publisher,
        coverUri = images.firstOrNull()?.url ?: "",
    )

    private fun com.metrolist.spotify.models.SpotifyEpisode.toEpisodeSongModel(showName: String?): SongsModel {
        val subtitle = show?.name ?: showName ?: "Podcast"
        return SongsModel(
            id = stableId("episode:$id"),
            title = name,
            album = subtitle,
            singer = subtitle,
            coverUri = images.firstOrNull()?.url ?: (show?.images?.firstOrNull()?.url ?: ""),
            url = "episode:$id",
            // Its length, so "x min left" and finished-or-not work for podcasts.
            durationMs = durationMs,
        )
    }

    /**
     * Spotify's recommendation engine: given a few seed track ids (the tracks the
     * user is currently/recently playing), returns a list of recommended tracks to
     * extend the queue with — i.e. the "autoplay radio" that keeps music going once
     * a playlist/album ends. Up to 5 seeds are allowed by Spotify; we cap there.
     * Returns an empty list on failure so callers can simply fall back to looping.
     */
    suspend fun getRecommendations(seedTrackIds: List<String>): List<SongsModel> {
        val seeds = seedTrackIds.filter { it.isNotBlank() }.distinct()
        if (seeds.isEmpty()) return emptyList()
        return radioTracks(seeds.last()).map { it.toSongModel() }
    }

    /** Spotify's song radio for [spotifyId] as engine candidates (keeps ISRCs for matching). */
    suspend fun radioCandidates(spotifyId: String): List<com.music.aalap.data.recommendation.engine.Candidate> =
        radioTracks(spotifyId).map { it.toCandidate() }

    /** The best Spotify listing of [c] (title + artist search, checked by the song matcher). */
    suspend fun findTrack(c: com.music.aalap.data.recommendation.engine.Candidate): com.music.aalap.data.recommendation.engine.Candidate? {
        if (!SpotifyTokenProvider.ensureCatalogToken(context)) return null
        val q = "${c.title} ${c.artists.substringBefore(",")}".trim()
        val items = Spotify.search(q, listOf("track"), limit = 8).getOrNull()?.tracks?.items.orEmpty()
        return items.map { it.toCandidate() }
            .firstOrNull { com.music.aalap.data.recommendation.engine.SongMatcher.sameSong(it, c.copy(spotifyId = "")) }
    }

    /** A Spotify track's details by id. */
    suspend fun trackCandidate(spotifyId: String): com.music.aalap.data.recommendation.engine.Candidate? {
        if (spotifyId.isBlank() || !SpotifyTokenProvider.ensureCatalogToken(context)) return null
        return Spotify.track(spotifyId).getOrNull()?.toCandidate()
    }

    /** The top Spotify track for free text (debug endpoint's "q:" seeds). */
    suspend fun searchCandidate(query: String): com.music.aalap.data.recommendation.engine.Candidate? {
        if (query.isBlank() || !SpotifyTokenProvider.ensureCatalogToken(context)) return null
        return Spotify.search(query, listOf("track"), limit = 1).getOrNull()?.tracks?.items?.firstOrNull()?.toCandidate()
    }

    /** The top [limit] Spotify tracks for free text, in Spotify's order (voice requests). */
    suspend fun searchCandidates(query: String, limit: Int = 10): List<com.music.aalap.data.recommendation.engine.Candidate> {
        if (query.isBlank() || !SpotifyTokenProvider.ensureCatalogToken(context)) return emptyList()
        return Spotify.search(query, listOf("track"), limit = limit).getOrNull()?.tracks?.items.orEmpty().map { it.toCandidate() }
    }

    /** Top tracks of [artistName]'s best Spotify match (the engine's last fallback). */
    suspend fun artistTopCandidates(artistName: String): List<com.music.aalap.data.recommendation.engine.Candidate> {
        if (artistName.isBlank() || !SpotifyTokenProvider.ensureCatalogToken(context)) return emptyList()
        val artist = Spotify.search(artistName, listOf("artist"), limit = 3).getOrNull()?.artists?.items?.firstOrNull()
            ?: return emptyList()
        return Spotify.artistTopTracks(artist.id).getOrNull()?.tracks.orEmpty().map { it.toCandidate() }
    }

    private fun SpotifyTrack.toCandidate() = com.music.aalap.data.recommendation.engine.Candidate(
        title = name,
        artists = artists.joinToString(", ") { it.name },
        durationSec = durationMs / 1000,
        album = album?.name.orEmpty(),
        cover = album?.images?.firstOrNull()?.url.orEmpty(),
        isrc = isrc.orEmpty(),
        spotifyId = id,
        explicit = explicit,
    )

    private suspend fun radioTracks(seedId: String): List<SpotifyTrack> {
        if (seedId.isBlank() || !SpotifyTokenProvider.ensureCatalogToken(context)) return emptyList()
        // Primary: the exact radio the Spotify web player queues after this track —
        // the inspiredby-mix station playlist. This IS Spotify's real queue, so the
        // continuation matches what open.spotify.com would play next.
        Spotify.trackRadio(seedId).getOrNull()
            ?.filter { it.id != seedId }
            ?.takeIf { it.isNotEmpty() }
            ?.let { radio -> return radio }
        Log.w("Api", "track radio empty — trying native recommender")
        // Fallback 1: Spotify's own recommender (the SEO "recommended tracks" GQL op).
        // Still Spotify's real backend, so it beats any local heuristic when available.
        Spotify.recommendedTracks(seedId).getOrNull()?.takeIf { it.isNotEmpty() }?.let { native ->
            return native
        }
        Log.w("Api", "native recommender empty — trying artist radio")
        val seedTrack = Spotify.track(seedId).getOrNull()
            ?: return emptyList<SpotifyTrack>().also { Log.w("Api", "getRecommendations: seed track unresolved") }

        // Fallback 2: artist radio built purely from GQL endpoints (seed artist top
        // tracks + related artists' top tracks). Unlike the heuristic engine this does
        // NOT depend on me/top/tracks|artists, which are frequently HTTP 429 rate-limited
        // with the web token — so it keeps working when the profile-based engine can't.
        artistRadio(seedTrack).takeIf { it.isNotEmpty() }?.let { radio ->
            return radio
        }

        Log.w("Api", "artist radio empty — falling back to heuristic engine")
        // Fallback 3: profile-based heuristic engine (best-personalized but needs top data).
        return com.music.aalap.data.recommendation.SpotifyRecommendationEngine
            .getRecommendations(seedTrack, limit = 25)
            .ifEmpty { emptyList<SpotifyTrack>().also { Log.w("Api", "getRecommendations returned no tracks") } }
    }

    /**
     * A reliable "song radio" from a seed track using only GQL endpoints (not the
     * rate-limited REST top-data ones): the seed artist's top tracks plus the top
     * tracks of related artists, deduped and shuffled. Mirrors how tapping a single
     * song on Spotify continues into similar music.
     */
    private suspend fun artistRadio(seedTrack: SpotifyTrack): List<SpotifyTrack> {
        val seedArtistId = seedTrack.artists.firstOrNull()?.id ?: return emptyList()
        val out = mutableListOf<SpotifyTrack>()
        val seen = mutableSetOf(seedTrack.id)
        fun add(tracks: List<SpotifyTrack>?, cap: Int) {
            tracks.orEmpty().asSequence()
                .filter { it.id.isNotEmpty() && seen.add(it.id) }
                .take(cap)
                .forEach { out.add(it) }
        }
        add(Spotify.artistTopTracks(seedArtistId).getOrNull()?.tracks, cap = 10)
        Spotify.artistRelatedArtists(seedArtistId).getOrNull().orEmpty().take(6).forEach { related ->
            related.id.takeIf { it.isNotEmpty() }?.let { rid ->
                add(Spotify.artistTopTracks(rid).getOrNull()?.tracks, cap = 5)
            }
        }
        return out.shuffled().take(30)
    }

    /**
     * Loads the curated playlists for a Browse category/genre. Real Spotify opens
     * a genre catalogue (a page of playlists) rather than running a keyword song
     * search — we approximate that by searching playlists for the genre name and
     * presenting them as a grid the user can open. Returns LibraryEntry rows so
     * the Category screen can reuse the existing playlist row/tile rendering.
     */
    suspend fun getCategoryPlaylists(genre: String): Flow<Response<List<com.music.aalap.data.entity.LibraryEntry>>> = flow {
        emit(Response.Loading())
        if (genre.isBlank()) {
            emit(Response.Success(emptyList())); return@flow
        }
        if (!SpotifyTokenProvider.ensureCatalogToken(context)) {
            emit(Response.Error("Spotify not authenticated — set sp_dc cookie")); return@flow
        }
        retrying { Spotify.search(genre, types = listOf("playlist"), limit = 24) }.fold(
            onSuccess = { res ->
                // Keep category pages family-friendly: drop adult playlists a plain search can return.
                val adult = Regex("""\b(sex|sexy|xxx|18\+|adult|erotic|nsfw|porn|nude|hot stories)\b""", RegexOption.IGNORE_CASE)
                // Spotify's own (official, editorial) playlists first, then the most popular
                // others: official lists hold the original recordings, playable everywhere.
                emit(Response.Success(res.playlists?.items.orEmpty().filterNot { adult.containsMatchIn(it.name) || adult.containsMatchIn(it.description.orEmpty()) }
                    .sortedByDescending { it.owner?.displayName.equals("Spotify", ignoreCase = true) }.map { p ->
                    com.music.aalap.data.entity.LibraryEntry(
                        spotifyId = p.id,
                        name = p.name,
                        subtitle = "Playlist" + (brandOwner(p.owner?.displayName)?.let { " • $it" } ?: ""),
                        coverUri = p.images.firstOrNull()?.url ?: "",
                        isPlaylist = true,
                    )
                }))
            },
            onFailure = { Log.e("Api", "getCategoryPlaylists failed: ${it.javaClass.simpleName}: ${it.message}"); emit(Response.Error(it.message ?: "error")) },
        )
    }

    /**
     * Loads an artist's top tracks. The UI navigates by artist *name*, so we
     * resolve the artist via GraphQL search, then fetch its top tracks via the
     * GraphQL queryArtistOverview endpoint (neither is rate-limited).
     */
    suspend fun getArtistSongs(artistName: String): Flow<Response<List<SongsModel>>> = flow {
        emit(Response.Loading())
        if (artistName.isBlank()) {
            emit(Response.Success(emptyList())); return@flow
        }
        if (!SpotifyTokenProvider.ensureCatalogToken(context)) {
            emit(Response.Error("Spotify not authenticated — set sp_dc cookie")); return@flow
        }
        val artist = Spotify.search(artistName, types = listOf("artist"), limit = 1).getOrNull()
            ?.artists?.items?.firstOrNull()
        val artistId = artist?.id
        if (artistId.isNullOrBlank()) {
            emit(Response.Success(emptyList())); return@flow
        }
        val artistCover = artist.images.firstOrNull()?.url ?: ""
        Spotify.artistTopTracks(artistId).fold(
            onSuccess = { resp ->
                emit(Response.Success(resp.tracks.map { track ->
                    val song = track.toSongModel()
                    // GQL top-tracks often omit album art — fall back to the artist image.
                    if (song.coverUri.isBlank()) song.copy(coverUri = artistCover) else song
                }))
            },
            onFailure = { Log.e("Api", "getArtistSongs failed", it); emit(Response.Error(it.message ?: "error")) },
        )
    }

    /**
     * Loads the full Spotify-style artist page (header, monthly listeners, bio,
     * popular tracks with play counts, discography, related artists) in one GQL
     * round-trip. When the caller knows the exact Spotify artist id it is used
     * directly; otherwise the name is resolved via search (fuzzy — a query like
     * "RAM" may resolve to "Rammstein", so ids are strongly preferred).
     */
    /**
     * Artist and album pages are kept for 3 hours (this app run only, at most 60 of each), so
     * going back to an artist or album you just opened is instant and uses no data.
     */
    suspend fun getArtistOverview(artistName: String, knownArtistId: String = ""): Flow<Response<ArtistOverviewModel>> = flow {
        val key = knownArtistId.ifBlank { artistName.lowercase().trim() }
        PageCache.artists.get(key)?.let { emit(Response.Success(it)); return@flow }
        loadArtistOverview(artistName, knownArtistId).collect { r ->
            if (r is Response.Success && r.data.topTracks.isNotEmpty()) PageCache.artists.put(key, r.data)
            emit(r)
        }
    }

    suspend fun getAlbumSongs(albumName: String, artist: String = ""): Flow<Response<List<SongsModel>>> = flow {
        val key = "${albumName.lowercase().trim()}|${artist.lowercase().trim()}"
        PageCache.albums.get(key)?.let { emit(Response.Success(it)); return@flow }
        loadAlbumSongs(albumName, artist).collect { r ->
            if (r is Response.Success && r.data.isNotEmpty()) PageCache.albums.put(key, r.data)
            emit(r)
        }
    }

    private suspend fun loadArtistOverview(artistName: String, knownArtistId: String = ""): Flow<Response<ArtistOverviewModel>> = flow {
        emit(Response.Loading())
        if (artistName.isBlank() && knownArtistId.isBlank()) {
            emit(Response.Success(ArtistOverviewModel(name = artistName))); return@flow
        }
        if (!SpotifyTokenProvider.ensureCatalogToken(context)) {
            emit(youTubeArtist(artistName)?.let { Response.Success(it) } ?: Response.Error("Couldn't load this artist")); return@flow
        }
        val artist = if (knownArtistId.isBlank()) {
            // Prefer an EXACT name match among the top hits — the first fuzzy
            // hit for a short name like "RAM" can be a different artist entirely.
            val hits = Spotify.search(artistName, types = listOf("artist"), limit = 5).getOrNull()
                ?.artists?.items.orEmpty()
            hits.firstOrNull { it.name.equals(artistName, ignoreCase = true) } ?: hits.firstOrNull()
        } else null
        val artistId = knownArtistId.ifBlank { artist?.id.orEmpty() }
        if (artistId.isBlank()) {
            emit(youTubeArtist(artistName)?.let { Response.Success(it) } ?: Response.Error("Artist not found")); return@flow
        }
        val searchCover = artist?.images?.firstOrNull()?.url ?: ""
        Spotify.artistOverview(artistId).fold(
            onSuccess = { o ->
                val avatar = o.avatarImages.firstOrNull()?.url?.ifBlank { null } ?: searchCover
                val header = o.headerImages.firstOrNull()?.url?.ifBlank { null } ?: avatar
                emit(Response.Success(ArtistOverviewModel(
                    id = o.id,
                    name = o.name.ifBlank { artistName },
                    verified = o.verified,
                    monthlyListeners = o.monthlyListeners,
                    biography = o.biography,
                    headerImage = header,
                    avatarImage = avatar,
                    topTracks = topUpTo16(o.name.ifBlank { artistName }, o.topTracks.map { t ->
                        val song = t.track.toSongModel()
                        ArtistTrackUi(
                            song = if (song.coverUri.isBlank()) song.copy(coverUri = avatar) else song,
                            playcount = t.playcount,
                        )
                    }),
                    popularReleases = o.popularReleases.map { it.toAlbumModel() },
                    appearsOn = o.appearsOn.map { it.toAlbumModel() },
                    relatedArtists = o.relatedArtists.map { it.toArtistModel() },
                )))
            },
            onFailure = {
                Log.e("Api", "getArtistOverview failed", it)
                emit(youTubeArtist(artistName)?.let { yt -> Response.Success(yt) } ?: Response.Error(it.message ?: "error"))
            },
        )
    }

    /**
     * Spotify's artist page lists only 10 popular songs; the artist screen shows 16 (four full pages). The rest
     * come from a song search for the artist, keeping only songs they're credited on, each
     * song once (no second "From …" or remix copy of one already shown).
     */
    private suspend fun topUpTo16(artist: String, top: List<ArtistTrackUi>): List<ArtistTrackUi> {
        if (top.size >= 16 || artist.isBlank()) return top.take(16)
        fun same(t: String) = t.lowercase().replace(Regex("""\(.*?\)|\[.*?\]|-.*$"""), " ").replace(Regex("""\s+"""), " ").trim()
        val who = artist.lowercase().trim()
        val seen = top.mapTo(HashSet()) { same(it.song.title) }
        val more = Spotify.search(artist, types = listOf("track"), limit = 40).getOrNull()?.tracks?.items.orEmpty()
            .map { it.toSongModel() }
            .filter { s -> s.title.isNotBlank() && s.singer.split(",").any { it.trim().lowercase() == who } }
            .filter { seen.add(same(it.title)) }
            .map { ArtistTrackUi(song = it, playcount = null) }
        return (top + more).take(16)
    }

    /**
     * Loads the actual track list for an album. The UI navigates by album *name*
     * (the real Spotify id is lost during mapping), so we resolve the album via
     * search, then fetch its tracks. Uses GraphQL endpoints (not rate-limited).
     */
    private suspend fun loadAlbumSongs(albumName: String, artist: String = ""): Flow<Response<List<SongsModel>>> = flow {
        emit(Response.Loading())
        if (albumName.isBlank()) {
            emit(Response.Success(emptyList())); return@flow
        }
        if (!SpotifyTokenProvider.ensureCatalogToken(context)) {
            emit(Response.Error("Spotify not authenticated — set sp_dc cookie")); return@flow
        }
        // Two albums can share a name (different artists). Search the name and,
        // when we know the artist, pick the candidate whose artists match instead
        // of blindly taking the first (most-popular) result.
        val candidates = Spotify.search(
            if (artist.isBlank()) albumName else "$albumName $artist",
            types = listOf("album"),
            limit = 10,
        ).getOrNull()?.albums?.items.orEmpty()
        val albumId = pickAlbum(candidates, albumName, artist)?.id
        if (albumId.isNullOrBlank()) {
            emit(Response.Success(emptyList())); return@flow
        }
        Spotify.album(albumId).fold(
            onSuccess = { full -> emit(Response.Success(full.tracks?.items.orEmpty().map { it.toSongModel() })) },
            onFailure = { Log.e("Api", "getAlbumSongs failed", it); emit(Response.Error(it.message ?: "error")) },
        )
    }

    /**
     * Loads the real track list for a playlist by its Spotify id (daily mixes,
     * Discover Weekly, personalized playlists, etc). Uses the fetchPlaylist GQL
     * endpoint directly — keyed by id, so it returns the *actual* playlist
     * content rather than a best-effort name search.
     */
    suspend fun getPlaylistSongs(playlistId: String): Flow<Response<List<SongsModel>>> = flow {
        emit(Response.Loading())
        if (playlistId.isBlank()) {
            emit(Response.Success(emptyList())); return@flow
        }
        if (!SpotifyTokenProvider.ensureCatalogToken(context)) {
            emit(youTubeChart(playlistId)?.let { Response.Success(it) } ?: Response.Error("Couldn't load this playlist")); return@flow
        }
        // First page right away, then keep paging until the whole playlist is loaded.
        var loaded = false
        fetchAllPages(onPage = { items, _ ->
            loaded = true
            emit(Response.Success(items.mapNotNull { it.track?.toSongModel() }))
        }) { offset -> retrying { Spotify.playlistTracks(playlistId, limit = 100, offset = offset) } }
        if (!loaded) emit(youTubeChart(playlistId)?.let { Response.Success(it) } ?: Response.Error("Couldn't load this playlist"))
    }

    /**
     * "Your Library" — the user's actual saved Spotify albums plus their
     * playlists (followed + created), merged into one list. Uses the libraryV3
     * GQL endpoint (not rate-limited). Process-cached for instant re-entry.
     */
    suspend fun getLibrary(): Flow<Response<List<com.music.aalap.data.entity.LibraryEntry>>> = flow {
        HomeCache.library?.let { emit(Response.Success(it)) } ?: emit(Response.Loading())
        if (!SpotifyTokenProvider.ensureToken(context)) {
            if (HomeCache.library == null) emit(Response.Error("Spotify not authenticated — set sp_dc cookie"))
            return@flow
        }
        val albums = fetchAllPages { offset -> Spotify.myAlbums(limit = 50, offset = offset) }.map { a ->
            com.music.aalap.data.entity.LibraryEntry(
                spotifyId = a.id,
                name = a.name,
                subtitle = "Album • " + a.artists.joinToString(", ") { it.name },
                coverUri = a.images.firstOrNull()?.url ?: "",
                isPlaylist = false,
                artists = a.artists.joinToString(", ") { it.name },
            )
        }
        val playlists = fetchAllPages { offset -> Spotify.myPlaylists(limit = 50, offset = offset) }.map { p ->
            com.music.aalap.data.entity.LibraryEntry(
                spotifyId = p.id,
                name = p.name,
                subtitle = "Playlist" + (brandOwner(p.owner?.displayName)?.let { " • $it" } ?: ""),
                coverUri = p.images.firstOrNull()?.url ?: "",
                isPlaylist = true,
            )
        }
        // Pin "Liked Songs" first, exactly like the Spotify app.
        val liked = com.music.aalap.data.entity.LibraryEntry(
            spotifyId = LIKED_SONGS_ID,
            name = "Liked Songs",
            subtitle = "Playlist • Liked songs",
            coverUri = "https://misc.scdn.co/liked-songs/liked-songs-640.png",
            isPlaylist = true,
        )
        val merged = listOf(liked, DOWNLOADED_ENTRY) + playlists + albums
        HomeCache.library = merged
        emit(Response.Success(merged))
    }

    /**
     * The looping Spotify Canvas video URL for a track (or null). Process-cached
     * per track id — including negative results — so the player only fetches once.
     */
    suspend fun getCanvasUrl(trackId: String): String? {
        if (trackId.isBlank()) return null
        CanvasCache.map[trackId]?.let { return it.value }
        if (!SpotifyTokenProvider.ensureToken(context)) return null
        val url = runCatching { Spotify.canvasUrl(trackId) }.getOrNull()
        CanvasCache.map[trackId] = CanvasCache.Entry(url)
        return url
    }

    private object CanvasCache {
        class Entry(val value: String?)
        val map = java.util.concurrent.ConcurrentHashMap<String, Entry>()
    }

    /** The user's Spotify "Liked Songs" (saved tracks) as playable songs. */
    suspend fun getLikedSongs(): Flow<Response<List<SongsModel>>> = flow {
        emit(Response.Loading())
        if (!SpotifyTokenProvider.ensureToken(context)) {
            emit(Response.Error("Spotify not authenticated")); return@flow
        }
        // First page right away, then page through the whole library. The ids also
        // drive the local hearts, so unlikes made elsewhere on Spotify show up here.
        var loaded = false
        fetchAllPages(onPage = { items, total ->
            loaded = true
            val models = items.map { it.track.toSongModel() }
            com.music.aalap.data.preferences.syncSpotifyLikedSongIds(
                context, models.mapTo(HashSet()) { it.id.toString() }, complete = items.size >= total,
            )
            com.music.aalap.data.recommendation.engine.QueueEngine.rememberLiked(context, models)
            if (items.size >= total) {
                // Spotify sometimes sends a liked track as a bare id (no name, artist or
                // cover). Look those up once; any still blank are left out of Liked Songs.
                val repaired = models.map { m ->
                    if (m.title.isNotBlank() || m.spotifyTrackId.isBlank()) m
                    else Spotify.track(m.spotifyTrackId).getOrNull()?.toSongModel()?.takeIf { it.title.isNotBlank() } ?: m
                }
                YouTubeLibrary.saveSpotifyLiked(context, repaired.filter { it.title.isNotBlank() })
            }
            emit(Response.Success(models))
        }) { offset -> Spotify.likedSongs(limit = 50, offset = offset) }
        if (!loaded) emit(Response.Error("Couldn't load Liked Songs"))
    }

    /** The logged-in user's account (name, email, avatar, plan) for settings. */
    suspend fun getAccount(): Flow<Response<com.music.aalap.data.entity.AccountModel>> = flow {
        emit(Response.Loading())
        if (!SpotifyTokenProvider.ensureToken(context)) {
            emit(Response.Error("Spotify not authenticated")); return@flow
        }
        Spotify.me().fold(
            onSuccess = { u ->
                emit(Response.Success(com.music.aalap.data.entity.AccountModel(
                    name = u.displayName ?: u.id,
                    email = u.email ?: "",
                    imageUrl = u.images.firstOrNull()?.url ?: "",
                    plan = u.product?.replaceFirstChar { it.uppercase() } ?: "",
                )))
            },
            onFailure = { Log.e("Api", "getAccount failed", it); emit(Response.Error(it.message ?: "error")) },
        )
    }

    /** Loads playlist metadata (name, cover, owner, track count) by id. */
    suspend fun getPlaylist(playlistId: String): Flow<Response<AlbumsModel>> = flow {
        emit(Response.Loading())
        if (playlistId.isBlank()) {
            emit(Response.Error("missing playlist id")); return@flow
        }
        if (!SpotifyTokenProvider.ensureCatalogToken(context)) {
            emit(Response.Error("Spotify not authenticated — set sp_dc cookie")); return@flow
        }
        Spotify.playlist(playlistId).fold(
            onSuccess = { p ->
                emit(Response.Success(AlbumsModel(
                    id = stableId("playlist:${p.id}"),
                    artists = brandOwner(p.owner?.displayName) ?: "",
                    coverUri = p.images.firstOrNull()?.url ?: "",
                    name = p.name,
                    time = stripHtml(p.description),
                )))
            },
            onFailure = { Log.e("Api", "getPlaylist failed", it); emit(Response.Error(it.message ?: "error")) },
        )
    }

    /**
     * Spotify playlist descriptions come as HTML (e.g. `<a href=spotify:...>Rickey
     * F</a>, …`). Render to plain text — keep the link labels, drop the tags —
     * and decode entities so the UI doesn't show raw markup.
     */
    private fun stripHtml(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return androidx.core.text.HtmlCompat
            .fromHtml(raw, androidx.core.text.HtmlCompat.FROM_HTML_MODE_LEGACY)
            .toString()
            .trim()
    }

    /**
     * From a list of same/similar-named album candidates, prefer one whose name
     * matches exactly AND whose artist matches the requested one; fall back to a
     * name match, then an artist match, then the first result.
     */
    private fun pickAlbum(
        candidates: List<com.metrolist.spotify.models.SpotifyAlbum>,
        albumName: String,
        artist: String,
    ): com.metrolist.spotify.models.SpotifyAlbum? {
        if (candidates.isEmpty()) return null
        if (artist.isBlank()) {
            return candidates.firstOrNull { it.name.equals(albumName, ignoreCase = true) }
                ?: candidates.first()
        }
        val wantArtists = artist.split(",").map { it.trim().lowercase() }.filter { it.isNotBlank() }
        fun artistMatches(a: com.metrolist.spotify.models.SpotifyAlbum): Boolean {
            val names = a.artists.joinToString(" ") { it.name }.lowercase()
            return wantArtists.any { it.isNotBlank() && names.contains(it) }
        }
        val nameMatches = candidates.filter { it.name.equals(albumName, ignoreCase = true) }
        return nameMatches.firstOrNull { artistMatches(it) }
            ?: candidates.firstOrNull { artistMatches(it) }
            ?: nameMatches.firstOrNull()
            ?: candidates.first()
    }
}

/**
 * Follows a paged endpoint until every item is fetched, so libraries with more than
 * one page load completely. [onPage] sees the items so far after each page. A failed
 * page after the first ends the walk with what was loaded.
 */
internal suspend fun <T> fetchAllPages(
    onPage: suspend (itemsSoFar: List<T>, total: Int) -> Unit = { _, _ -> },
    fetch: suspend (offset: Int) -> kotlin.Result<com.metrolist.spotify.models.SpotifyPaging<T>>,
): List<T> {
    val first = fetch(0).getOrNull() ?: return emptyList()
    val items = first.items.toMutableList()
    onPage(items, first.total)
    var offset = first.items.size
    while (offset < first.total && first.items.isNotEmpty()) {
        val page = fetch(offset).getOrNull() ?: break
        if (page.items.isEmpty()) break
        items += page.items
        offset += page.items.size
        onPage(items, first.total)
    }
    return items
}
