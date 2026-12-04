package com.music.aalap.ui.screens

import com.music.aalap.ui.components.pressSquish
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.music.aalap.ui.components.SongOptionsSheet
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.aalap.R
import com.music.aalap.data.api.Response
import com.music.aalap.data.entity.SearchResults
import com.music.aalap.data.entity.SongsModel
import com.music.aalap.data.preferences.addLikedSongId
import com.music.aalap.data.preferences.isSongLiked
import com.music.aalap.data.preferences.removeLikedSongId
import com.music.aalap.di.SongPlayer
import com.music.aalap.ui.components.Loader
import com.music.aalap.ui.navigation.Routes
import com.music.aalap.ui.navigation.albumRoute
import com.music.aalap.ui.navigation.artistRoute
import com.music.aalap.ui.navigation.categoryRoute
import com.music.aalap.ui.navigation.showRoute
import com.music.aalap.ui.theme.AppBackground
import com.music.aalap.ui.theme.AppPalette
import com.music.aalap.ui.viewmodel.SearchViewModel


@RequiresApi(Build.VERSION_CODES.S)
@Composable
fun SearchScreen(navController: NavController) {
    val searchViewModel : SearchViewModel = hiltViewModel()
    val results by searchViewModel.results.collectAsState()

    // Results are live search hits (or empty); never gate the search UI on them.
    val searchResults = (results as? Response.Success)?.data ?: SearchResults()

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(AppBackground.toArgb()))
    ) {
        SumUpSearchScreen(navController = navController, searchResults, searchViewModel)
    }
}


@RequiresApi(Build.VERSION_CODES.S)
@OptIn(ExperimentalFoundationApi::class, ExperimentalGlideComposeApi::class)
@Composable
fun SumUpSearchScreen(
    navController: NavController,
    results: SearchResults,
    searchViewModel: SearchViewModel,
) {
    val context = LocalContext.current

    // Kept when you open an artist or album and come back, so your search is still there.
    var text by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf("")
    }
    // Recents are the *items opened from results* (songs/artists/albums), not the
    // typed queries, and only appear once the user taps into the search bar.
    var searchFocused by remember { mutableStateOf(false) }
    var recents by remember {
        mutableStateOf(com.music.aalap.data.preferences.getRecentItems(context))
    }
    val artistTop by searchViewModel.artistTop.collectAsState()
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    menuSong?.let { sel ->
        SongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            onDismiss = { menuSong = null },
        )
    }

    val recordRecent: (com.music.aalap.data.preferences.RecentItem) -> Unit = { item ->
        com.music.aalap.data.preferences.addRecentItem(context, item)
        recents = com.music.aalap.data.preferences.getRecentItems(context)
    }
    // Live Spotify search results for the current query.
    val searchedList = results.songs
    // One relevance-mixed list (songs, artists, albums interleaved) instead of
    // separate type sections — matches how most music apps present search.
    var filter by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(SearchFilter.ALL) }
    val available = remember(results) {
        buildSet {
            if (results.songs.isNotEmpty()) add(SearchFilter.SONGS)
            if (results.artists.isNotEmpty()) add(SearchFilter.ARTISTS)
            if (results.albums.isNotEmpty()) add(SearchFilter.ALBUMS)
            if (results.shows.isNotEmpty() || results.episodes.isNotEmpty()) add(SearchFilter.PODCASTS)
        }
    }
    var showAll by remember(text) { mutableStateOf(false) }
    val mixed = remember(results, filter, text) {
        mixSearchResults(results, text).filter { row ->
            when (filter) {
                SearchFilter.ALL -> true
                SearchFilter.SONGS -> row is SearchRow.Song
                SearchFilter.ARTISTS -> row is SearchRow.Artist
                SearchFilter.ALBUMS -> row is SearchRow.Album
                SearchFilter.PODCASTS -> row is SearchRow.Show
            }
        }
    }
    val showPodcasts = filter == SearchFilter.ALL || filter == SearchFilter.PODCASTS

    var refreshKey by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    // Pulling down only stretches and springs back: this page never refreshes on a pull.
    com.music.aalap.ui.components.AalapBounce(Modifier.fillMaxSize()) {
        LazyColumn(
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = com.music.aalap.ui.components.BottomClearance),
            modifier = Modifier
                .fillMaxSize()
                .background(Color(AppBackground.toArgb()))
                .statusBarsPadding()

        ){
            item {
                AalapSearchHeader()
            }
            stickyHeader {
                Column {
                    AalapSearchBar(text, onFocusChange = { searchFocused = it }, focusRequest = com.music.aalap.ui.navigation.SearchTabEvents.focus) {
                        text = it
                        searchViewModel.search(it)
                    }
                    if (text.isNotBlank()) SearchFilterChips(filter, available) { filter = it }
                }
            }

            if (text.isBlank()) {
                if (searchFocused && recents.isNotEmpty()) {
                    // ── Recent searches: the items the user opened (Spotify-style),
                    // shown only once the search bar is focused ──
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp, 16.dp, 16.dp, 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                "Recent searches",
                                color = com.music.aalap.ui.theme.TextPrimary,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                "Clear",
                                color = com.music.aalap.ui.theme.TextMuted,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) {
                                    com.music.aalap.data.preferences.clearRecentItems(context)
                                    recents = emptyList()
                                },
                            )
                        }
                    }
                    items(recents.size) { i ->
                        val item = recents[i]
                        RecentItemRow(
                            item = item,
                            onClick = {
                                when (item.type) {
                                    "song" -> {
                                        val songUrl = item.songUrl.ifBlank {
                                            SongPlayer.buildSpotifyPlayQuery(item.spotifyTrackId, item.name, item.singer)
                                        }.let { savedUrl ->
                                            if (
                                                item.spotifyTrackId.isNotBlank() &&
                                                !savedUrl.startsWith("spotify:track:")
                                            ) {
                                                SongPlayer.buildSpotifyPlayQuery(item.spotifyTrackId, item.name, item.singer)
                                            } else {
                                                savedUrl
                                            }
                                        }
                                        val song = SongsModel(
                                            item.songId, item.name, item.songAlbum, item.singer,
                                            item.image, songUrl, item.spotifyTrackId,
                                            explicit = item.explicit,
                                            durationMs = item.durationMs,
                                        )
                                        searchViewModel.startRadioFromSong(song)
                                        SongPlayer.playSong(song.url, context)
                                        searchViewModel.updateSongState(
                                            song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
                                    }
                                    "artist" -> navController.navigate(artistRoute(item.name, item.key.takeIf { it != item.name }.orEmpty()))
                                    "album" -> navController.navigate(albumRoute(item.name, item.singer))
                                    "show" -> navController.navigate(showRoute(item.key, item.name))
                                }
                            },
                            onRemove = {
                                com.music.aalap.data.preferences.removeRecentItem(context, item)
                                recents = com.music.aalap.data.preferences.getRecentItems(context)
                            },
                        )
                    }
                } else {
                    // ── Quick searches, moods and the Explore grid ──
                    item {
                        SearchExplore(navController, refreshKey) { q ->
                            text = q
                            searchViewModel.search(q)
                        }
                    }
                }
            } else {
                // No internet: say so, and that these are your downloads (not "no data").
                if (com.music.aalap.data.local.OfflineLists.noInternet) item(key = "offline-note") {
                    com.music.aalap.ui.components.OfflineNote(
                        if (results.songs.isEmpty()) "No internet, and none of your downloads match. Try another word, or connect to search everything."
                        else "No internet: showing your downloaded songs that match."
                    )
                }
                // The song you meant (the original, or the one whose lyrics you typed): big, on top.
                val topSong = results.topSong
                if (topSong != null && (filter == SearchFilter.ALL || filter == SearchFilter.SONGS)) item(key = "song-top") {
                    TopSongCard(topSong, results.topByLyrics, results.lyricLine, text) {
                        recordRecent(topSong.toRecentItem())
                        searchViewModel.startRadioFromSong(topSong)
                        SongPlayer.playSong(topSong.url, context)
                        searchViewModel.updateSongState(topSong.coverUri, topSong.title, topSong.singer, true, topSong.id, 0, topSong.album)
                    }
                }
                // Songs that go with the top one (YouTube Music's Up next for it), like YouTube's
                // related results: five, playable ones only.
                if (topSong != null && results.related.isNotEmpty() && filter == SearchFilter.ALL) {
                    item(key = "related-head") {
                        Text("Related to ${topSong.title}", color = com.music.aalap.ui.theme.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.padding(20.dp, 12.dp, 16.dp, 2.dp))
                    }
                    items(results.related.size, key = { i -> "related-" + results.related[i].id }) { i ->
                        val song = results.related[i]
                        SearchSongRow(song, results.related, searchViewModel, onPlayed = { recordRecent(song.toRecentItem()) }, onLongClick = { menuSong = song })
                    }
                }
                // Searched for an artist: the artist first, as a card that opens their page.
                val top = artistTop
                if (top != null && (filter == SearchFilter.ALL || filter == SearchFilter.ARTISTS)) item(key = "artist-top") {
                    ArtistTopSongs(top, onOpenArtist = {
                        recordRecent(com.music.aalap.data.preferences.RecentItem(
                            type = "artist",
                            key = top.artist.id.ifBlank { top.artist.name },
                            name = top.artist.name,
                            image = top.artist.coverUri,
                        ))
                        navController.navigate(artistRoute(top.artist.name, top.artist.id))
                    })
                }
                // Keyed rows glide into place when a filter (Songs, Artists…) changes the list.
                // The artist in the card above isn't listed a second time.
                val allRows = (if (top == null) mixed else mixed.filterNot { it is SearchRow.Artist && it.artist.name == top.artist.name })
                    .filterNot { topSong != null && it is SearchRow.Song && it.song.id == topSong.id }
                // The 10 best first; the rest (other versions, more songs) behind View more.
                val rows = if (showAll || filter != SearchFilter.ALL) allRows else allRows.take(10)
                items(rows.size, key = { i -> rows[i].key }) { i ->
                    Box(Modifier.animateItemPlacement(androidx.compose.animation.core.tween(300))) {
                    when (val row = rows[i]) {
                        is SearchRow.Song -> com.music.aalap.ui.components.SwipeToQueue(row.song) {
                            SearchSongRow(row.song, searchedList, searchViewModel, onPlayed = {
                                recordRecent(row.song.toRecentItem())
                            }, onLongClick = { menuSong = row.song })
                        }
                        is SearchRow.Artist -> SearchArtistRow(row.artist) {
                            recordRecent(com.music.aalap.data.preferences.RecentItem(
                                type = "artist",
                                key = row.artist.id.ifBlank { row.artist.name },
                                name = row.artist.name,
                                image = row.artist.coverUri,
                            ))
                            navController.navigate(artistRoute(row.artist.name, row.artist.id))
                        }
                        is SearchRow.Show -> SearchShowRow(row.show) {
                            recordRecent(com.music.aalap.data.preferences.RecentItem(
                                type = "show", key = row.show.id, name = row.show.name,
                                singer = row.show.publisher, image = row.show.coverUri,
                            ))
                            navController.navigate(showRoute(row.show.id, row.show.name))
                        }
                        is SearchRow.Album -> SearchAlbumRow(row.album) {
                            recordRecent(com.music.aalap.data.preferences.RecentItem(
                                type = "album",
                                key = row.album.name,
                                name = row.album.name,
                                singer = row.album.artists,
                                image = row.album.coverUri,
                            ))
                            navController.navigate(albumRoute(row.album.name, row.album.artists))
                        }
                    }
                    }
                }
                if (filter == SearchFilter.PODCASTS && results.shows.isEmpty() && results.episodes.isEmpty()) item(key = "no-podcasts") {
                    Text("No podcasts for this search yet. Try the show's name, or open Podcasts in Search for popular shows.",
                        color = com.music.aalap.ui.theme.TextMuted, fontSize = 14.sp, modifier = Modifier.padding(20.dp))
                }
                if (!showAll && filter == SearchFilter.ALL && allRows.size > rows.size) item(key = "view-more") {
                    Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                        Text(
                            "View more (${allRows.size - rows.size})",
                            color = com.music.aalap.ui.theme.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(com.music.aalap.ui.theme.Surface)
                                .clickable { showAll = true }.padding(horizontal = 22.dp, vertical = 10.dp),
                        )
                    }
                }
                // ── Podcast episodes ──
                if (showPodcasts && results.episodes.isNotEmpty()) {
                    item { SearchSectionHeader("Episodes") }
                    items(results.episodes.size) { i ->
                        val ep = results.episodes[i]
                        SearchSongRow(ep, results.episodes, searchViewModel, onPlayed = {
                            recordRecent(ep.toRecentItem())
                        }, onLongClick = { menuSong = ep })
                    }
                }
            }

        }
    }
}

/** A single row in the search results: a track, an artist, or an album. */
sealed class SearchRow {
    abstract val key: String
    data class Song(val song: SongsModel) : SearchRow() { override val key get() = "s:${song.id}" }
    data class Artist(val artist: com.music.aalap.data.entity.ArtistsModel) : SearchRow() { override val key get() = "a:${artist.id.ifBlank { artist.name }}" }
    data class Album(val album: com.music.aalap.data.entity.AlbumsModel) : SearchRow() { override val key get() = "l:${album.id}:${album.name}" }
    data class Show(val show: com.music.aalap.data.entity.PodcastModel) : SearchRow() { override val key get() = "p:${show.id}" }
}

/**
 * Interleaves the three result types into one list, weighted toward songs
 * (2 songs per artist+album cycle) so the list reads as mixed rather than
 * grouped, while songs — the most common search intent — stay prominent.
 */
private fun mixSearchResults(results: SearchResults, query: String = ""): List<SearchRow> {
    val songs = results.songs.iterator()
    val artists = results.artists.iterator()
    val albums = results.albums.iterator()
    val out = ArrayList<SearchRow>()
    val shows = results.shows.iterator()
    // Search is universal: a podcast you named (its name is what you typed, or close) goes first,
    // like an artist would, and other podcasts are mixed in, labelled "Podcast".
    fun norm(t: String) = t.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    val q = norm(query)
    results.shows.firstOrNull { q.length >= 3 && (norm(it.name) == q || norm(it.name).startsWith(q) || (q.startsWith(norm(it.name)) && norm(it.name).length >= 4)) }
        ?.let { out += SearchRow.Show(it) }
    while (songs.hasNext() || artists.hasNext() || albums.hasNext() || shows.hasNext()) {
        repeat(2) { if (songs.hasNext()) out += SearchRow.Song(songs.next()) }
        if (artists.hasNext()) out += SearchRow.Artist(artists.next())
        if (albums.hasNext()) out += SearchRow.Album(albums.next())
        if (shows.hasNext()) out += SearchRow.Show(shows.next())
    }
    return out.distinctBy { it.key } // unique keys for the animated list
}

/** Maps a tapped search-result song to a persisted recent item. */
private fun SongsModel.toRecentItem() = com.music.aalap.data.preferences.RecentItem(
    type = "song",
    key = spotifyTrackId.ifBlank { url },
    name = title,
    singer = singer,
    image = coverUri,
    songId = id,
    songAlbum = album,
    songUrl = url,
    spotifyTrackId = spotifyTrackId,
    explicit = explicit,
    durationMs = durationMs,
)

/** A recent item row (song/artist/album/show the user opened), with remove (x). */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun RecentItemRow(
    item: com.music.aalap.data.preferences.RecentItem,
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() }
            .padding(16.dp, 8.dp),
    ) {
        GlideImage(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(if (item.type == "artist") 100.dp else 6.dp)),
            model = item.image,
            contentScale = ContentScale.Crop,
            failure = placeholder(R.drawable.placeholder),
            loading = placeholder(R.drawable.placeholder),
            contentDescription = "",
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp, end = 8.dp),
        ) {
            Text(text = item.name, color = com.music.aalap.ui.theme.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            val subtitle = when (item.type) {
                "song" -> (if (item.songUrl.startsWith("episode:")) "Episode • ${item.singer}" else "Song • ${com.music.aalap.ui.components.shortArtists(item.singer, max = 1)}")
                "artist" -> "Artist"
                "album" -> "Album • ${item.singer}"
                "show" -> "Podcast" + (if (item.singer.isNotBlank()) " • ${item.singer}" else "")
                else -> ""
            }
            Text(text = subtitle, color = Color.Gray, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
        Icon(
            imageVector = Icons.Default.Close,
            tint = com.music.aalap.ui.theme.TextMuted,
            modifier = Modifier
                .size(20.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { onRemove() },
            contentDescription = "Remove",
        )
    }
}

@RequiresApi(Build.VERSION_CODES.S)
@OptIn(ExperimentalGlideComposeApi::class, ExperimentalFoundationApi::class)
@Composable
fun SearchSongRow(
    song: SongsModel,
    songList: List<SongsModel>,
    searchViewModel: SearchViewModel,
    onPlayed: () -> Unit = {},
    onLongClick: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    var isLiked by remember { mutableStateOf(isSongLiked(context, song.id.toString())) }
    val likeState = searchViewModel.likeState.value
    LaunchedEffect(likeState, com.music.aalap.data.preferences.likedVersion.collectAsState().value) { isLiked = isSongLiked(context, song.id.toString()) }
    val currentPlayingIndicatorColor =
        if (song.id == searchViewModel.currentSongId.value) Color(AppPalette.toArgb()) else com.music.aalap.ui.theme.TextPrimary

    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp, 8.dp)
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onLongClick = onLongClick,
                onClick = {
                    onPlayed()
                    // Start a radio from the tapped track (queue = this song + Spotify
                    // recommendations) rather than queuing the whole search list.
                    searchViewModel.startRadioFromSong(song)
                    SongPlayer.playSong(song.url, context)
                    searchViewModel.updateSongState(
                        song.coverUri,
                        song.title,
                        song.singer,
                        true,
                        song.id,
                        0,
                        song.album,
                    )
                },
            ),
    ) {
        Row(
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f).padding(end = 8.dp),
        ) {
            GlideImage(
                modifier = Modifier
                    .padding(0.dp, 0.dp, 10.dp, 0.dp)
                    .size(48.dp)
                    .clip(RoundedCornerShape(6.dp)),
                model = song.coverUri,
                contentScale = ContentScale.Crop,
                failure = placeholder(R.drawable.placeholder),
                loading = placeholder(R.drawable.placeholder),
                contentDescription = "",
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(text = song.title, color = currentPlayingIndicatorColor, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                // One name + "& 3 more" leaves room for the tags on the right; "…" if it still doesn't fit.
                Text(text = (if (song.url.startsWith("episode:")) "Episode • ${song.singer}" else "Song • ${com.music.aalap.ui.components.shortArtists(song.singer, max = 1)}"), color = Color.Gray, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
        // The tag ("Liked", "Your taste"…) says it all; like/unlike stays in the long-press menu.
        com.music.aalap.ui.components.SongTasteTag(song)
    }
}

@Composable
fun SearchSectionHeader(title: String) {
    Text(
        text = title,
        color = com.music.aalap.ui.theme.TextPrimary,
        fontSize = 18.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(16.dp, 18.dp, 16.dp, 4.dp),
    )
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun SearchShowRow(show: com.music.aalap.data.entity.PodcastModel, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp, 8.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() },
    ) {
        GlideImage(
            modifier = Modifier
                .padding(0.dp, 0.dp, 10.dp, 0.dp)
                .size(48.dp)
                .clip(RoundedCornerShape(6.dp)),
            model = show.coverUri,
            contentScale = ContentScale.Crop,
            failure = placeholder(R.drawable.placeholder),
            loading = placeholder(R.drawable.placeholder),
            contentDescription = "",
        )
        Column {
            Text(text = show.name, color = com.music.aalap.ui.theme.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            Text(
                text = "Podcast" + (if (show.publisher.isNotBlank()) " • ${show.publisher}" else ""),
                color = Color.Gray, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1,
            )
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun SearchArtistRow(artist: com.music.aalap.data.entity.ArtistsModel, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp, 8.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() },
    ) {
        GlideImage(
            modifier = Modifier
                .padding(0.dp, 0.dp, 10.dp, 0.dp)
                .size(48.dp)
                .clip(RoundedCornerShape(100.dp)),
            model = artist.coverUri,
            contentScale = ContentScale.Crop,
            failure = placeholder(R.drawable.placeholder),
            loading = placeholder(R.drawable.placeholder),
            contentDescription = "",
        )
        Column {
            Text(text = artist.name, color = com.music.aalap.ui.theme.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(text = "Artist", color = Color.Gray, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun SearchAlbumRow(album: com.music.aalap.data.entity.AlbumsModel, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp, 8.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() },
    ) {
        GlideImage(
            modifier = Modifier
                .padding(0.dp, 0.dp, 10.dp, 0.dp)
                .size(48.dp)
                .clip(RoundedCornerShape(6.dp)),
            model = album.coverUri,
            contentScale = ContentScale.Crop,
            failure = placeholder(R.drawable.placeholder),
            loading = placeholder(R.drawable.placeholder),
            contentDescription = "",
        )
        Column {
            Text(text = album.name, color = com.music.aalap.ui.theme.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(text = "Album • ${album.artists}", color = Color.Gray, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

/** The artist you searched for: photo, name and "Artist", a tap opens their page. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun ArtistTopSongs(top: SearchViewModel.ArtistTop, onOpenArtist: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(16.dp, 10.dp, 16.dp, 6.dp)
            .pressSquish(0.97f)
            .clip(RoundedCornerShape(20.dp)).background(com.music.aalap.ui.theme.Surface)
            .clickable { onOpenArtist() }.padding(14.dp),
    ) {
        GlideImage(
            model = top.artist.coverUri, contentDescription = top.artist.name, contentScale = ContentScale.Crop,
            failure = placeholder(R.drawable.placeholder), loading = placeholder(R.drawable.placeholder),
            modifier = Modifier.size(76.dp).clip(androidx.compose.foundation.shape.CircleShape),
        )
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text("ARTIST", color = com.music.aalap.ui.theme.Saffron, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            // Long names get smaller, then "…", instead of being cut mid-letter.
            val n = top.artist.name.length
            Text(
                top.artist.name, color = com.music.aalap.ui.theme.TextPrimary,
                fontSize = when { n <= 14 -> 20.sp; n <= 20 -> 17.sp; else -> 15.sp }, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            Text("Songs, albums and more", color = com.music.aalap.ui.theme.TextMuted, fontSize = 12.sp)
        }
        Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = com.music.aalap.ui.theme.TextMuted)
    }
}

/**
 * The top result when you searched for a song: the original (or the song whose lyrics you typed),
 * bigger than the rest, like the artist card. A tap plays it.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun TopSongCard(song: SongsModel, byLyrics: Boolean, lyricLine: String = "", query: String = "", onPlay: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(16.dp, 10.dp, 16.dp, 6.dp).clip(RoundedCornerShape(20.dp)).background(com.music.aalap.ui.theme.Surface).clickable { onPlay() }) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(14.dp),
    ) {
        GlideImage(
            model = song.coverUri, contentDescription = song.title, contentScale = ContentScale.Crop,
            failure = placeholder(R.drawable.placeholder), loading = placeholder(R.drawable.placeholder),
            modifier = Modifier.size(84.dp).clip(RoundedCornerShape(14.dp)),
        )
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(if (byLyrics) "MATCHES THE LYRICS" else "TOP RESULT", color = com.music.aalap.ui.theme.Saffron,
                fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
            Text(song.title, color = com.music.aalap.ui.theme.TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Text("Song • " + com.music.aalap.ui.components.shortArtists(song.singer, max = 2), color = com.music.aalap.ui.theme.TextMuted,
                fontSize = 12.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(44.dp).clip(androidx.compose.foundation.shape.CircleShape).background(com.music.aalap.ui.theme.Saffron),
        ) {
            Icon(painterResource(R.drawable.play_svgrepo_com), contentDescription = "Play", tint = com.music.aalap.ui.theme.OnSaffron, modifier = Modifier.size(18.dp))
        }
    }
    // The lyric line you typed, your words in colour (as YouTube shows it).
    if (lyricLine.isNotBlank()) {
        val typed = com.music.aalap.data.api.LyricMatch.words(query).map(com.music.aalap.data.api.LyricMatch::skeleton).toSet()
        val text = androidx.compose.ui.text.buildAnnotatedString {
            Regex("[\\p{L}\\p{M}\\p{N}']+|[^\\p{L}\\p{M}\\p{N}']+").findAll(lyricLine).forEach { m ->
                val w = m.value
                // By sound, so your English letters light up the Devanagari word too.
                if (com.music.aalap.data.api.LyricMatch.words(com.music.aalap.data.api.LyricMatch.latin(w)).any { com.music.aalap.data.api.LyricMatch.skeleton(it) in typed })
                    pushStyle(androidx.compose.ui.text.SpanStyle(color = com.music.aalap.ui.theme.Saffron, fontWeight = FontWeight.SemiBold)).also { append(w); pop() }
                else append(w)
            }
        }
        Text("“", color = com.music.aalap.ui.theme.Saffron, fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 16.dp, top = 0.dp))
        Text(text, color = com.music.aalap.ui.theme.TextPrimary, fontSize = 15.sp, lineHeight = 21.sp,
            fontStyle = androidx.compose.ui.text.font.FontStyle.Italic, maxLines = 3,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp))
    }
    }
}
