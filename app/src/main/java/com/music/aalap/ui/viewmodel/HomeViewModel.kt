package com.music.aalap.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.music.aalap.data.api.Response
import com.music.aalap.data.entity.AlbumsModel
import com.music.aalap.data.entity.ArtistsModel
import com.music.aalap.data.entity.HomeFeedModel
import com.music.aalap.ui.repository.AppRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val repository: AppRepository,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
)  : ViewModel() {

    // ── Daily discovery (moods / charts are static lists; these are fetched) ──
    private val _dailyPicks = MutableStateFlow<List<com.music.aalap.data.entity.SongsModel>>(emptyList())
    val dailyPicks: StateFlow<List<com.music.aalap.data.entity.SongsModel>> = _dailyPicks
    private val _favourites = MutableStateFlow<List<com.music.aalap.data.entity.SongsModel>>(emptyList())
    val favourites: StateFlow<List<com.music.aalap.data.entity.SongsModel>> = _favourites
    /** Bumped each time a refresh finishes (Home plays its bounce-in then). */
    val refreshGen = MutableStateFlow(0)
    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing
    /** 6-hour window the page was last built for; a new window triggers a rebuild. */
    private var loadedWindow: String? = null


    private val _albums : MutableStateFlow<Response<List<AlbumsModel>>> = MutableStateFlow(Response.Loading())
    val albums : StateFlow<Response<List<AlbumsModel>>> = _albums

    private val _artists : MutableStateFlow<Response<List<ArtistsModel>>> = MutableStateFlow(Response.Loading())
    val artists : StateFlow<Response<List<ArtistsModel>>> = _artists

    private val _home : MutableStateFlow<Response<HomeFeedModel>> = MutableStateFlow(Response.Loading())
    val home : StateFlow<Response<HomeFeedModel>> = _home

    // ── Sections made from all your music (Spotify + YouTube Music + Aalap + imports) ──
    private val M = com.music.aalap.data.recommendation.HomeMixes
    /** Quick picks, each tagged with why it's there (Trending, Top hit, Liked, Your taste…). */
    val quickPicks = MutableStateFlow<List<com.music.aalap.data.recommendation.HomeMixes.TodaySong>>(emptyList())
    /** Loading, ready, nothing found, or failed (with nothing to show): see [PicksStatus]. */
    val quickPicksStatus = MutableStateFlow(PicksStatus.LOADING)
    val recentlyPlayed = MutableStateFlow<List<com.music.aalap.data.entity.SongsModel>>(emptyList())
    val jumpBackIn = MutableStateFlow<List<com.music.aalap.data.entity.HomeItem>>(emptyList())
    val dailyMixes = MutableStateFlow<List<com.music.aalap.data.recommendation.HomeMixes.Mix>>(emptyList())
    val stations = MutableStateFlow<List<ArtistsModel>>(emptyList())
    val newReleases = MutableStateFlow<List<com.music.aalap.data.entity.LibraryEntry>>(emptyList())
    val today = MutableStateFlow<List<com.music.aalap.data.recommendation.HomeMixes.TodaySong>>(emptyList())
    val releaseRadar = MutableStateFlow<List<com.music.aalap.data.entity.SongsModel>>(emptyList())

    private fun loadUnified(force: Boolean = false, skipQuickPicks: Boolean = false) = viewModelScope.launch(Dispatchers.IO) {
        recentlyPlayed.value = M.recentlyPlayed(appContext)
        _favourites.value = M.allTimeFavourites(appContext)
        launch { runCatching { jumpBackIn.value = M.jumpBackIn(appContext) } }
        if (!skipQuickPicks) launch { loadQuickPicks(force) }
        // Yesterday's Aaj ka Aalap shows until today's is ready (the card was empty meanwhile).
        if (today.value.isEmpty()) runCatching { M.todayKept() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { today.value = it }
        launch { runCatching { today.value = M.todayPlaylist(appContext) } }
        launch { runCatching { stations.value = M.artistStations(appContext) } }
        launch {
            runCatching { newReleases.value = M.newReleases(appContext) }
            // Built once a week from those releases; the other days it's read from the phone.
            runCatching {
                releaseRadar.value = com.music.aalap.data.recommendation.ReleaseRadar.forWeek(
                    appContext, newReleases.value.map { it.spotifyId to it.name })
            }
        }
        launch { runCatching { dailyMixes.value = M.dailyMixes(appContext, force) } }
        launch { runCatching { com.music.aalap.data.api.SpotifyTaste.refreshIfDue(appContext) } }
        // Your Mix is rebuilt in the background every 3 hours, ready before you tap it.
        launch { runCatching { M.yourMix(appContext) } }
    }

    private suspend fun loadQuickPicks(force: Boolean) {
        // The last picks show at once (any day's); today's replace them when they're made. Home's
        // grid used to stay on "loading" until then: minutes, after a few days away.
        if (quickPicks.value.isEmpty()) runCatching { M.tagged(appContext, M.quickPicksKept(appContext)) }.getOrNull()
            ?.takeIf { it.isNotEmpty() }?.let { quickPicks.value = it; quickPicksStatus.value = PicksStatus.READY }
        if (quickPicks.value.isEmpty()) quickPicksStatus.value = PicksStatus.LOADING
        val result = runCatching { M.tagged(appContext, M.quickPicks(appContext, force)) }
        result.exceptionOrNull()?.let { android.util.Log.w("HomeViewModel", "quick picks failed: $it") }
        applyQuickPicks(result)
    }

    private fun applyQuickPicks(result: Result<List<com.music.aalap.data.recommendation.HomeMixes.TodaySong>>) {
        quickPicksStatus.value = PicksStatus.after(quickPicks.value.size, result)
        if (PicksStatus.replaces(result)) quickPicks.value = result.getOrThrow()
    }

    /** "Try again" on an empty or failed Quick picks section. */
    fun retryQuickPicks() = viewModelScope.launch(Dispatchers.IO) { loadQuickPicks(force = true) }

    /** Home came back on screen: Recently played and favourites change with every play. */
    fun onResumeRefresh() = viewModelScope.launch(Dispatchers.IO) {
        if (_home.value is Response.Error) fetchHome()
        if (today.value.isEmpty()) launch { runCatching { today.value = M.todayPlaylist(appContext) } }
        if (quickPicks.value.isEmpty()) launch { loadQuickPicks(false) }
        // Picks that came back empty (no connection, Spotify busy) get another go, not a day's wait.
        if (_dailyPicks.value.isEmpty()) loadDiscovery()
        recentlyPlayed.value = M.recentlyPlayed(appContext)
        _favourites.value = M.allTimeFavourites(appContext)
    }


    init {
        fetchHome()
        fetchArtists()
        fetchAlbums()
        loadDiscovery()
        loadUnified()
        // Left open past midnight (or into the next 6-hour window), Home still moves on:
        // a cheap check every few minutes rebuilds the daily sections when the window changes.
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(5 * 60_000L)
                // Not while Aalap is in the background: it rebuilt every section (dozens of
                // requests) with nobody looking. Home checks again when it comes back.
                if (com.music.aalap.MyApplication.isInForeground) refreshIfNewDay()
            }
        }
    }

    private fun loadDiscovery() = viewModelScope.launch(Dispatchers.IO) {
        loadedWindow = com.music.aalap.data.api.Discover.currentWindow()
        _dailyPicks.value = com.music.aalap.data.api.Discover.dailyPicks(appContext)
    }

    /** Called when Home comes back on screen: rebuild if a new window started since. */
    fun refreshIfNewDay() {
        if (loadedWindow != com.music.aalap.data.api.Discover.currentWindow()) refresh(force = false)
    }

    /** Pull-to-refresh: reload the Spotify feed and rebuild today's discovery. */
    fun refresh(force: Boolean = true) = viewModelScope.launch(Dispatchers.IO) {
        _refreshing.value = true
        if (force) {
            com.music.aalap.data.api.Discover.clearToday(appContext)
            com.music.aalap.data.api.Api.HomeCache.clear()
        }
        // The spinner waits only for what you see first (new Quick picks and the feed),
        // and never more than 6 s; the slower mixes keep rebuilding in the background.
        // New Quick picks are held back and shown together with the bounce, not before it.
        val feed = fetchHome()
        var fresh: List<com.music.aalap.data.recommendation.HomeMixes.TodaySong>? = null
        // Picks that arrive after the spinner gave up are shown when they come (they were made
        // and saved, but the page kept the old ones until Home was opened again).
        val spinnerDone = java.util.concurrent.atomic.AtomicBoolean(false)
        val quick = launch {
            val result = runCatching { M.tagged(appContext, M.quickPicks(appContext, force)) }
            fresh = result.getOrNull()
            if (spinnerDone.get()) { applyQuickPicks(result); if (PicksStatus.replaces(result)) refreshGen.value++ }
            else if (!PicksStatus.replaces(result)) applyQuickPicks(result)
        }
        loadDiscovery()
        if (force) launch { runCatching { dailyMixes.value = M.dailyMixes(appContext, true) } }
        kotlinx.coroutines.withTimeoutOrNull(6_000) { quick.join(); feed.join() }
        spinnerDone.set(true)
        _refreshing.value = false
        // One moment: new picks in, bounce starts.
        fresh?.takeIf { it.isNotEmpty() }?.let { quickPicks.value = it; quickPicksStatus.value = PicksStatus.READY }
        refreshGen.value++
        loadUnified(force = false, skipQuickPicks = true)
    }

    private fun fetchHome() = viewModelScope.launch(Dispatchers.IO) {
        repository.provideHomeFeed().collect { feed ->
            // While refreshing, keep the page on screen instead of flashing the skeleton;
            // a failed refresh also keeps what was there.
            val showing = _home.value is Response.Success
            if (showing && feed !is Response.Success) return@collect
            _home.value = feed
        }
    }

    private fun fetchAlbums() = viewModelScope.launch(Dispatchers.IO) {
            repository.provideAlbums().collect{ album ->
                _albums.value = album as Response<List<AlbumsModel>>
            }
    }

    private fun fetchArtists() = viewModelScope.launch(Dispatchers.IO) {
        repository.provideArtists().collect { artist ->
            _artists.value = artist as Response<List<ArtistsModel>>
        }
    }



}