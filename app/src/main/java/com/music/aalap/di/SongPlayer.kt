package com.music.aalap.di

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.metrolist.innertube.YouTube
import com.metrolist.innertube.models.SongItem
import com.metrolist.innertube.utils.YouTubeUrlParser
import com.metrolist.music.constants.AudioQuality
import com.metrolist.music.utils.YTPlayerUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin

/**
 * Plays audio resolved from YouTube. The `song` argument is a "title artist"
 * search query (set by the Spotify-backed data layer): it's matched to a
 * YouTube video, whose stream URL is resolved via the ported [YTPlayerUtils]
 * flow (cipher / PoToken / sabr) and handed to ExoPlayer.
 */
object SongPlayer {
    private const val TAG = "SongPlayer"
    private const val SPOTIFY_TRACK_PREFIX = "spotify:track:"
    private var player: ExoPlayer? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Cache of resolved stream URLs keyed by the "title artist" query, so replays
    // and prefetched neighbours start instantly instead of re-hitting the network.
    // Links are forgotten after two hours: YouTube's expire after about six, and with the app kept
    // in memory for days an old one failed first (a pause, then a fresh lookup) on the next play.
    private val streamCache = TimedLinks()

    private class TimedLinks {
        private val links = CappedMap<String, Pair<String, Long>>()
        private fun now() = android.os.SystemClock.elapsedRealtime()
        operator fun get(song: String): String? =
            links[song]?.takeIf { now() - it.second < 2 * 60 * 60_000L }?.first ?: run { links.remove(song); null }
        operator fun set(song: String, url: String) { links[song] = url to now() }
        fun remove(song: String) { links.remove(song) }
        fun containsKey(song: String) = get(song) != null
    }
    // Which engine each cached stream came from ("YouTube", "Lossless • …") so a
    // cache hit can restore the correct source badge.
    private val sourceCache = CappedMap<String, String>()

    // ── Lossless (SpotiFLAC) ──
    // When enabled, playback first tries to resolve a lossless FLAC stream (Tidal/
    // Amazon via SpotiFLAC's free community proxies) for the current track and only
    // falls back to YouTube if no FLAC is available or the proxies are throttled.
    // Trades a little first-tap latency for true lossless audio.
    @Volatile var losslessStreaming = true

    /** How long the last resorts (lossless, loose JioSaavn match) get together, after everything else failed. */
    private const val LAST_RESORT_MS = 10_000L
    @Volatile var losslessHiRes = true

    // Source kill-switches. The Spotify web player is currently broken (off).
    // YouTube is the last-resort fallback, kept on so tracks SpotiFLAC misses or
    // can't serve during a proxy cooldown still play — with the wrong-song guards
    // (videoId match check + artist/title scoring + candidate fallback).
    @Volatile var webPlayerEnabled = false
    @Volatile var youtubeEnabled = true

    // Soulseek P2P as the last lossless fallback (see SoulseekSource).
    @Volatile var soulseekEnabled = true

    // Which engine is feeding the CURRENT track, for the on-screen source badge.
    // "Lossless" (SpotiFLAC: Tidal/Qobuz/Amazon) is NOT Spotify — surfaced so the
    // user knows real Spotify vs a lossless mirror vs the YouTube fallback.
    // Compose state, so the player shows a change by itself (it used to be picked up by the
    // progress timer rebuilding the whole player page every half second).
    var currentSource: String by androidx.compose.runtime.mutableStateOf("YouTube")
        private set
    // Human-readable quality of the CURRENT stream (e.g. "FLAC 16-bit",
    // "OPUS 141 kbps"), shown next to the source badge.
    var currentQuality: String by androidx.compose.runtime.mutableStateOf("")
        private set
    private val qualityCache = CappedMap<String, String>()
    // Maps a "title artist" play query -> the track's real Spotify id, so the
    // lossless resolver can be seeded from a play site that only has the query.
    // Populated centrally whenever the queue changes (see CurrentSongState).
    private val trackIdRegistry = CappedMap<String, String>()
    private val alternativeKeyRegistry = CappedMap<String, String>()

    /** The play query registered for a Spotify track id (reverse of [registerLossless]). */
    fun queryForTrackId(spotifyId: String): String? =
        trackIdRegistry.entries.firstOrNull { it.value == spotifyId }?.key

    /** Register query→spotifyTrackId pairs so lossless can be resolved by query. */
    fun registerLossless(pairs: List<Pair<String, String>>) {
        pairs.forEach { (query, spotifyId) ->
            if (query.isNotBlank() && spotifyId.isNotBlank()) trackIdRegistry[query] = spotifyId
        }
    }

    fun registerAlternativeKeys(pairs: List<Pair<String, String>>) {
        pairs.forEach { (query, key) ->
            if (query.isNotBlank() && key.isNotBlank()) alternativeKeyRegistry[query] = key
        }
    }

    // Whether each play query is the explicit version on Spotify, so the YouTube
    // fallback can pick the matching (explicit vs clean) edit.
    private val explicitRegistry = CappedMap<String, Boolean>()

    /** Register query→explicit pairs (populated whenever the queue changes). */
    fun registerExplicit(pairs: List<Pair<String, Boolean>>) {
        pairs.forEach { (query, explicit) ->
            if (query.isNotBlank()) explicitRegistry[query] = explicit
        }
    }

    // Expected track length (ms) per query, from Spotify — lets the YouTube match
    // reject a same-title song by a different artist (different duration).
    private val durationRegistry = CappedMap<String, Int>()

    /** Register query→durationMs pairs (populated whenever the queue changes). */
    fun registerDuration(pairs: List<Pair<String, Int>>) {
        pairs.forEach { (query, ms) ->
            if (query.isNotBlank() && ms > 0) durationRegistry[query] = ms
        }
    }

    data class TrackMatchMetadata(
        val title: String,
        val artist: String,
        val album: String,
        val isrc: String = "",
    )

    private val metadataRegistry =
        CappedMap<String, TrackMatchMetadata>()
    // GQL track objects do not consistently carry the explicit flag. Keep this
    // separate from explicitRegistry so the model's default `false` is not
    // mistaken for a confirmed clean track.
    private val spotifyMetadataRepaired = cappedSet<String>()

    /** Register query→Spotify metadata pairs for strict YouTube result scoring. */
    fun registerMetadata(pairs: List<Pair<String, TrackMatchMetadata>>) {
        pairs.forEach { (query, meta) ->
            if (query.isNotBlank() && meta.title.isNotBlank()) metadataRegistry[query] = meta
        }
    }
    // Tracks which query is the latest play request so a slow resolve for an old
    // tap doesn't clobber a newer one (fast switching).
    @Volatile private var currentRequest: String = ""
    // Next queue track already appended to the player (its play query), so ExoPlayer
    // moves on by itself without passing through ENDED/IDLE (#67: Android Auto left
    // Now Playing on that gap). Null when nothing is queued ahead.
    @Volatile private var preloadedNext: String? = null
    @Volatile private var preloading = false

    /** Fired (main thread) when the player moved on to the preloaded track [query]. */
    @Volatile var onPreloadedTrackStarted: ((query: String) -> Unit)? = null

    // Request and position of the last re-resolve after a mid-play error.
    @Volatile private var retriedRequest: String? = null
    @Volatile private var retriedAtMs: Long = 0L

    // Latest track metadata (title / artist / cover URL) so the MediaItem we build
    // carries it into the system media notification. Set via [setNowPlayingMeta]
    // (driven by CurrentSongState) just before / as playback starts.
    @Volatile private var metaTitle: String = ""
    @Volatile private var metaArtist: String = ""
    @Volatile private var metaCover: String = ""

    fun setNowPlayingMeta(title: String, artist: String, coverUri: String) {
        metaTitle = title
        metaArtist = artist
        metaCover = coverUri
    }

    /**
     * Build a stable playback identity for Spotify tracks. The full value is used
     * as cache/registry key, while only the text after "|" is sent to YouTube
     * search. This prevents same-title/same-artist tracks from reusing each
     * other's resolved stream.
     */
    fun buildSpotifyPlayQuery(spotifyTrackId: String, title: String, artist: String): String =
        com.music.aalap.PlayQuery.build(spotifyTrackId, title, artist)

    private val featSearchPattern = Regex("""\s*[\(\[]\s*(feat|ft)\..*?[\)\]]""", RegexOption.IGNORE_CASE)

    /** What the queue registered for [song], so lossless matching needs no Spotify lookup. */
    private fun losslessTrackInfo(song: String): com.music.aalap.lossless.LosslessSource.TrackInfo {
        val meta = metadataRegistry[song] ?: return com.music.aalap.lossless.LosslessSource.TrackInfo()
        return com.music.aalap.lossless.LosslessSource.TrackInfo(
            title = meta.title,
            artist = meta.artist.substringBefore(",").trim(),
            durationSec = (durationRegistry[song] ?: 0) / 1000,
            isrc = meta.isrc,
        )
    }

    private fun cleanSpotifySearchTitle(title: String): String =
        title.replace(featSearchPattern, "").trim()

    private fun searchTextForPlayback(song: String): String =
        if (song.startsWith(SPOTIFY_TRACK_PREFIX) && song.contains('|')) {
            song.substringAfter('|').ifBlank { song }
        } else {
            song
        }

    private fun spotifyTrackIdForPlayback(song: String): String? =
        if (song.startsWith(SPOTIFY_TRACK_PREFIX)) {
            song.removePrefix(SPOTIFY_TRACK_PREFIX).substringBefore('|').takeIf { it.isNotBlank() }
        } else {
            null
        }

    fun videoIdFromYouTubeLink(text: String): String? =
        YouTubeUrlParser.extractVideoId(text)
            ?: text.trim().takeIf { it.matches(Regex("""[A-Za-z0-9_-]{11}""")) }

    fun invalidateResolvedStream(song: String) {
        streamCache.remove(song)
        sourceCache.remove(song)
        qualityCache.remove(song)
    }

    fun playSong(song: String, context: Context) {
        Log.d(TAG, "playSong: $song")
        val appContext = context.applicationContext
        appCtx = appContext
        currentRequest = song
        retriedRequest = null
        preloadedNext = null
        // A manual play (tap / next / prev) supersedes any in-flight crossfade.
        cancelCrossfade()
        // Do not keep the previous track audible while this request resolves.
        // Otherwise the UI can show the newly tapped track while old audio keeps
        // playing for several seconds, or forever if resolution fails. A short
        // fade-out (instead of a hard cut) makes skipping feel smooth.
        fadeOutThenClear()

        // Offline: only downloaded / local songs can play. Skip past the rest of the
        // queue (bounded, so a queue with nothing downloaded stops instead of looping).
        if (com.music.aalap.data.preferences.OfflineState.isOffline && !playableOffline(song, appContext)) {
            offlineSkips++
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (offlineSkips == 1) android.widget.Toast.makeText(
                    appContext, "You're offline — skipping songs that aren't downloaded", android.widget.Toast.LENGTH_SHORT,
                ).show()
                if (offlineSkips <= MAX_OFFLINE_SKIPS) {
                    onStreamFailed?.invoke(song)
                } else {
                    offlineSkips = 0
                    boundState?.updatePlayingState(false)
                    android.widget.Toast.makeText(
                        appContext, "Nothing else here is downloaded", android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            return
        }
        offlineSkips = 0

        // Podcast episodes are encoded as "episode:<id>" queries — play them via the
        // Spotify web player's episode page (same engine as tracks).
        if (song.startsWith("episode:") && webPlayerEnabled && SpotifyWebPlayer.canPlay &&
            com.music.aalap.data.preferences.isWebPlaybackEnabled(appContext)
        ) {
            runCatching { player?.pause() }
            currentSource = "Spotify"
            currentQuality = ""
            SpotifyWebPlayer.playEpisode(song.removePrefix("episode:"))
            return
        }

        // Downloaded tracks ALWAYS play the local file — even with Spotify web
        // playback on. (Web is now the default and used to run first, so a
        // downloaded track streamed from Spotify instead of playing offline.)
        val downloadedPath = com.music.aalap.data.preferences.downloadedPathForQuery(appContext, song)
        if (downloadedPath == null && webPlayerEnabled &&
            // Experimental: stream through Spotify's own web player (real Spotify audio,
            // no bypass) when enabled AND the device WebView has Widevine. Otherwise
            // fall through to the normal YouTube/FLAC engine so playback is never silent.
            com.music.aalap.data.preferences.isWebPlaybackEnabled(appContext) &&
            SpotifyWebPlayer.canPlay
        ) {
            val spotifyId = trackIdRegistry[song] ?: spotifyTrackIdForPlayback(song)
            if (spotifyId != null) {
                Log.d(TAG, "playSong: via the Spotify web player")
                runCatching { player?.pause() }
                currentSource = "Spotify"
                currentQuality = ""
                SpotifyWebPlayer.play(spotifyId)
                return
            }
            Log.w(TAG, "web playback on but no Spotify id for query: $song — using fallback engine")
        }
        // The next song gets ready at the same time: if this one can't be found anywhere, the
        // skip to it is quick instead of a second long search.
        boundState?.queue?.value?.let { q ->
            val at = q.indexOfFirst { it.url == song }
            q.getOrNull(at + 1)?.takeIf { at >= 0 }?.let { next -> prefetch(next.url, appContext) }
        }
        finding = song
        scope.launch {
            try {
                if (wantsQuickStart(song, appContext)) {
                    quickStartThenUpgrade(song, appContext)
                    return@launch
                }
                val streamUrl = resolveStreamUrl(song, appContext, forPlayback = true) ?: run {
                    // No source has this exact song: say so and play the next one.
                    streamFailed(song, appContext)
                    return@launch
                }
                // A newer tap superseded this one while we were resolving — drop it.
                if (currentRequest != song) return@launch
                startStream(song, streamUrl, appContext)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e(TAG, "playSong failed for query: $song", e)
                // Finding it went wrong (a network error, say): move on rather than go silent.
                streamFailed(song, appContext)
            }
        }
    }

    private suspend fun startStream(song: String, streamUrl: String, appContext: Context, mimeType: String? = streamMimeType(streamUrl)) {
        withContext(Dispatchers.Main) {
            if (currentRequest != song) return@withContext
            ensurePlayer(appContext)
            // A still-running fade-out from the previous track must not clear this one.
            fadeJob?.cancel()
            player!!.setMediaItem(buildMediaItem(streamUrl, mimeType))
            player!!.prepare()
            // Restored session: continue from where the last run stopped.
            if (song == restoreQuery && restorePositionMs > 0) {
                player!!.seekTo(restorePositionMs)
            } else if (song.startsWith("episode:")) {
                // A podcast episode you'd started continues where you stopped.
                com.music.aalap.data.local.Podcasts.resumeAt(appContext, song)?.let { player!!.seekTo(it) }
            }
            restoreQuery = null
            player!!.playWhenReady = true
            fadeIn(player!!)
        }
        failedInARow = 0
        if (finding == song) finding = null
        startPositionWatch()
        // Quick-start songs trigger it after their own upgrade instead.
        if (!wantsQuickStart(song, appContext)) soulseekLookahead(appContext)
    }

    /** How long YouTube Music (first choice) gets before the next source is used. */
    private const val YT_FIRST_WAIT_MS = 7_000L
    /** How long JioSaavn (first choice when it has the song) gets before YouTube is waited for. */
    private const val SAAVN_FIRST_WAIT_MS = 2_500L

    // ── Offline ──
    private const val MAX_OFFLINE_SKIPS = 40
    @Volatile private var offlineSkips = 0

    /** True when [song] can play with no network: a local file or a finished download. */
    fun playableOffline(song: String, ctx: Context): Boolean =
        song.startsWith("content://") || song.startsWith("file://") ||
            com.music.aalap.data.preferences.downloadedPathForQuery(ctx, song) != null

    // ── Smooth track changes ──
    // Manual skips fade the outgoing track out and the incoming one in, instead of
    // hard-cutting. (Automatic song-to-song blending is the separate Crossfade setting.)
    @Volatile private var fadeJob: kotlinx.coroutines.Job? = null
    private const val FADE_OUT_MS = 180L
    private const val FADE_IN_MS = 450L
    private const val FADE_STEPS = 12

    // When a new track starts, the old one is paused first. That pause isn't the listener
    // pausing, so it mustn't flip the play button to "paused" while the next song loads.
    private var switchPause = false

    private fun pauseForSwitch(p: ExoPlayer) {
        switchPause = true
        try { p.pause(); p.clearMediaItems() } finally { switchPause = false }
    }

    private fun fadeOutThenClear() {
        fadeJob?.cancel()
        val p = player ?: return
        if (!p.isPlaying) {
            runCatching { pauseForSwitch(p) }
            return
        }
        fadeJob = scope.launch(Dispatchers.Main) {
            val start = p.volume
            for (i in 1..FADE_STEPS) {
                p.volume = start * (1f - i.toFloat() / FADE_STEPS)
                delay(FADE_OUT_MS / FADE_STEPS)
            }
            runCatching { pauseForSwitch(p) }
            p.volume = 1f
        }
        // If cancelled mid-fade, the incoming track's fadeIn() resets the volume.
    }

    private fun fadeIn(p: ExoPlayer) {
        if (isCrossfading) return
        p.volume = 0f
        fadeJob = scope.launch(Dispatchers.Main) {
            for (i in 1..FADE_STEPS) {
                delay(FADE_IN_MS / FADE_STEPS)
                if (isCrossfading) return@launch
                // Ease-out curve: quick to become audible, gentle at the top.
                val t = i.toFloat() / FADE_STEPS
                p.volume = 1f - (1f - t) * (1f - t)
            }
            p.volume = 1f
        }
    }

    /**
     * Aalap went to the background (or came back). In the background the compressed audio goes
     * to the phone's own low-power audio chip (audio offload): it decodes and plays it while the
     * main processor sleeps, which is what keeps a phone cool through an hour of music. At
     * normal speed only; songs then change with a gapless cut instead of a crossfade. On phones
     * without it, playback simply carries on as before. Back in Aalap, the usual path (song
     * measuring, crossfade) returns.
     */
    @Volatile private var inBackground = false
    @Volatile private var offloading = false
    fun onAppVisible(visible: Boolean) {
        Log.d(TAG, "app ${if (visible) "visible" else "in the background"}")
        inBackground = !visible
        // Tempo is measured in the background too, but only for songs never measured before
        // (AudioAnalysis.wanted): songs heard with the screen off had no tempo, so the queue
        // couldn't keep the pace after them. Offloaded audio (other phones) skips it anyway.
        android.os.Handler(android.os.Looper.getMainLooper()).post { applyOffload() }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun applyOffload(force: Boolean = false) {
        val p = player ?: return
        val ctx = appCtx ?: return
        // In the background a cool phone comes first: songs change with a clean gapless cut
        // instead of the crossfade (two songs decoding at once), which returns in Aalap.
        val ok = inBackground && com.music.aalap.data.preferences.getPlaybackSpeed(ctx) == 1f
        if (!force && appliedOffload == ok && appliedTo === p) return
        // Switching it rebuilds the audio output, a short drop-out. Mid-song (screen off or on,
        // opening from the notification, leaving Aalap) that was heard as a hiccup every time,
        // so while a song plays the switch waits for the next song, a pause or a seek.
        if (!force && p.isPlaying && appliedTo === p) { offloadPending = true; return }
        offloadPending = false
        appliedOffload = ok
        appliedTo = p
        offloading = ok
        val prefs = androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.Builder()
            .setAudioOffloadMode(
                if (ok) androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
                else androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED,
            )
            .setIsGaplessSupportRequired(false)
            .setIsSpeedChangeSupportRequired(false)
            .build()
        runCatching {
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setAudioOffloadPreferences(prefs).build()
        }.onFailure { Log.w(TAG, "offload: $it") }
        Log.d(TAG, "audio offload ${if (ok) "on (in the background)" else "off"} (background=$inBackground crossfade=${com.music.aalap.data.preferences.getCrossfadeMs(ctx)} speed=${com.music.aalap.data.preferences.getPlaybackSpeed(ctx)})")
    }

    private var appliedOffload: Boolean? = null
    private var appliedTo: Any? = null
    private var offloadPending = false
    /** A song boundary or a pause: the moment a waiting offload switch can't be heard. */
    private fun applyPendingOffload() { if (offloadPending) applyOffload() }

    /** The song being looked for right now (null once it starts or is given up). */
    @Volatile private var finding: String? = null
        set(value) { field = value; holdAwake(value != null || chaining) }
    fun isFinding(song: String) = finding == song

    /** Fetching what comes after the queue (recommendations) before the next song is found. */
    @Volatile var chaining = false
        set(value) { field = value; holdAwake(value || finding != null) }

    /** Between two songs (the next one being found): see PlaybackService.onUpdateNotification. */
    fun isBetweenSongs() = finding != null || chaining

    /**
     * Awake while the next song is found: with the screen off the phone could doze in that
     * gap (the player's own wake lock only covers playing), and the lookup stalled.
     */
    private var transitionLock: android.os.PowerManager.WakeLock? = null
    private fun holdAwake(on: Boolean) {
        val ctx = appCtx ?: return
        runCatching {
            if (on) {
                val l = transitionLock ?: (ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
                    .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "Aalap:nextSong").also { it.setReferenceCounted(false); transitionLock = it }
                l.acquire(90_000)
            } else transitionLock?.takeIf { it.isHeld }?.release()
        }
    }

    /** Whether the phone is online right now (a validated connection). */
    private fun online(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.let {
            it.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                it.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } ?: false
    }.getOrDefault(true)

    /** Songs already retried after waiting for the connection (each gets one wait). */
    private val waitedFor = cappedSet<String>(500)

    /**
     * YouTube refusing streams (403, "confirm you're not a bot"): for 10 minutes JioSaavn and
     * Gaana go first instead of waiting ~7 s for YouTube on every song.
     */
    @Volatile private var ytTroubleUntil = 0L
    @Volatile private var ytFailures = 0
    private fun youTubeFailed() {
        if (++ytFailures >= 2 && System.currentTimeMillis() > ytTroubleUntil) {
            ytTroubleUntil = System.currentTimeMillis() + 10 * 60_000L
            Log.w(TAG, "YouTube is refusing streams: JioSaavn and Gaana go first for 10 minutes")
        }
    }
    private fun youTubeWorked() { ytFailures = 0; ytTroubleUntil = 0L }

    /** Songs in a row that couldn't be played (reset when one starts). */
    @Volatile private var failedInARow = 0
    private const val MAX_FAILED_IN_A_ROW = 5

    /**
     * No source has this exact song (or finding it went wrong): say so and move on to the next
     * one, so the music doesn't stop. After [MAX_FAILED_IN_A_ROW] in a row (the connection is
     * gone, most likely) it stops instead of skipping through everything.
     */
    private fun streamFailed(song: String, appContext: Context) {
        if (currentRequest != song) { if (finding == song) finding = null; return }
        // No connection (a tunnel, the phone dozing): that's not the song's fault. Wait for the
        // network (up to 90 s, staying awake and in the foreground) and try the same song again,
        // instead of skipping song after song until the music stops.
        if (!online(appContext) && waitedFor.add(song)) {
            Log.w(TAG, "offline while finding '$song': waiting for the connection")
            scope.launch {
                repeat(45) {
                    kotlinx.coroutines.delay(2_000)
                    if (currentRequest != song) { if (finding == song) finding = null; return@launch }
                    if (online(appContext)) { withContext(Dispatchers.Main) { playSong(song, appContext) }; return@launch }
                }
                withContext(Dispatchers.Main) { streamFailed(song, appContext) }
            }
            return
        }
        waitedFor.remove(song)
        if (finding == song) finding = null
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            if (currentRequest != song) return@post
            failedInARow++
            if (failedInARow > MAX_FAILED_IN_A_ROW) {
                failedInARow = 0
                boundState?.updatePlayingState(false)
                android.widget.Toast.makeText(
                    appContext, "Couldn't play the last few songs. Check your connection", android.widget.Toast.LENGTH_LONG,
                ).show()
                return@post
            }
            android.widget.Toast.makeText(
                appContext, "This song isn't available right now. Playing the next one", android.widget.Toast.LENGTH_SHORT,
            ).show()
            onStreamFailed?.invoke(song)
        }
    }

    // Lossless lookups take ~20 s against ~4 s for YouTube, so a fresh lossless track
    // starts on YouTube and switches over when the FLAC is ready.
    private fun wantsQuickStart(song: String, ctx: Context): Boolean =
        losslessStreaming && youtubeEnabled &&
            com.music.aalap.data.preferences.currentStreamingQuality(ctx).lossless &&
            !song.startsWith("content://") && !song.startsWith("file://") &&
            !streamCache.containsKey(song) &&
            com.music.aalap.data.preferences.downloadedPathForQuery(ctx, song) == null &&
            alternativeStreamForPlayback(song, ctx) == null &&
            (trackIdRegistry[song] ?: spotifyTrackIdForPlayback(song)) != null

    private fun soulseekOn(ctx: Context): Boolean =
        soulseekEnabled && com.music.aalap.data.preferences.isSoulseekEnabled(ctx)

    private fun soulseekKey(song: String): String =
        trackIdRegistry[song] ?: spotifyTrackIdForPlayback(song) ?: song.hashCode().toUInt().toString()

    // One look-ahead at a time; the client moves one file at a time anyway.
    private val lookaheadLock = kotlinx.coroutines.sync.Mutex()

    /**
     * Fetch the next queued track's FLAC from Soulseek while this one plays, so it
     * starts lossless instead of upgrading a minute in. Only the next track: a
     * skipped song's file is wasted data.
     */
    private fun soulseekLookahead(ctx: Context) {
        if (!soulseekOn(ctx) || !losslessStreaming || !youtubeEnabled) return
        if (!com.music.aalap.data.preferences.currentStreamingQuality(ctx).lossless) return
        val state = boundState ?: return
        if (lookaheadLock.isLocked) return
        scope.launch {
            lookaheadLock.withLock {
                val next = withContext(Dispatchers.Main) {
                    val q = state.queue.value
                    val cur = q.indexOfFirst { it.id == state.songId.value }
                    q.getOrNull(cur + 1)?.takeIf { cur >= 0 }
                } ?: return@withLock
                val query = next.url
                if (com.music.aalap.data.preferences.downloadedPathForQuery(ctx, query) != null) return@withLock
                val key = soulseekKey(query)
                if (com.music.aalap.soulseek.SoulseekSource.cached(ctx, key) != null) return@withLock
                val info = losslessTrackInfo(query)
                if (info.title.isBlank() || info.artist.isBlank()) return@withLock
                Log.d(TAG, "look-ahead: fetching ${info.title} from Soulseek")
                runCatching { com.music.aalap.soulseek.SoulseekSource.flac(ctx, key, info.title, info.artist, info.durationSec) }
            }
        }
    }

    private fun isLosslessSource(song: String): Boolean =
        sourceCache[song]?.startsWith("Lossless") == true || qualityCache[song] == "FLAC"

    private suspend fun quickStartThenUpgrade(song: String, ctx: Context) = kotlinx.coroutines.coroutineScope {
        val best = async { resolveStreamUrl(song, ctx, allowYouTube = false) }
        // The quick start takes the usual order (JioSaavn, YouTube, Gaana), not YouTube alone:
        // a song YouTube couldn't match waited for the whole lossless lookup (15 s), and was
        // skipped when that missed too, though JioSaavn or Gaana had it.
        val quick = async { resolveStreamUrl(song, ctx, allowLossless = false) }
        val bestFirst = kotlinx.coroutines.selects.select<Boolean> {
            best.onAwait { true }
            quick.onAwait { false }
        }
        // Lossless was ready first: play it straight away.
        val early = if (bestFirst) best.await()?.takeIf { isLosslessSource(song) } else null
        if (early != null) {
            quick.cancel()
            currentSource = sourceCache[song] ?: currentSource
            currentQuality = qualityCache[song].orEmpty()
            startStream(song, early, ctx, streamMimeType(early, sourceCache[song].orEmpty()))
            return@coroutineScope
        }
        // Its source and quality, before the lossless lookup can relabel the song.
        val fast = quick.await()
        val fastSource = sourceCache[song]
        val fastQuality = qualityCache[song].orEmpty()
        if (currentRequest != song) return@coroutineScope
        if (fast != null) {
            currentSource = fastSource ?: currentSource
            currentQuality = fastQuality
            startStream(song, fast, ctx, streamMimeType(fast, fastSource.orEmpty()))
        }
        val better = best.await()
        // This song's lookup is done; use the time left for the next one.
        soulseekLookahead(ctx)
        if (currentRequest != song) return@coroutineScope
        when {
            better != null && isLosslessSource(song) && fast != null -> swapToLossless(song, better)
            better != null && fast == null -> startStream(song, better, ctx, streamMimeType(better, sourceCache[song].orEmpty()))
            fast == null -> streamFailed(song, ctx)
            else -> {
                // No lossless copy: remember the quick stream so a replay starts at once.
                streamCache[song] = fast
                fastSource?.let { sourceCache[song] = it }
                qualityCache[song] = fastQuality
            }
        }
    }

    /**
     * Replace the quick-start stream with the lossless one without a gap: the FLAC
     * loads muted on a second player a few seconds ahead, starts when playback gets
     * there, and a short crossfade (the crossfade engine) hides any small offset
     * between the two masters. Falls back to a plain switch if it can't line up.
     */
    private suspend fun swapToLossless(song: String, url: String) {
        val ctx = appCtx ?: return
        val mime = streamMimeType(url, sourceCache[song].orEmpty())
        val primary = player ?: return
        val playing = withContext(Dispatchers.Main) { primary.playWhenReady && primary.isPlaying }
        if (currentRequest != song || isCrossfading) return
        if (!playing || !seamlessSwap(song, url, mime, primary, ctx)) hardSwap(song, url, mime)
    }

    private suspend fun seamlessSwap(
        song: String, url: String, mime: String?, primary: ExoPlayer, ctx: Context,
    ): Boolean {
        val leadMs = 4_000L
        val (sp, sf) = withContext(Dispatchers.Main) { createPlayerWithFilter(ctx, handleAudioFocus = false) }
        val startAt = withContext(Dispatchers.Main) { primary.currentPosition + leadMs }
        isCrossfading = true // user actions now cancel this via cancelCrossfade()
        secondaryPlayer = sp
        secondaryPlayerFilter = sf
        pendingNextSong = null // same song: no queue/UI change when it completes
        fun stillOn() = currentRequest == song && secondaryPlayer === sp && player === primary
        withContext(Dispatchers.Main) {
            sp.setMediaItem(buildMediaItem(url, mime), startAt)
            sp.volume = 0f
            sp.playWhenReady = false
            sp.prepare()
        }
        // Wait until the FLAC is buffered at startAt, while the stream plays toward it.
        val ready = kotlinx.coroutines.withTimeoutOrNull(leadMs - 500) {
            while (withContext(Dispatchers.Main) { sp.playbackState != Player.STATE_READY }) {
                if (!stillOn()) return@withTimeoutOrNull false
                delay(50)
            }
            true
        } == true
        if (!ready || !stillOn()) {
            if (secondaryPlayer === sp) cancelCrossfade() // releases sp, restores state
            return false
        }
        // Start it the moment playback reaches startAt (a pause meanwhile: plain switch).
        while (stillOn()) {
            val (pos, playingNow) = withContext(Dispatchers.Main) { primary.currentPosition to primary.isPlaying }
            if (!playingNow) {
                cancelCrossfade()
                return false
            }
            if (pos >= startAt - 15) break
            delay(10)
        }
        if (!stillOn()) return false
        withContext(Dispatchers.Main) { sp.playWhenReady = true }
        preloadedNext = null // the promoted player starts without anything queued ahead
        performCrossfade(400, djMode = false)
        currentSource = sourceCache[song] ?: currentSource
        currentQuality = qualityCache[song].orEmpty()
        Log.d(TAG, "switched seamlessly to $currentSource for: $song")
        return true
    }

    /** Plain switch at the same position (used when paused or if lining up failed). */
    private suspend fun hardSwap(song: String, url: String, mime: String?) = withContext(Dispatchers.Main) {
        val p = player ?: return@withContext
        if (currentRequest != song || isCrossfading) return@withContext
        val pos = p.currentPosition
        val playing = p.playWhenReady
        preloadedNext = null // setMediaItem replaces anything queued ahead
        p.setMediaItem(buildMediaItem(url, mime), pos)
        p.prepare()
        p.playWhenReady = playing
        currentSource = sourceCache[song] ?: currentSource
        currentQuality = qualityCache[song].orEmpty()
        Log.d(TAG, "switched to $currentSource at ${pos / 1000}s for: $song")
    }

    // Build a MediaItem carrying the current track's metadata so the system media
    // notification (MediaSession) shows the right title / artist / artwork.
    // The title, singers and cover always come from the queue's entry for the song this item
    // plays (its play query), not from "what the screen showed last": a crossfade or a late
    // lookup used to put the wrong song on the notification and lock screen.
    private fun buildMediaItem(
        streamUrl: String,
        mimeType: String? = null,
        query: String = currentRequest,
        title: String = queuedByQuery(query)?.title ?: metaTitle,
        artist: String = queuedByQuery(query)?.singer ?: metaArtist,
        cover: String = queuedByQuery(query)?.coverUri ?: metaCover,
    ): MediaItem {
        val metadata = androidx.media3.common.MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .apply { if (cover.isNotBlank()) setArtworkUri(android.net.Uri.parse(cover)) }
            .build()
        return MediaItem.Builder()
            // The play query, so a gapless transition tells us which track is now playing.
            .setMediaId(query)
            .setUri(streamUrl)
            // Hint the container so ExoPlayer picks the right source/extractor even
            // when the URL has no extension: TIDAL lossless is a DASH .mpd manifest,
            // and single-file lossless is FLAC.
            .apply { if (mimeType != null) setMimeType(mimeType) }
            .setMediaMetadata(metadata)
            .build()
    }

    /** MIME hint for a resolved stream: DASH manifest, single-file FLAC, or none. */
    private fun streamMimeType(streamUrl: String, source: String = currentSource): String? {
        val bare = streamUrl.substringBefore('?').lowercase()
        return when {
            streamUrl.startsWith("data:application/dash+xml") ||
                bare.endsWith(".mpd") || streamUrl.contains("manifest.tidal.com") || streamUrl.contains("/manifests/") ->
                androidx.media3.common.MimeTypes.APPLICATION_MPD
            bare.endsWith(".flac") || source.startsWith("Lossless") ->
                androidx.media3.common.MimeTypes.AUDIO_FLAC
            else -> null
        }
    }

    /** Warm the cache for an upcoming track (e.g. the next/previous queue item). */
    fun prefetch(song: String, context: Context) {
        if (song.isBlank() || streamCache.containsKey(song)) return
        if (com.music.aalap.data.preferences.OfflineState.isOffline) return
        val appContext = context.applicationContext
        // No point resolving YouTube streams while Spotify web is the engine — it's
        // wasted network/CPU that competes with the streaming audio (caused stutter).
        if (webPlaybackActive()) return
        // Lossless FLAC URLs from the backends are short-lived / single-use. Caching
        // one now + preloading a partial intro makes playback stop after ~30s when the
        // continuation hits a stale URL, so resolve those fresh at play time instead.
        if (losslessStreaming && com.music.aalap.data.preferences.currentStreamingQuality(appContext).lossless) return
        scope.launch {
            val url = runCatching { resolveStreamUrl(song, appContext) }.getOrNull()
            if (url != null) cacheIntro(url, appContext)
        }
    }

    // ── Intro preloading (instant playback) ──
    // Resolving the stream URL hides most latency, but ExoPlayer still has to open the
    // connection and buffer the first segment on tap. We pre-cache the first ~1 MB (≈20–40s
    // of audio) of upcoming tracks into a media cache the player reads through, so a tap on a
    // preloaded track starts almost instantly. Skipped for local files (already instant) and
    // when the user turns preloading off in Settings.
    private const val PRELOAD_BYTES = 1L * 1024 * 1024

    @Volatile private var mediaCache: androidx.media3.datasource.cache.SimpleCache? = null

    internal fun mediaCache(context: Context): androidx.media3.datasource.cache.SimpleCache =
        mediaCache ?: synchronized(this) {
            mediaCache ?: androidx.media3.datasource.cache.SimpleCache(
                java.io.File(context.cacheDir, "media"),
                androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor(256L * 1024 * 1024),
                androidx.media3.database.StandaloneDatabaseProvider(context),
            ).also { mediaCache = it }
        }

    private fun cacheDataSourceFactory(context: Context): androidx.media3.datasource.cache.CacheDataSource.Factory {
        val http = androidx.media3.datasource.DefaultHttpDataSource.Factory()
            .setUserAgent(
                "Mozilla/5.0 (Linux; Android 14; Pixel) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36",
            )
            .setAllowCrossProtocolRedirects(true)
        val baseUpstream = androidx.media3.datasource.DefaultDataSource.Factory(context, http)
        val resolvedUpstream = androidx.media3.datasource.ResolvingDataSource.Factory(baseUpstream) { dataSpec ->
            val url = dataSpec.uri.toString()
            if (url.contains("googlevideo.com")) {
                dataSpec.withAdditionalHeaders(
                    com.metrolist.innertube.models.YouTubeClient.forStreamUrl(url).mediaHeaders(),
                )
            } else dataSpec
        }
        val upstream = com.music.aalap.playback.ChunkedDataSource.Factory(
            resolvedUpstream,
            2L * 1024 * 1024,
        )
        return androidx.media3.datasource.cache.CacheDataSource.Factory()
            .setCache(mediaCache(context))
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    /** The stream already found for [song] (no lookup), or null. */
    internal fun knownStreamUrl(song: String): String? = streamCache[song]

    /**
     * The saved start of [url] (the first [PRELOAD_BYTES], what [cacheIntro] keeps) as a
     * source a decoder can read: read from the media cache, fetched only if not saved yet.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    internal fun introSource(context: Context, url: String): android.media.MediaDataSource {
        val factory = cacheDataSourceFactory(context.applicationContext)
        val uri = android.net.Uri.parse(url)
        val limit = PRELOAD_BYTES
        return object : android.media.MediaDataSource() {
            private var ds: androidx.media3.datasource.DataSource? = null
            private var at = -1L
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                if (position >= limit) return -1
                if (ds == null || at != position) {
                    runCatching { ds?.close() }
                    ds = factory.createDataSource().also {
                        it.open(androidx.media3.datasource.DataSpec.Builder().setUri(uri).setPosition(position).setLength(limit - position).build())
                    }
                    at = position
                }
                val n = ds!!.read(buffer, offset, minOf(size.toLong(), limit - position).toInt())
                if (n == androidx.media3.common.C.RESULT_END_OF_INPUT) return -1
                at += n
                return n
            }
            override fun getSize(): Long = -1
            override fun close() { runCatching { ds?.close() }; ds = null }
        }
    }

    /** Pre-cache the first [PRELOAD_BYTES] of [url] into the media cache (http(s) only). */
    private fun cacheIntro(url: String, appContext: Context) {
        if (!url.startsWith("http")) return
        if (!com.music.aalap.data.preferences.isPreloadEnabled(appContext)) return
        runCatching {
            val ds = cacheDataSourceFactory(appContext).createDataSource()
            val spec = androidx.media3.datasource.DataSpec.Builder()
                .setUri(android.net.Uri.parse(url))
                .setLength(PRELOAD_BYTES)
                .build()
            androidx.media3.datasource.cache.CacheWriter(ds, spec, null, null).cache()
        }.onFailure { Log.d(TAG, "intro preload skipped: ${it.message}") }
    }

    // forPlayback=true only for the track actually being played — so background
    // prefetch of upcoming tracks doesn't clobber the current source badge (a
    // prefetch resolving the NEXT track via YouTube was flipping the badge to
    // "YouTube" while the current track streamed from Spotify).
    private suspend fun resolveStreamUrl(
        song: String,
        appContext: Context,
        forPlayback: Boolean = false,
        allowYouTube: Boolean = true,
        allowLossless: Boolean = true,
    ): String? {
        val lookupStarted = System.currentTimeMillis()
        // Imported local files: the play query IS the file's content:// / file:// URI.
        // ExoPlayer plays it directly (FLAC/MP3/WAV/… via its built-in extractors).
        if (song.startsWith("content://") || song.startsWith("file://")) {
            if (forPlayback) {
                currentSource = "Local file"
                currentQuality = song.substringBefore('?').substringAfterLast('.', "")
                    .uppercase().takeIf { it.length in 2..5 }.orEmpty()
            }
            return song
        }
        // A podcast episode: its audio file from the show's public feed (YouTube only if there's none).
        if (song.startsWith("episode:")) {
            val ep = queuedByQuery(song)
            val url = withContext(Dispatchers.IO) {
                runCatching { com.music.aalap.playback.PodcastFeed.audioUrl(appContext, ep?.title.orEmpty(), ep?.singer.orEmpty()) }.getOrNull()
            }
            if (url != null) {
                if (forPlayback) { currentSource = "Podcast"; currentQuality = "" }
                return url
            }
        }
        alternativeStreamForPlayback(song, appContext)?.let { alt ->
            invalidateResolvedStream(song)
            return when {
                alt.isLocal -> {
                    if (forPlayback) {
                        currentSource = "Alternative file"
                        currentQuality = alt.label.substringAfterLast('.', "").uppercase().takeIf { it.length in 2..5 }.orEmpty()
                    }
                    alt.value
                }
                alt.isYouTube -> {
                    if (forPlayback) {
                        currentSource = "Alternative YouTube"
                        currentQuality = ""
                    }
                    val quality = com.music.aalap.data.preferences.currentStreamingQuality(appContext)
                    val playback = resolveYtPlayback(alt.value, quality.audioQuality, appContext) ?: return null
                    if (forPlayback) currentQuality = ytQualityLabel(playback)
                    playback.streamUrl
                }
                else -> null
            }
        }
        // Offline: if this track was downloaded, play the local file instead of the network.
        com.music.aalap.data.preferences.downloadedPathForQuery(appContext, song)?.let { path ->
            if (forPlayback) {
                currentSource = "Downloaded"
                currentQuality = path.substringAfterLast('.', "").uppercase()
            }
            return android.net.Uri.fromFile(java.io.File(path)).toString()
        }
        streamCache[song]?.let { cachedUrl ->
            // Cache hits must still update the badge — returning early kept the
            // previous track's label (e.g. "Downloaded") on a streamed track.
            if (forPlayback) {
                currentSource = sourceCache[song] ?: "YouTube"
                currentQuality = qualityCache[song] ?: ""
            }
            return cachedUrl
        }
        // Quality for the current network (Wi-Fi vs cellular), from Settings.
        val quality = com.music.aalap.data.preferences.currentStreamingQuality(appContext)

        // A Soulseek FLAC fetched earlier (look-ahead or a past play) starts right away.
        if (soulseekOn(appContext) && quality.lossless) {
            com.music.aalap.soulseek.SoulseekSource.cached(appContext, soulseekKey(song))?.let { file ->
                if (forPlayback) { currentSource = "Lossless • Soulseek"; currentQuality = "FLAC" }
                sourceCache[song] = "Lossless • Soulseek"
                qualityCache[song] = "FLAC"
                return android.net.Uri.fromFile(file).toString()
            }
        }

        // Lossless FLAC: SpotiFLAC gated (if verified) + Tidal/community, ISRC-matched.
        suspend fun tryLossless(): String? {
            val spotifyId = trackIdRegistry[song] ?: spotifyTrackIdForPlayback(song) ?: return null
            val r = kotlinx.coroutines.withTimeoutOrNull(15_000) {
                com.music.aalap.lossless.LosslessSource.resolve(appContext, spotifyId, losslessTrackInfo(song), losslessHiRes)
            }
            if (r !is com.music.aalap.lossless.LosslessSource.Result.Success) {
                Log.d(TAG, "lossless miss ($r) for: $song")
                return null
            }
            val flacQuality = "FLAC ${r.track.quality}-bit"
            if (forPlayback) {
                currentSource = "Lossless • ${r.track.provider}"
                currentQuality = flacQuality
            }
            streamCache[song] = r.track.url
            sourceCache[song] = "Lossless • ${r.track.provider}"
            qualityCache[song] = flacQuality
            return r.track.url
        }
        if (allowLossless && losslessStreaming && quality.lossless) tryLossless()?.let { return it }

        // Soulseek (P2P) when the lossless servers have nothing. A peer can take a
        // minute, so only for the background upgrade, while another stream plays.
        if (soulseekOn(appContext) && !allowYouTube && quality.lossless) {
            val info = losslessTrackInfo(song)
            val key = soulseekKey(song)
            if (info.title.isNotBlank() && info.artist.isNotBlank()) {
                val file = runCatching {
                    com.music.aalap.soulseek.SoulseekSource.flac(appContext, key, info.title, info.artist, info.durationSec)
                }.getOrNull()
                if (file != null) {
                    val url = android.net.Uri.fromFile(file).toString()
                    streamCache[song] = url
                    sourceCache[song] = "Lossless • Soulseek"
                    qualityCache[song] = "FLAC"
                    return url
                }
            }
        }

        // The background lossless upgrade only wants lossless sources.
        if (!allowYouTube) return null
        if (forPlayback) {
            // Clear the previous track's badge so a failed resolve can't leave it showing.
            currentQuality = ""
        }

        // Sources in order of preference: JioSaavn (when quick) → YouTube Music → Gaana. All
        // are started together so a fallback is ready the moment it's needed.
        // Sources that gave a different recording of this song (wrong length) aren't asked again.
        val skip = wrongSource[song]?.split(',')?.toSet().orEmpty()
        val saavnOn = com.music.aalap.data.preferences.isJioSaavnEnabled(appContext) && "JioSaavn" !in skip
        val info = losslessTrackInfo(song)
        val fullArtist = metadataRegistry[song]?.artist?.ifBlank { null } ?: info.artist
        val searchText = searchTextForPlayback(song)
        fun use(source: String, url: String, label: String): String {
            // Kept in release builds: which source a song finally came from (see AalapSource in YTPlayerUtils).
            if (forPlayback) Log.w("AalapSource", "playing from $source ($label) after ${System.currentTimeMillis() - lookupStarted} ms: $song")
            if (forPlayback) { currentSource = source; currentQuality = label }
            streamCache[song] = url
            sourceCache[song] = source
            qualityCache[song] = label
            return url
        }
        // YouTube is the heaviest lookup (it runs YouTube's own scrambled JavaScript to unlock
        // the stream), so it starts only when JioSaavn hasn't the song quickly; it used to run
        // for every song, alongside, and kept the processor busy after JioSaavn had answered.
        val ytJob = if (youtubeEnabled && "YouTube" !in skip) scope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            runCatching { resolveYtPlayback(song, quality.audioQuality, appContext) }.getOrNull()
        } else null
        if (!saavnOn) ytJob?.start()
        val saavnJob = if (saavnOn) scope.async {
            kotlinx.coroutines.withTimeoutOrNull(9_000L) {
                com.music.aalap.saavn.JioSaavnSource.resolve(info.title, fullArtist, info.durationSec, searchText)
            }
        } else null
        val gaanaJob = if (com.music.aalap.data.preferences.isGaanaEnabled(appContext) && "Gaana" !in skip) scope.async {
            kotlinx.coroutines.withTimeoutOrNull(12_000L) {
                com.music.aalap.gaana.GaanaSource.resolve(info.title, fullArtist, info.durationSec, info.isrc, searchText)
            }
        } else null
        fun cancelOthers() { ytJob?.cancel(); saavnJob?.cancel(); gaanaJob?.cancel() }
        fun useYouTube(p: YTPlayerUtils.PlaybackData) = use("YouTube", p.streamUrl, ytQualityLabel(p)).also { youTubeWorked(); cancelOthers() }
        // A fallback won: note whether YouTube had already failed (not just slow).
        fun ytLost() { if (ytJob?.isCompleted == true && runCatching { ytJob.getCompleted() }.getOrNull() == null) youTubeFailed() }

        // 1) JioSaavn, when it has the exact song quickly: the label's own upload at 320 kbps,
        //    found in ~0.4 s, with no stream decoding (YouTube takes 2–5 s and much more work,
        //    which warms the phone, and too many YouTube lookups get the phone flagged as a bot).
        saavnJob?.let { job -> kotlinx.coroutines.withTimeoutOrNull(SAAVN_FIRST_WAIT_MS) { job.await() } }
            ?.let { m -> ytJob?.cancel(); gaanaJob?.cancel(); return use("JioSaavn", m.url, "AAC ${m.kbps} kbps") }
        // 2) YouTube Music, if it answers within YT_FIRST_WAIT_MS (briefly, while it's refusing streams).
        ytJob?.start()
        val ytWait = if (System.currentTimeMillis() < ytTroubleUntil) 1_000L else YT_FIRST_WAIT_MS
        ytJob?.let { job -> kotlinx.coroutines.withTimeoutOrNull(ytWait) { job.await() } }?.let { return useYouTube(it) }
        // 3) JioSaavn after all (it was slow).
        saavnJob?.await()?.let { m -> ytLost(); return use("JioSaavn", m.url, "AAC ${m.kbps} kbps").also { cancelOthers() } }
        // 4) Gaana.
        gaanaJob?.await()?.let { m -> ytLost(); return use("Gaana", m.url, "AAC").also { cancelOthers() } }
        // YouTube was only slow, not failed: take its answer now.
        ytJob?.await()?.let { return useYouTube(it) }
        if (ytJob != null) youTubeFailed()

        // Nothing yet: every remaining source gets a turn before the song is reported unplayable.
        Log.w(TAG, "YouTube, JioSaavn and Gaana had nothing — last resorts for: $song")
        // Both last resorts at once, within one limit. One after the other they took up to
        // 27 s (15 s lossless + 12 s loose JioSaavn) before a song that nobody has was
        // reported, with the player stuck on "loading" the whole time.
        val losslessJob = if (losslessStreaming && !quality.lossless) scope.async { tryLossless() } else null
        val relaxedJob = if (saavnOn) scope.async {
            com.music.aalap.saavn.JioSaavnSource.resolve(info.title, fullArtist, info.durationSec, searchText, relaxed = true)
        } else null
        val deadline = System.currentTimeMillis() + LAST_RESORT_MS
        fun left() = (deadline - System.currentTimeMillis()).coerceAtLeast(1L)
        losslessJob?.let { j -> kotlinx.coroutines.withTimeoutOrNull(left()) { j.await() } }
            ?.let { relaxedJob?.cancel(); return it }
        relaxedJob?.let { j -> kotlinx.coroutines.withTimeoutOrNull(left()) { j.await() } }
            ?.let { m -> losslessJob?.cancel(); return use("JioSaavn", m.url, "AAC ${m.kbps} kbps") }
        losslessJob?.cancel(); relaxedJob?.cancel()
        Log.w("AalapSource", "no source has: $song")
        return null
    }

    // e.g. "OPUS 141 kbps" from the chosen adaptive format.
    private fun ytQualityLabel(playback: YTPlayerUtils.PlaybackData): String {
        val codec = playback.format.mimeType
            .substringAfter("codecs=\"", "").substringBefore('"').substringBefore('.')
            .uppercase()
        return listOf(codec, "${playback.format.bitrate / 1000} kbps")
            .filter { it.isNotBlank() }.joinToString(" ")
    }

    private fun alternativeStreamForPlayback(
        song: String,
        appContext: Context,
    ): com.music.aalap.data.preferences.AlternativeStream? {
        val key = alternativeKeyRegistry[song]
            ?: spotifyTrackIdForPlayback(song)?.let {
                com.music.aalap.data.preferences.alternativeStreamKeyForSpotifyId(it)
            }
        return key?.let { com.music.aalap.data.preferences.getAlternativeStream(appContext, it) }
    }

    /** Fired (main thread) when the current track plays to its end. */
    @Volatile var onTrackEnded: (() -> Unit)? = null

    /** Fired (main thread) when a stream can't be resolved for [song], so the caller
     *  can skip to the next track instead of leaving playback silent. */
    @Volatile var onStreamFailed: ((String) -> Unit)? = null

    private data class CandidateScore(
        /** The same take of the song as asked for (see [com.music.aalap.data.recommendation.engine.SongVersion]). */
        val sameTake: Boolean,
        val item: SongItem,
        val score: Double,
        val titleScore: Double,
        val artistScore: Double,
        val artistEvidenceScore: Double,
        val durationScore: Double?,
        val albumScore: Double?,
        val alternatePenalty: Double,
        val unexpectedAlternates: List<String>,
    )

    private fun normalizedForMatch(value: String): String =
        value.lowercase()
            .replace(featSearchPattern, "")
            .replace(Regex("""[^\p{L}\p{Nd}\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

    // Android 10+ only; before that names in other scripts are matched without it.
    private val anyLatinTransliterator by lazy {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) null
        else runCatching { android.icu.text.Transliterator.getInstance("Any-Latin; Latin-ASCII") }.getOrNull()
    }

    private fun foldLatinDiacritics(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFD)
            .replace(Regex("""\p{Mn}+"""), "")

    private fun transliterateCyrillic(value: String): String {
        val map = mapOf(
            'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d",
            'е' to "e", 'ё' to "e", 'ж' to "zh", 'з' to "z", 'и' to "i",
            'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n",
            'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t",
            'у' to "u", 'ф' to "f", 'х' to "h", 'ц' to "ts", 'ч' to "ch",
            'ш' to "sh", 'щ' to "sch", 'ъ' to "", 'ы' to "y", 'ь' to "",
            'э' to "e", 'ю' to "yu", 'я' to "ya",
        )
        return buildString {
            value.lowercase().forEach { ch ->
                append(map[ch] ?: ch)
            }
        }
    }

    private fun bigramSimilarity(a: String, b: String): Double {
        fun variants(value: String): List<String> =
            listOfNotNull(
                value,
                foldLatinDiacritics(value),
                transliterateCyrillic(value),
                anyLatinTransliterator?.transliterate(value),
            )
                .map(::normalizedForMatch)
                .filter { it.isNotBlank() }
                .distinct()

        fun score(na: String, nb: String): Double {
            if (na == nb) return 1.0
            if (na.length < 2 || nb.length < 2) return 0.0
            val aBigrams = na.windowed(2).toSet()
            val bBigrams = nb.windowed(2).toSet()
            if (aBigrams.isEmpty() || bBigrams.isEmpty()) return 0.0
            val intersection = aBigrams.count { it in bBigrams }
            return (2.0 * intersection) / (aBigrams.size + bBigrams.size)
        }
        return variants(a).maxOf { aa ->
            variants(b).maxOf { bb -> score(aa, bb) }
        }
    }

    private data class VersionMarker(
        val name: String,
        val pattern: Regex,
        val hardReject: Boolean,
    )

    private fun markerPattern(terms: String): Regex =
        Regex("""(^|\s)($terms)(\s|$)""", RegexOption.IGNORE_CASE)

    private val alternateVersionMarkers = listOf(
        VersionMarker("remix", markerPattern("""re\s*mix|rmx|club mix|dance mix|dub mix|vip mix|ремикс|рмикс"""), true),
        VersionMarker("alternate", markerPattern("""alternative|alternate|alt version|reprise|reprised|demo|demo version|unreleased|rough mix|early version|альтернатив\w*|демо|неиздан\w*|чернов\w*"""), true),
        VersionMarker("sped up", markerPattern("""sped\s*up|speed\s*up|fast version|ускоренн\w*|быстрая версия"""), true),
        VersionMarker("slowed", markerPattern("""slowed|slowed reverb|slow version|замедленн\w*|медленная версия"""), true),
        VersionMarker("nightcore", markerPattern("""nightcore|daycore"""), true),
        VersionMarker("live", markerPattern("""live|concert|session|performance|лайв|концерт|с концерта|выступлен\w*"""), true),
        VersionMarker("acoustic", markerPattern("""acoustic|unplugged|piano version|guitar version|акустик\w*|пианино|гитар\w*"""), true),
        VersionMarker("cover", markerPattern("""cover|covered by|originally by|originally performed|in the style of|tribute|кавер|трибьют"""), true),
        VersionMarker("karaoke", markerPattern("""karaoke|minus one|караоке|минусовка"""), true),
        VersionMarker("instrumental", markerPattern("""instrumental|no vocals|инструментал|без вокала"""), true),
        VersionMarker("mashup", markerPattern("""mashup|mash up|bootleg|rework|flip|мешап|мэшап|бутлег"""), true),
        VersionMarker("fan edit", markerPattern("""fan edit|fanmade|right version|edit audio|перезалив|перезалит\w*"""), true),
        VersionMarker("extended", markerPattern("""extended mix|extended version|12 inch|12"""), false),
        VersionMarker("radio edit", markerPattern("""radio edit|single edit|edit version"""), false),
        VersionMarker("remaster", markerPattern("""remaster|remastered|anniversary edition"""), false),
    )

    private fun versionMarkers(value: String): Set<String> {
        val normalized = normalizedForMatch(value)
        return alternateVersionMarkers
            .filter { marker -> marker.pattern.containsMatchIn(normalized) }
            .map { it.name }
            .toSet()
    }

    private fun hardVersionMarkers(names: Collection<String>): Set<String> {
        val hardNames = alternateVersionMarkers.filter { it.hardReject }.map { it.name }.toSet()
        return names.filterTo(mutableSetOf()) { it in hardNames }
    }

    private fun ytmusicTransferScore(
        candidate: SongItem,
        expected: TrackMatchMetadata,
        expectedDurationMs: Int,
    ): CandidateScore {
        var candidateTitle = candidate.title
        if (candidate.isVideoSong) {
            val split = candidateTitle.split("-", limit = 2)
            if (split.size == 2) candidateTitle = split[1].trim()
        }

        // Compared as written and without the extras ("(From "2 States")", "[Official Video]",
        // "- Lofi Flip", "feat. …"), so a longer listing of the right song still counts as it.
        val titleScore = maxOf(
            bigramSimilarity(candidateTitle, expected.title),
            bigramSimilarity(coreTitle(candidateTitle), coreTitle(expected.title)),
        )
        // Singer by singer: the best pair counts ("Kinjal Dave" and "Jinal Chauhan" look alike
        // as one string of letters, but no singer of one is a singer of the other).
        val expectedNames = expected.artist.split(",", "&", " x ", " and ").map { it.trim() }.filter { it.isNotBlank() }
        val uploaderArtistScore = candidate.artists.map { it.name }.filter { it.isNotBlank() }
            .flatMap { c -> expectedNames.map { e -> bigramSimilarity(c, e) } }.maxOrNull() ?: 0.0
        val titleArtistScore = if (candidate.isVideoSong) {
            (expectedNames.map { bigramSimilarity(candidate.title.substringBefore("-"), it) } + bigramSimilarity(candidate.title.substringBefore("-"), expected.artist)).max()
        } else {
            0.0
        }
        val artistScore = maxOf(uploaderArtistScore, titleArtistScore)

        val expectedDurationSec = expectedDurationMs / 1000.0
        val candidateDuration = candidate.duration
        val durationScore = if (expectedDurationSec > 0 && candidateDuration != null) {
            (1.0 - abs(candidateDuration - expectedDurationSec) * 2.0 / expectedDurationSec)
                .coerceIn(0.0, 1.0)
        } else {
            null
        }

        val albumScore = if (!candidate.isVideoSong && expected.album.isNotBlank()) {
            candidate.album?.name?.let { bigramSimilarity(it, expected.album) }
        } else {
            null
        }

        val expectedMarkers = versionMarkers(expected.title)
        val candidateMarkers = versionMarkers(
            listOf(
                candidate.title,
                candidate.album?.name.orEmpty(),
            ).joinToString(" "),
        )
        val unexpectedAlternates = (candidateMarkers - expectedMarkers).toList().sorted()
        val hardUnexpected = hardVersionMarkers(unexpectedAlternates).size
        val softUnexpected = unexpectedAlternates.size - hardUnexpected
        val alternatePenalty = hardUnexpected * 1.75 + softUnexpected * 0.65

        val parts = mutableListOf(titleScore, artistScore)
        durationScore?.let { parts += it * 5.0 }
        albumScore?.let { parts += it }
        val resultTypeBoost = if (candidate.isVideoSong) 1.0 else 2.0
        val baseScore = parts.average() * resultTypeBoost
        return CandidateScore(
            sameTake = com.music.aalap.data.recommendation.engine.SongVersion.same(expected.title, candidateTitle + " " + candidate.album?.name.orEmpty()) ||
                com.music.aalap.data.recommendation.engine.SongVersion.same(expected.title, candidateTitle),
            item = candidate,
            score = (baseScore - alternatePenalty).coerceAtLeast(0.0),
            titleScore = titleScore,
            artistScore = uploaderArtistScore,
            artistEvidenceScore = artistScore,
            durationScore = durationScore,
            albumScore = albumScore,
            alternatePenalty = alternatePenalty,
            unexpectedAlternates = unexpectedAlternates,
        )
    }

    /** A title without what's in brackets, after " - ", or after "feat.": the song's own name. */
    private fun coreTitle(t: String): String =
        t.replace(Regex("""\(.*?\)|\[.*?\]"""), " ").substringBefore(" - ").substringBefore(" | ")
            .replace(Regex("""\b(feat|ft)\.?\s.*$""", RegexOption.IGNORE_CASE), "").trim().ifBlank { t }

    private fun CandidateScore.isAcceptableMatch(): Boolean {
        val durationStrong = durationScore?.let { it >= 0.94 } ?: false
        val albumUseful = albumScore?.let { it >= 0.45 } ?: false
        val hasDuration = durationScore != null
        val minScore = when {
            hasDuration && item.isVideoSong -> 1.55
            hasDuration -> 2.25
            item.isVideoSong -> 0.78
            else -> 1.35
        }

        // Duration is deliberately weighted heavily, as in spotify_to_ytmusic,
        // but these gates prevent a same-length wrong-artist song from winning.
        // If Spotify did not ask for a remix/live/acoustic/etc version, do not
        // let that alternate upload win just because its title and length are close.
        // When duration is missing, allow strong title+artist/album matches
        // instead of rejecting every possible candidate.
        // Both ways: no take you didn't ask for, and the take you did ask for (asked for
        // "Paro (Unplugged)", plain "Paro" isn't it).
        val hasUnexpectedHardAlternate = hardVersionMarkers(unexpectedAlternates).isNotEmpty() || !sameTake
        // The title and a singer both match exactly (an edit of a different length, or a
        // wrong length on file): the same song, as long as it's the same take.
        val exactSong = titleScore >= 0.95 && artistEvidenceScore >= 0.95
        return (score >= minScore || exactSong) &&
            !hasUnexpectedHardAlternate &&
            // The song's name must really match (a near title is often a different song).
            titleScore >= 0.6 &&
            (
                // A singer of the song must be among the recording's (a near name is
                // usually someone else).
                artistEvidenceScore >= 0.7 ||
                    (albumUseful && artistEvidenceScore >= 0.5) ||
                    (durationStrong && artistEvidenceScore >= 0.55)
                )
    }

    private suspend fun ensureSpotifyMatchMetadata(query: String): TrackMatchMetadata? {
        val currentMeta = metadataRegistry[query]
        val hasUsefulMeta = currentMeta?.let {
            it.title.isNotBlank() && it.artist.isNotBlank() && it.album.isNotBlank()
        } ?: false
        if (hasUsefulMeta && durationRegistry[query] != null && explicitRegistry.containsKey(query) &&
            spotifyMetadataRepaired.contains(query)) {
            return currentMeta
        }

        val spotifyId = trackIdRegistry[query] ?: spotifyTrackIdForPlayback(query) ?: return currentMeta
        val track = runCatching { com.metrolist.spotify.Spotify.track(spotifyId).getOrNull() }
            .onFailure { Log.w(TAG, "Spotify metadata repair failed for $spotifyId", it) }
            .getOrNull()
            ?: return currentMeta

        val repaired = TrackMatchMetadata(
            title = track.name,
            artist = track.artists.joinToString(", ") { it.name },
            album = track.album?.name ?: currentMeta?.album.orEmpty(),
            isrc = track.isrc.orEmpty(),
        )
        metadataRegistry[query] = repaired
        trackIdRegistry[query] = spotifyId
        explicitRegistry[query] = track.explicit
        if (track.durationMs > 0) durationRegistry[query] = track.durationMs
        spotifyMetadataRepaired += query
        return repaired
    }

    /** What YouTube recording each query was matched to ("title — artists"), for checking. */
    internal val chosenMatch = CappedMap<String, String>()

    /** Debug: the source [song] would play from, in the player's order ("none" = unavailable). */
    internal suspend fun whereFrom(song: com.music.aalap.data.entity.SongsModel, ctx: Context): String {
        registerDuration(listOfNotNull(if (song.durationMs > 0) song.url to song.durationMs else null))
        registerMetadata(listOf(song.url to TrackMatchMetadata(title = song.title, artist = song.singer, album = song.album)))
        val sec = song.durationMs / 1000
        runCatching { com.music.aalap.saavn.JioSaavnSource.resolve(song.title, song.singer, sec, song.title) }.getOrNull()?.let { return "jiosaavn" }
        if (runCatching { resolveVideoCandidates(song.url) }.getOrDefault(emptyList()).isNotEmpty()) return "youtube"
        runCatching { com.music.aalap.gaana.GaanaSource.resolve(song.title, song.singer, sec, "", song.title) }.getOrNull()?.let { return "gaana" }
        if (runCatching { resolveVideoCandidates(song.url, YouTube.SearchFilter.FILTER_VIDEO) }.getOrDefault(emptyList()).isNotEmpty()) return "youtube video"
        runCatching { com.music.aalap.saavn.JioSaavnSource.resolve(song.title, song.singer, sec, song.title, relaxed = true) }.getOrNull()?.let { return "jiosaavn (relaxed)" }
        return "none"
    }

    /** Debug: what each source finds for [song] and how long it takes (nothing plays). */
    internal suspend fun auditSources(song: com.music.aalap.data.entity.SongsModel, ctx: Context): Map<String, String> = kotlinx.coroutines.coroutineScope {
        registerDuration(listOfNotNull(if (song.durationMs > 0) song.url to song.durationMs else null))
        registerMetadata(listOf(song.url to TrackMatchMetadata(title = song.title, artist = song.singer, album = song.album)))
        val sec = song.durationMs / 1000
        fun <T> timed(block: suspend () -> T?) = async { val t = System.currentTimeMillis(); val r = runCatching { block() }; Triple(r.getOrNull(), r.exceptionOrNull(), System.currentTimeMillis() - t) }
        val yt = timed { resolveYtPlayback(song.url, com.metrolist.music.constants.AudioQuality.AUTO, ctx)?.let { p -> Regex("mime=([^&]+)").find(p.streamUrl)?.groupValues?.get(1) ?: p.streamUrl.take(40) } }
        val sv = timed { com.music.aalap.saavn.JioSaavnSource.resolve(song.title, song.singer, sec, song.title)?.let { "${it.url.take(30)}" } }
        val ga = timed { com.music.aalap.gaana.GaanaSource.resolve(song.title, song.singer, sec, "", song.title)?.let { it.title + " — " + it.artists } }
        listOf("youtube" to yt, "jiosaavn" to sv, "gaana" to ga).associate { (k, d) ->
            val (r, e, ms) = d.await()
            k to ("${ms} ms: " + (r?.toString() ?: e?.let { "error ${it.javaClass.simpleName}: ${it.message?.take(80)}" } ?: "nothing"))
        }
    }

    /** Debug: the YouTube match for [song] without playing it (null = no acceptable match). */
    internal suspend fun auditMatch(song: com.music.aalap.data.entity.SongsModel): String? {
        registerDuration(listOfNotNull(if (song.durationMs > 0) song.url to song.durationMs else null))
        registerExplicit(listOf(song.url to song.explicit))
        registerLossless(listOf(song.url to song.spotifyTrackId))
        registerMetadata(listOf(song.url to TrackMatchMetadata(title = song.title, artist = song.singer, album = song.album)))
        chosenMatch.remove(song.url)
        val ids = runCatching { resolveVideoCandidates(song.url) }.getOrDefault(emptyList())
        return if (ids.isEmpty()) null else chosenMatch[song.url]
    }

    /**
     * The YouTube recordings for [query], best first, checked against the song's own title,
     * singers, length and album. When none passes, it looks again with just the song's own
     * name and main singer (the full listing, "Agar Tum Saath Ho (From "Tamasha")", can miss
     * the official recording), then with all its singers: a wrong song never plays instead.
     */
    private suspend fun resolveVideoCandidates(
        query: String,
        filter: YouTube.SearchFilter = YouTube.SearchFilter.FILTER_SONG,
    ): List<String> {
        resolveVideoCandidatesOnce(query, filter, null).takeIf { it.isNotEmpty() }?.let { return it }
        val meta = metadataRegistry[query] ?: return emptyList()
        val name = coreTitle(meta.title)
        val main = meta.artist.split(",", "&", " x ").firstOrNull()?.trim().orEmpty()
        val retries = listOf("$name $main", "$name ${meta.artist}").map { it.trim() }.distinct()
            .filter { it.isNotBlank() && it != searchTextForPlayback(query) }
        for (text in retries) {
            Log.d(TAG, "resolveVideoId: checking again as '$text'")
            resolveVideoCandidatesOnce(query, filter, text).takeIf { it.isNotEmpty() }?.let { return it }
        }
        return emptyList()
    }

    private suspend fun resolveVideoCandidatesOnce(
        query: String,
        filter: YouTube.SearchFilter,
        searchAs: String?,
    ): List<String> {
        val searchText = searchAs ?: searchTextForPlayback(query)
        // A raw YouTube videoId is 11 chars with no spaces — accept it directly.
        if (searchText.length == 11 && !searchText.contains(' ')) return listOf(searchText)
        val exactMeta = ensureSpotifyMatchMetadata(query)
        val wantExplicit = explicitRegistry[query]

        suspend fun searchSongs(text: String): List<SongItem> {
            val firstPage = YouTube.search(text, filter)
                .onFailure { Log.w(TAG, "resolveVideoId: YouTube search failed for: $text", it) }
                .getOrNull() ?: return emptyList()
            val found = firstPage.items.filterIsInstance<SongItem>().toMutableList()

            // The explicit edition is often just below the clean edition. Walk two
            // continuation pages before accepting that YouTube Music has no match.
            var continuation = firstPage.continuation
            repeat(2) {
                if (wantExplicit != true || found.any { it.explicit } || continuation == null) return@repeat
                val next = YouTube.searchContinuation(continuation!!).getOrNull() ?: return@repeat
                found += next.items.filterIsInstance<SongItem>()
                continuation = next.continuation
            }
            return found
        }

        val searchQueries = buildList {
            if (wantExplicit == true && !exactMeta?.isrc.isNullOrBlank()) add(exactMeta!!.isrc)
            add(searchText)
            if (wantExplicit == true) add("$searchText explicit")
        }.distinct()
        val hits = searchQueries.flatMap { searchSongs(it) }.distinctBy { it.id }
        if (hits.isEmpty()) {
            Log.w(TAG, "resolveVideoId: no YouTube song results for: $searchText")
            return emptyList()
        }
        // YouTube's top hit is NOT always the requested song (worst for
        // non-English titles). Score every hit against the query — the query is
        // "title artist1, artist2":
        //   +2 artist match, +1 title match, +2 duration match.
        // Duration is the key disambiguator for same-title/different-artist: a
        // wrong-artist song with the same name almost always has a different
        // length, so it never ties the real track once duration is in the score.
        fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        val qn = norm(searchText)
        val wantSec = durationRegistry[query]?.let { it / 1000 }
        val scored = hits.map { h ->
            val cleanTitle = norm(h.title.substringBefore('(').substringBefore('['))
            var s = 0
            if (cleanTitle.isNotEmpty() && qn.contains(cleanTitle)) s += 1
            if (h.artists.any { a -> norm(a.name).let { it.isNotEmpty() && qn.contains(it) } }) s += 2
            // Within ~4s of the Spotify track length → very likely the same recording.
            val hDur = h.duration
            if (wantSec != null && hDur != null && kotlin.math.abs(hDur - wantSec) <= 4) s += 2
            h to s
        }
        val transferScored = if (exactMeta != null) {
            hits.map { ytmusicTransferScore(it, exactMeta, durationRegistry[query] ?: 0) }
        } else {
            emptyList()
        }
        // A hit is "verified" as the right recording when its artist matches the
        // query, OR (when we know the Spotify length) its duration is within ~4s.
        fun verified(h: SongItem): Boolean {
            val artistOk = h.artists.any { a -> norm(a.name).let { it.isNotEmpty() && qn.contains(it) } }
            val d = h.duration
            val durOk = wantSec != null && d != null && kotlin.math.abs(d - wantSec) <= 4
            return artistOk || durOk
        }
        fun isRequestedEdition(item: SongItem): Boolean = when (wantExplicit) {
            true -> item.explicit || (filter == YouTube.SearchFilter.FILTER_VIDEO &&
                Regex("\\b(explicit|uncensored)\\b", RegexOption.IGNORE_CASE).containsMatchIn(item.title))
            false -> !item.explicit
            null -> true
        }
        fun explicitFirst(list: List<SongItem>) =
            if (wantExplicit != null) list.sortedByDescending { it.explicit == wantExplicit } else list
        val ordered = if (transferScored.isNotEmpty()) {
            val accepted = transferScored
                .filter { it.isAcceptableMatch() }
                .filter { isRequestedEdition(it.item) }
                .sortedWith(
                    compareByDescending<CandidateScore> { it.item.explicit == wantExplicit || wantExplicit == null }
                        .thenByDescending { it.score }
                )
                .map { it.item }
            if (accepted.isEmpty()) {
                val best = transferScored.maxByOrNull { it.score }
                Log.w(
                    TAG,
                    "resolveVideoId: rejecting weak YouTube match for '$searchText' " +
                        "(best='${best?.item?.title}' score=${"%.2f".format(best?.score ?: 0.0)} " +
                        "title=${"%.2f".format(best?.titleScore ?: 0.0)} " +
                        "artist=${"%.2f".format(best?.artistEvidenceScore ?: 0.0)} " +
                        "duration=${"%.2f".format(best?.durationScore ?: 0.0)} " +
                        "album=${"%.2f".format(best?.albumScore ?: 0.0)} " +
                        "alt=${best?.unexpectedAlternates.orEmpty().joinToString("/")})",
                )
                return emptyList()
            }
            accepted.distinctBy { it.id }
        } else {
            // Legacy/plain queries without registered Spotify metadata: keep the
            // old best-effort ordering.
            val verifiedRanked = scored
                .filter { verified(it.first) }
                .sortedByDescending { it.second }
                .map { it.first }
            val restRanked = scored
                .filter { !verified(it.first) }
                .sortedByDescending { it.second }
                .map { it.first }
            (explicitFirst(verifiedRanked) + explicitFirst(restRanked))
                .filter(::isRequestedEdition)
                .distinctBy { it.id }
        }

        if (ordered.isEmpty()) return emptyList()
        val chosen = ordered.first()
        if (transferScored.isEmpty() && !verified(chosen)) {
            Log.w(TAG, "resolveVideoId: no verified match for: $searchText (want=${wantSec}s) — best-effort '${chosen.title}'")
        }
        chosenMatch[query] = chosen.title + " \u2014 " + chosen.artists.joinToString { it.name }
        val chosenScore = transferScored.firstOrNull { it.item.id == chosen.id }
        Log.d(
            TAG,
            "resolveVideoId: '$searchText' -> '${chosen.title}' by " +
                chosen.artists.joinToString { it.name } +
                " [explicit=${chosen.explicit} dur=${chosen.duration}s want=${wantSec}s id=${chosen.id}] " +
                (chosenScore?.let {
                    "score=${"%.2f".format(it.score)} title=${"%.2f".format(it.titleScore)} " +
                        "artist=${"%.2f".format(it.artistEvidenceScore)} duration=${"%.2f".format(it.durationScore ?: 0.0)} " +
                        "album=${"%.2f".format(it.albumScore ?: 0.0)} " +
                        "altPenalty=${"%.2f".format(it.alternatePenalty)} " +
                        "alt=${it.unexpectedAlternates.joinToString("/")}"
                } ?: "${ordered.count { verified(it) }} verified/${ordered.size}"),
        )
        return ordered.map { it.id }.distinct()
    }

    /**
     * Resolves a playable YouTube stream for [query], falling back through up to
     * 3 ranked video candidates when one has no obtainable stream.
     */
    internal suspend fun resolveYtPlayback(
        query: String,
        audioQuality: com.metrolist.music.constants.AudioQuality,
        appContext: Context,
        allowVideos: Boolean = false,
    ): YTPlayerUtils.PlaybackData? =
        // The PoToken/solver WebViews wait on JS callbacks with no deadline; a hung
        // WebView left playback at 0:00 forever (#95, #79) instead of failing over.
        kotlinx.coroutines.withTimeoutOrNull(45_000L) {
            resolveYtPlaybackUnbounded(query, audioQuality, appContext, allowVideos)
        } ?: null.also { Log.w(TAG, "YouTube resolve failed or timed out for: ${searchTextForPlayback(query)}") }

    /** The YouTube video each play query was matched to (feeds "Up next" recommendations). */
    private val matchedVideoIds = CappedMap<String, String>()

    /**
     * YouTube video id for a song: the one playback used, else the best match from a
     * search (the same matching playback uses). Null if YouTube has no match.
     */
    /** Pins [query] to a known YouTube video (e.g. one YouTube Music suggested), so playback skips the search. */
    fun rememberVideoId(query: String, videoId: String) {
        if (query.isNotBlank() && videoId.isNotBlank()) matchedVideoIds.putIfAbsent(query, videoId)
    }

    suspend fun youTubeIdFor(query: String): String? =
        matchedVideoIds[query] ?: runCatching { resolveVideoCandidates(query).firstOrNull() }.getOrNull()
            ?.also { matchedVideoIds[query] = it }

    private suspend fun resolveYtPlaybackUnbounded(
        query: String,
        audioQuality: com.metrolist.music.constants.AudioQuality,
        appContext: Context,
        // Downloads also try other uploads (lyric videos…) whatever the playback setting says.
        allowVideos: Boolean = false,
    ): YTPlayerUtils.PlaybackData? {
        val connectivityManager =
            appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val tried = mutableSetOf<String>()
        suspend fun tryIds(ids: List<String>): YTPlayerUtils.PlaybackData? {
            for (videoId in ids) {
                if (!tried.add(videoId)) continue
                // One hung candidate must not use up the whole budget.
                (kotlinx.coroutines.withTimeoutOrNull(15_000L) {
                    YTPlayerUtils.playerResponseForPlayback(
                        videoId = videoId,
                        audioQuality = audioQuality,
                        connectivityManager = connectivityManager,
                    )
                } ?: Result.failure(java.io.IOException("timed out"))).fold(
                    onSuccess = { matchedVideoIds[query] = videoId; return it },
                    onFailure = { Log.w(TAG, "stream failed for $videoId (${it.message}) — trying next candidate for: ${searchTextForPlayback(query)}") },
                )
            }
            return null
        }
        matchedVideoIds[query]?.let { known -> tryIds(listOf(known))?.let { return it } }
        // A podcast episode: its full upload on YouTube, matched by title (song rules reject it).
        if (query.startsWith("episode:")) {
            val ep = queuedByQuery(query)
            val title = ep?.title ?: metadataRegistry[query]?.title.orEmpty()
            val show = ep?.singer ?: metadataRegistry[query]?.artist.orEmpty()
            if (title.isNotBlank()) {
                // Plain searches work best: the title's main part (before "|"), then with the show's
                // name; the long full title with tags brought unrelated videos.
                // YouTube Music's podcast episodes first; plain videos only if that finds nothing.
                suspend fun search(q: String, filter: YouTube.SearchFilter) = runCatching {
                    YouTube.search(q, filter).getOrNull()?.items.orEmpty().take(8).mapNotNull { item ->
                        when (item) {
                            is com.metrolist.innertube.models.EpisodeItem -> item.id to item.title
                            is com.metrolist.innertube.models.SongItem -> item.id to item.title
                            else -> null
                        }
                    }
                }.getOrDefault(emptyList())
                val queries = com.music.aalap.playback.PodcastMatch.queries(title, show)
                val episodes = queries.flatMap { search(it, YouTube.SearchFilter.FILTER_EPISODE) }.distinctBy { it.first }
                val found = episodes.takeIf { com.music.aalap.playback.PodcastMatch.best(title, it) != null }
                    ?: (episodes + queries.flatMap { search(it, YouTube.SearchFilter.FILTER_VIDEO) }).distinctBy { it.first }
                val id = com.music.aalap.playback.PodcastMatch.best(title, found)
                Log.d(TAG, "podcast '$title': ${found.size} videos, picked $id — " + found.take(5).joinToString(" | ") { it.second })
                if (id != null) tryIds(listOf(id))?.let { return it }
            }
            return null
        }
        tryIds(resolveVideoCandidates(query).take(3))?.let { return it }
        if (!allowVideos && !com.music.aalap.data.preferences.isVideoFallbackEnabled(appContext)) {
            Log.w(TAG, "song candidates exhausted and video fallback disabled for: ${searchTextForPlayback(query)}")
            return null
        }
        // Song results exhausted (e.g. every official upload is age-restricted and
        // we're not signed in to YouTube). Regular video uploads — lyric videos,
        // reuploads — usually aren't age-gated: last-resort pass over those.
        Log.w(TAG, "song candidates exhausted, trying video search for: ${searchTextForPlayback(query)}")
        tryIds(resolveVideoCandidates(query, YouTube.SearchFilter.FILTER_VIDEO).take(3))?.let { return it }
        Log.e(TAG, "All YouTube candidates failed for: ${searchTextForPlayback(query)}")
        return null
    }

    private fun buildAudioAttributes() =
        androidx.media3.common.AudioAttributes.Builder()
            .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MUSIC)
            .setUsage(androidx.media3.common.C.USAGE_MEDIA)
            .build()

    /**
     * Build an ExoPlayer that reads through the shared media cache (so preloaded intro
     * bytes are reused) and carries its own [CrossfadeFilterAudioProcessor] so the DJ-style
     * low/high-pass sweep can be applied per track during a crossfade. The filter is
     * disabled (pass-through) outside a crossfade, so there's no overhead in normal playback.
     *
     * @param handleAudioFocus true for the active/session player, false for the transient
     *   secondary (incoming) player so it doesn't fight the primary for focus mid-fade.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun createPlayerWithFilter(
        context: Context,
        handleAudioFocus: Boolean,
    ): Pair<ExoPlayer, com.music.aalap.audio.CrossfadeFilterAudioProcessor> {
        val filter = com.music.aalap.audio.CrossfadeFilterAudioProcessor()
        val renderers = object : androidx.media3.exoplayer.DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): androidx.media3.exoplayer.audio.AudioSink =
                androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                    // A deeper audio buffer (1–2 s instead of 0.25–0.75 s): the player and the
                    // decoder wake a few times a second instead of dozens. Matters most when
                    // the phone can't hand music to its audio chip (Samsung's Dolby Atmos turns
                    // that off), where Aalap decodes every song itself for hours.
                    .setAudioTrackBufferSizeProvider(
                        androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider.Builder()
                            .setMinPcmBufferDurationUs(1_000_000)
                            .setMaxPcmBufferDurationUs(2_000_000)
                            .build(),
                    )
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessorChain(
                        androidx.media3.exoplayer.audio.DefaultAudioSink.DefaultAudioProcessorChain(
                            filter,
                            // Measures each song's tempo and energy as it plays (for recommendations).
                            com.music.aalap.audio.AudioFeatureTap(),
                        ),
                    ).build()
        }
        val p = ExoPlayer.Builder(context)
            .setMediaSourceFactory(
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
                    cacheDataSourceFactory(context),
                ),
            )
            .setRenderersFactory(renderers)
            .setLoadControl(buildLoadControl(context))
            .setAudioAttributes(buildAudioAttributes(), handleAudioFocus)
            .setHandleAudioBecomingNoisy(handleAudioFocus)
            // The playback loop sleeps until there's work (it woke every 10 ms while playing,
            // even for audio only, and with offload it lets the processor sleep for seconds).
            .experimentalSetDynamicSchedulingEnabled(true)
            // Processor and Wi-Fi stay awake while music plays (only then), so a song keeps
            // loading with the screen off instead of stalling when the phone dozes.
            .setWakeMode(androidx.media3.common.C.WAKE_MODE_NETWORK)
            .build()
        // One shared session for every player so the Sound effects (EQ, bass,
        // normalise) follow crossfades and lossless swaps without re-attaching.
        p.audioSessionId = com.music.aalap.audio.AudioEffects.sessionId(context)
        // The output picked in the player (Bluetooth, headphones, the phone), for every player.
        preferredOutput?.let { runCatching { p.setPreferredAudioDevice(it) } }
        p.setPlaybackSpeed(com.music.aalap.data.preferences.getPlaybackSpeed(context))
        android.os.Handler(android.os.Looper.getMainLooper()).post { applyOffload() }
        return p to filter
    }

    /**
     * Buffering policy. Fast loading starts after ~0.5 s of audio and keeps fetching up
     * to 10 minutes ahead (the whole song), so playback starts sooner and survives patchy
     * mobile data. Otherwise ExoPlayer's defaults (2.5 s to start, ~50 s ahead).
     */
    private fun buildLoadControl(context: Context): androidx.media3.exoplayer.LoadControl {
        val fast = com.music.aalap.data.preferences.isFastLoading(context)
        playerFastLoading = fast
        // Up to 10 minutes ahead, but never more than ExoPlayer's audio memory budget (~13 MB):
        // time came before size, so a FLAC song (40 MB and more) sat whole in memory, twice
        // during a crossfade, and Android closed Aalap for memory in the background. 13 MB is
        // the whole song at 320 kbps and over a minute of FLAC. After a stall it waits for
        // 2.5 s of sound (was 1.5 s), so a weak connection doesn't stutter stop-start.
        return if (fast) {
            androidx.media3.exoplayer.DefaultLoadControl.Builder()
                .setBufferDurationsMs(30_000, 600_000, 500, 2_500)
                .setPrioritizeTimeOverSizeThresholds(false)
                .build()
        } else {
            androidx.media3.exoplayer.DefaultLoadControl()
        }
    }

    /** The fast-loading setting the current player was built with. */
    @Volatile private var playerFastLoading: Boolean? = null

    private fun ensurePlayer(context: Context) {
        appCtx = context.applicationContext
        // The setting changed since this player was built: rebuild it now, at a song
        // change (the old item is being replaced anyway). The session re-binds via
        // onPlayerCreated, and the shared audio session keeps the Sound effects.
        val wantFast = com.music.aalap.data.preferences.isFastLoading(appCtx!!)
        if (player != null && playerFastLoading != null && playerFastLoading != wantFast && !isCrossfading) {
            runCatching { player?.release() }
            player = null
        }
        if (player == null) {
            val (p, filter) = createPlayerWithFilter(context, handleAudioFocus = true)
            player = p
            currentPlayerFilter = filter
            p.addListener(midPlayErrorListener)
            onPlayerCreated?.invoke(p)
        }
    }

    /**
     * Catches ExoPlayer errors that happen mid-stream (expired CDN URL, network drop,
     * HTTP 403/404, decode failure, etc.) — none of which were previously handled,
     * so the player would silently go idle.
     *
     * IO errors (2xxx) get one re-resolve attempt: the cached URL is discarded and a
     * fresh one is fetched; if that succeeds we resume from where we left off.
     * Non-IO errors (decode, DRM, etc.) skip straight to the next track.
     */
    // ── Same song, same recording ──
    // A source can return a song with the right title but a different recording: the music
    // video (extra intro, dialogue), a short clip, an extended or sped-up upload. Heard as
    // "the song ends early", "a line plays twice", "it's too fast/slow" or "a different song".
    // Spotify knows how long the real song is, so once a stream starts its length is compared;
    // a clear mismatch drops that source for this song and the next source is used instead.

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    /** Song → sources (comma-separated) that gave a different recording or failed mid-song. */
    private val wrongSource = CappedMap<String, String>(500)
    @Volatile private var versionCheckedFor: String? = null

    private fun checkVersion() {
        val p = player ?: return
        val song = currentRequest.takeIf { it.isNotBlank() } ?: return
        if (versionCheckedFor == song || isCrossfading) return
        val actual = p.duration.takeIf { it != androidx.media3.common.C.TIME_UNSET && it > 0 } ?: return
        versionCheckedFor = song
        val expected = durationRegistry[song]?.toLong() ?: return
        val source = sourceCache[song] ?: return
        if (source !in STREAM_SOURCES || !com.music.aalap.data.recommendation.engine.SongVersion.differentRecording(expected, actual)) return
        Log.w("AalapSource", "$source gave a different recording (${actual / 1000}s, the song is ${expected / 1000}s): $song")
        replaceSource(song, source)
    }

    /**
     * A fresh stream of [song] from [source] only (the others are skipped for this one lookup),
     * so a broken link is replaced by the same recording. Null when that source can't.
     */
    private suspend fun resolveFromSource(song: String, ctx: Context, source: String): String? {
        if (source !in STREAM_SOURCES) return null
        val before = wrongSource[song]
        wrongSource[song] = listOfNotNull(before, *(STREAM_SOURCES - source).toTypedArray()).joinToString(",")
        return try {
            resolveStreamUrl(song, ctx, forPlayback = true, allowLossless = false)?.takeIf { sourceCache[song] == source }
        } finally {
            if (before == null) wrongSource.remove(song) else wrongSource[song] = before
        }
    }

    /** Drops [source] for [song] and plays the same song from the next source that has it. */
    private fun replaceSource(song: String, source: String, resumeAtMs: Long = -1L) {
        wrongSource[song] = listOfNotNull(wrongSource[song], source).joinToString(",")
        streamCache.remove(song); sourceCache.remove(song)
        val ctx = appCtx ?: return
        scope.launch {
            // Nothing else has it: the stream already playing carries on.
            val fresh = resolveStreamUrl(song, ctx, forPlayback = true) ?: return@launch
            withContext(Dispatchers.Main) {
                if (currentRequest != song) return@withContext
                val pos = if (resumeAtMs >= 0) resumeAtMs else player?.currentPosition ?: 0L
                versionCheckedFor = null
                player?.setMediaItem(buildMediaItem(fresh, streamMimeType(fresh)))
                player?.prepare()
                // A broken stream carries on where it stopped, wherever that was (it restarted from
                // 0:00 when it broke in the first 30 s: the opening played twice). A wrong version
                // found in the first seconds starts over, near 0:00 anyway.
                if (resumeAtMs >= 0) { if (pos > 2_000L) player?.seekTo(pos) }
                else if (pos > 30_000L) player?.seekTo(pos)
                player?.play()
            }
        }
    }

    private val STREAM_SOURCES = setOf("JioSaavn", "YouTube", "Gaana")
    /** The source a song was playing from when its stream broke (its cache entry is cleared). */
    private val lastSourceFor = CappedMap<String, String>(200)
    private fun streamSourceFor(song: String): String? = lastSourceFor[song]?.ifBlank { null }

    private val midPlayErrorListener = object : Player.Listener {
        // Track end is detected here, not in the UI: Compose stops when the screen is
        // off or the app is in the background, so the queue used to stall there.
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val query = mediaItem?.mediaId ?: return
            if (query != preloadedNext) return
            // Gapless move onto the preloaded track: it is now the current request.
            preloadedNext = null
            currentRequest = query
            retriedRequest = null
            val p = player ?: return
            if (p.currentMediaItemIndex > 0) p.removeMediaItems(0, p.currentMediaItemIndex)
            if (offloadPending) { offloadPending = false; appliedOffload = null; applyOffload(force = true) }
            appCtx?.let { ctx ->
                scope.launch { resolveStreamUrl(query, ctx, forPlayback = true) } // badge
                soulseekLookahead(ctx)
            }
            onPreloadedTrackStarted?.invoke(query)
            // The preloaded stream's length is known by now: check it's the same recording.
            mainHandler.postDelayed({ checkVersion() }, 1_000L)
        }

        // Play/pause from the notification, headset or car goes straight to the player;
        // mirror it so the in-app button doesn't keep showing the old state.
        // Real listening time (History minutes) counts only while audio is coming out.
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // (The outgoing song of a blend ends while the incoming one already sounds.)
            audible.value = isPlaying || (isCrossfading && secondaryPlayer?.isPlaying == true)
            playerPlaying.value = isPlaying
            com.music.aalap.data.preferences.ListenClock.playingChanged(isPlaying)
            if (!isPlaying) applyPendingOffload()
            // Music is playing: Media3's own notification keeps the foreground from here.
            if (isPlaying) appCtx?.let { com.music.aalap.ui.notification.StartupService.stop(it) }
        }

        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            watchNudge.trySend(Unit)
        }

        override fun onPlaybackParametersChanged(p: androidx.media3.common.PlaybackParameters) {
            watchNudge.trySend(Unit)
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady && switchPause) return
            // Paused by Android mid-blend (another app took the audio, headphones or Bluetooth
            // came off): only this player handles that, so the incoming one kept playing, out
            // of the speaker, while the screen still said playing. Stop the blend too.
            if (!playWhenReady && isCrossfading) cancelCrossfade()
            if (!isCrossfading) boundState?.updatePlayingState(playWhenReady)
            // However it was paused (in Aalap, notification, headset, car), keep the resume point.
            if (!playWhenReady) savePosition()
        }

        // A call or another app's sound mutes this player for a while (it stays "playing"):
        // the incoming player of a blend doesn't follow that, so the blend is dropped.
        override fun onPlaybackSuppressionReasonChanged(reason: Int) {
            if (reason != Player.PLAYBACK_SUPPRESSION_REASON_NONE && isCrossfading) cancelCrossfade()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            // Mid-crossfade the outgoing player may end first; the blend advances itself.
            // An emptied playlist also reports ENDED (playSong clears it on every tap);
            // treating that as a finished song skipped the track the user just picked.
            if (playbackState == Player.STATE_READY) mainHandler.post { checkVersion() }
            if (playbackState != Player.STATE_ENDED || (player?.mediaItemCount ?: 0) == 0) return
            // Remembered, so a blend that then can't find the next song still moves on.
            if (isCrossfading) endedWhileCrossfading = true else onTrackEnded?.invoke()
        }

        override fun onPlayerError(error: PlaybackException) {
            // A queued-ahead track can fail after the player moved onto it.
            val song = player?.currentMediaItem?.mediaId?.takeIf { it.isNotBlank() }
                ?: currentRequest.takeIf { it.isNotBlank() } ?: return
            preloadedNext = null
            Log.w(TAG, "mid-play error for $song: ${error.errorCodeName} (code ${error.errorCode})")
            // Drop the cached URL — it may have expired (YouTube signing, lossless CDN).
            val sourceBefore = sourceCache[song]
            lastSourceFor[song] = sourceBefore.orEmpty()
            streamCache.remove(song)
            sourceCache.remove(song)
            val ctx = appCtx ?: run { onStreamFailed?.invoke(song); return }
            // Re-resolve again only if playback got further since the last one: YouTube
            // can 403 a stream after ~1 min (#76, #48), and each fresh URL plays on. A URL
            // that fails at the same spot again is dead, so skip instead of looping.
            val pos = player?.currentPosition ?: 0L
            val madeProgress = retriedRequest != song || pos > retriedAtMs + 10_000L
            val isIoError = error.errorCode in 2000..2999 && madeProgress
            retriedRequest = song
            retriedAtMs = pos
            scope.launch {
                if (isIoError) {
                    // A short wait for a network blip (it was 3 s of silence before anything was tried).
                    delay(600L)
                    // User may have manually skipped while we were waiting — bail if so.
                    if (currentRequest != song) return@launch
                    // A fresh link from the SAME source first: the same recording, so it carries on
                    // at exactly the same word. Another source's copy can start a second or two
                    // earlier or later, which repeated or skipped a line.
                    val fresh = sourceBefore?.let { resolveFromSource(song, ctx, it) }
                        ?: resolveStreamUrl(song, ctx, forPlayback = true)
                    if (fresh != null && currentRequest == song) {
                        val savedPos = withContext(Dispatchers.Main) { player?.currentPosition ?: 0L }
                        withContext(Dispatchers.Main) {
                            player?.setMediaItem(buildMediaItem(fresh, streamMimeType(fresh)))
                            player?.prepare()
                            if (savedPos > 5_000L) player?.seekTo(savedPos)
                            player?.play()
                        }
                        return@launch
                    }
                }
                // Not a network blip: this source's stream is broken. Before giving up on the song
                // (which skipped it mid-play), try the same song from the next source, same spot.
                val failedSource = sourceCache[song] ?: streamSourceFor(song)
                if (failedSource in STREAM_SOURCES && failedSource !in (wrongSource[song]?.split(',') ?: emptyList())) {
                    Log.w("AalapSource", "$failedSource stream broke mid-song (${error.errorCodeName}): trying the next source for $song")
                    withContext(Dispatchers.Main) { replaceSource(song, failedSource!!, pos) }
                    return@launch
                }
                withContext(Dispatchers.Main) { onStreamFailed?.invoke(song) }
            }
        }
    }

    /**
     * Sound is really coming out: the player is playing, not paused, loading, stalled, failed or
     * muted by a call / another app. The "play" button follows what was asked for; things that
     * show music moving (the cover's bars) follow this. Main thread, Compose-observable.
     */
    val audible = androidx.compose.runtime.mutableStateOf(false)

    /** The main player is playing (for the position watch, which sleeps otherwise). */
    private val playerPlaying = kotlinx.coroutines.flow.MutableStateFlow(false)

    /**
     * Where the music comes out, picked in the player (null: where Android sends it). Applies to
     * the playing player and any made after (crossfade, lossless upgrade). If that device
     * disconnects, Android plays where it normally would and the choice is forgotten.
     */
    @Volatile var preferredOutput: android.media.AudioDeviceInfo? = null
        private set

    fun setOutput(device: android.media.AudioDeviceInfo?) {
        preferredOutput = device
        listOfNotNull(player, secondaryPlayer).forEach { runCatching { it.setPreferredAudioDevice(device) } }
        // The picked output may have its own sound settings.
        com.music.aalap.audio.AudioEffects.refreshOutput(com.music.aalap.MyApplication.instance)
    }

    /** The picked output, or null if none is picked or it has gone away. */
    fun pickedOutputId(context: Context): Int? {
        val id = preferredOutput?.id ?: return null
        val still = com.music.aalap.audio.OutputDevices.connected(context).any { it.first.id == id }
        if (!still) setOutput(null)
        return if (still) id else null
    }

    /** The live ExoPlayer instance (may be null before first play). */
    val exoPlayer: ExoPlayer? get() = player

    /** Make sure the player exists (used by the media-session service). */
    fun ensureCreated(context: Context) = ensurePlayer(context.applicationContext)

    /** Notified right after the ExoPlayer is built so the session can attach to it. */
    @Volatile var onPlayerCreated: ((ExoPlayer) -> Unit)? = null

    fun isPlaying(): Boolean {
        if (webPlaybackActive()) return SpotifyWebPlayer.isPlaying
        return player?.isPlaying ?: false
    }

    fun webPlaybackActive(): Boolean {
        if (!webPlayerEnabled) return false
        val ctx = appCtx ?: return false
        // Spotify web playback needs: user hasn't opted out, the WebView actually has
        // Widevine, AND the user is logged into Spotify (sp_dc). Missing any of these
        // → fall back to the YouTube/FLAC engine so playback is never silent.
        return com.music.aalap.data.preferences.isWebPlaybackEnabled(ctx) &&
            SpotifyWebPlayer.canPlay &&
            com.music.aalap.data.api.SpotifySession.spDc(ctx).isNotBlank()
    }

    // ── Session restore (survive app restarts) ──
    // Set at launch from the persisted playback state; the first playSong for
    // this query seeks to the saved position, and play() with an empty player
    // re-resolves the track instead of doing nothing.
    @Volatile private var restoreQuery: String? = null
    @Volatile private var restorePositionMs: Long = 0L

    /** Where the restored song will resume, while it hasn't been played yet since launch (Home's Continue card). */
    fun pendingResumeMs(query: String): Long? = restorePositionMs.takeIf { restoreQuery != null && restoreQuery == query }

    fun setRestorePoint(query: String, positionMs: Long) {
        if (query.isBlank()) return
        restoreQuery = query
        restorePositionMs = positionMs.coerceAtLeast(0L)
    }

    fun play() {
        if (webPlaybackActive()) { SpotifyWebPlayer.resume(); return }
        // Nothing loaded: a fresh launch (the restored session track), or the player was let go
        // when Aalap closed while paused. Play then did nothing while the screen said "playing";
        // start the current song again, from where it stopped.
        if ((player?.mediaItemCount ?: 0) == 0) {
            val ctx = appCtx ?: return
            // Already being found: it starts by itself.
            if (finding != null) return
            val q = restoreQuery ?: boundState?.let { s -> s.queue.value.firstOrNull { it.id == s.songId.value }?.url }
            if (q != null) {
                if (restoreQuery == null) com.music.aalap.data.preferences.loadLastPlayback(ctx)
                    ?.takeIf { (song, pos) -> song.url == q && pos > 0 }
                    ?.let { (_, pos) -> setRestorePoint(q, pos) }
                playSong(q, ctx)
                return
            }
        }
        player?.play()
    }

    fun pause() {
        cancelCrossfade()
        if (webPlaybackActive()) { SpotifyWebPlayer.pause(); return }
        player?.let {
            // (The resume point is kept by the player's pause callback, whoever paused.)
            it.playWhenReady = false
        }
    }

    /**
     * Keeps where the song in the player is, as the resume point of the saved song, only when
     * they're the same song: during a skip the old song's position was saved against the new
     * one, and a later restore started it 30-odd seconds in. Main thread.
     */
    private fun savePosition() {
        val ctx = appCtx ?: return
        val p = player ?: return
        val pos = p.currentPosition
        if (pos > 0) com.music.aalap.data.preferences.saveLastPosition(ctx, p.currentMediaItem?.mediaId, pos)
        // A podcast episode also keeps its own place, so it continues there next time.
        val id = p.currentMediaItem?.mediaId
        if (pos > 0 && id != null && id.startsWith("episode:")) queuedByQuery(id)?.let { ep ->
            val len = p.duration.takeIf { it > 0 } ?: ep.durationMs.toLong()
            scope.launch { runCatching { com.music.aalap.data.local.Podcasts.save(ctx, ep, pos, len) } }
        }
    }

    fun stop() {
        cancelCrossfade()
        player?.stop()
    }

    /** Jumps [deltaMs] forward (or back, when negative) within the current song. */
    fun skipBy(deltaMs: Long) {
        val now = progress().positionMs
        val len = getDuration()
        val to = (now + deltaMs).coerceAtLeast(0L).let { if (len > 0) it.coerceAtMost(len - 1_000L) else it }
        seekTo(to)
    }

    fun seekTo(position: Long) {
        cancelCrossfade()
        if (webPlaybackActive()) { SpotifyWebPlayer.seekTo(position); return }
        player?.seekTo(position)
    }

    fun release() {
        positionWatchJob?.cancel()
        cancelCrossfade()
        player?.release()
        player = null
        audible.value = false
        playerPlaying.value = false
    }

    fun getDuration(): Long {
        if (webPlaybackActive()) return SpotifyWebPlayer.durationMs
        // ExoPlayer reports C.TIME_UNSET (a huge negative) while a stream loads.
        return (player?.duration ?: 0L).coerceAtLeast(0L)
    }

    fun getCurrentPosition(): Long {
        if (webPlaybackActive()) return SpotifyWebPlayer.positionMs
        return (player?.currentPosition ?: 0L).coerceAtLeast(0L)
    }

    /**
     * Where the song on screen is, read from the player (see [PlaybackSync]): the position only
     * counts when the player holds that song, and its length falls back to the catalogue's
     * until the stream gives its own. Call on the main thread (the player lives there).
     */
    fun progress(): com.music.aalap.playback.PlaybackSync.Progress {
        val shown = boundState?.let { s -> s.queue.value.firstOrNull { it.id == s.songId.value } }
        if (webPlaybackActive()) return com.music.aalap.playback.PlaybackSync.Progress(
            SpotifyWebPlayer.positionMs.coerceAtLeast(0L), SpotifyWebPlayer.durationMs.coerceAtLeast(0L),
        )
        val p = player
        // Nothing to compare against (no queue yet): the player's own reading.
        val shownQuery = shown?.url ?: p?.currentMediaItem?.mediaId.orEmpty()
        return com.music.aalap.playback.PlaybackSync.progress(
            shownQuery = shownQuery,
            playerQuery = p?.currentMediaItem?.mediaId,
            playerPositionMs = p?.currentPosition ?: 0L,
            playerDurationMs = p?.duration ?: 0L,
            listedDurationMs = (shown?.durationMs ?: 0).toLong(),
            resumeAtMs = if (restoreQuery != null && restoreQuery == shownQuery) restorePositionMs else 0L,
        )
    }

    fun isPrepared(): Boolean {
        val playerState = player?.playbackState
        return playerState != null && playerState != ExoPlayer.STATE_IDLE && playerState != ExoPlayer.STATE_ENDED
    }

    // ── Crossfade + DJ-style mixing ──
    // The end of the current track is blended into the start of the next over a user-set
    // window (Settings). A second, transient ExoPlayer plays the incoming track while the
    // primary fades out; volumes follow an equal-power (cos/sin) curve so total loudness
    // stays constant. In DJ mode, the outgoing track is low-passed (treble drops out) and the
    // incoming track high-passed (bass fills in) via per-player [CrossfadeFilterAudioProcessor]s,
    // swept on an S-curve — like a real DJ mixer. When the blend finishes the secondary player
    // is promoted to primary and the media session is re-bound to it via [onPlayerSwapped].
    private const val CF_LPF_START_HZ = 20000f
    private const val CF_LPF_END_HZ = 200f
    private const val CF_HPF_START_HZ = 2000f
    private const val CF_HPF_END_HZ = 20f
    private const val CF_SIGMOID_K = 6f

    @Volatile private var appCtx: Context? = null
    @Volatile private var boundState: CurrentSongState? = null
    @Volatile private var currentPlayerFilter: com.music.aalap.audio.CrossfadeFilterAudioProcessor? = null
    @Volatile private var secondaryPlayer: ExoPlayer? = null
    @Volatile private var secondaryPlayerFilter: com.music.aalap.audio.CrossfadeFilterAudioProcessor? = null
    @Volatile private var isCrossfading = false
    /** The outgoing song reached its end during a blend (its end is then the blend's job). */
    @Volatile private var endedWhileCrossfading = false
    @Volatile private var crossfadeJob: kotlinx.coroutines.Job? = null
    @Volatile private var positionWatchJob: kotlinx.coroutines.Job? = null
    @Volatile private var pendingNextSong: com.music.aalap.data.entity.SongsModel? = null
    @Volatile private var pendingNextSongIdx: Int = 0

    /** Notified (on the main thread) when the active ExoPlayer instance changes after a
     *  crossfade, so the media session can re-bind to the promoted player. */
    @Volatile var onPlayerSwapped: ((ExoPlayer) -> Unit)? = null

    /** Give the player access to the shared queue/now-playing state so it can advance the
     *  app's notion of "current track" itself when a crossfade fires. Called once at startup. */
    fun bindState(state: CurrentSongState) { boundState = state }

    /** The queue's entry for a play query (null if it isn't queued). */
    private fun queuedByQuery(query: String): com.music.aalap.data.entity.SongsModel? =
        if (query.isBlank()) null else runCatching { boundState?.queue?.value?.firstOrNull { it.url == query } }.getOrNull()

    /** The queue's copy of a song (title, cover, ids), e.g. to remember a like's details. */
    fun queuedSong(id: Int): com.music.aalap.data.entity.SongsModel? =
        runCatching { boundState?.queue?.value?.firstOrNull { it.id == id } }.getOrNull()

    fun isCrossfadeActive(): Boolean = isCrossfading

    private fun sigmoid(t: Float): Float = 1.0f / (1.0f + exp(-CF_SIGMOID_K * (t - 0.5f)))

    private fun expInterpolate(start: Float, end: Float, t: Float): Float {
        if (start <= 0f || end <= 0f) return end
        return exp(ln(start) + (ln(end) - ln(start)) * t).toFloat()
    }

    /** Cancel an in-flight crossfade and tear down the secondary player, restoring the
     *  primary to full volume with its filter disabled. Safe to call when not crossfading. */
    private fun cancelCrossfade() {
        if (!isCrossfading && secondaryPlayer == null) return
        crossfadeJob?.cancel()
        crossfadeJob = null
        currentPlayerFilter?.enabled = false
        secondaryPlayerFilter?.enabled = false
        runCatching { secondaryPlayer?.release() }
        secondaryPlayer = null
        secondaryPlayerFilter = null
        player?.volume = 1f
        isCrossfading = false
        pendingNextSong = null
    }

    /** (Re)start the loop that watches playback position and fires a crossfade as the
     *  current track approaches its end. */
    private var posSaveTick = 0

    /** Wakes the watcher early: you jumped in the song, or another one started. */
    private val watchNudge = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    private fun startPositionWatch() {
        positionWatchJob?.cancel()
        positionWatchJob = scope.launch {
            var nearEnd = false
            var wait = 1_000L
            while (isActive) {
                // Paused, stopped or loading: nothing to watch (a pause saves the position by
                // itself). It woke every second for as long as the player existed.
                if (!playerPlaying.value) { playerPlaying.first { it }; nearEnd = false; wait = 1_000L }
                // Once a second, four times a second only near a song's end (crossfade and the
                // gapless hand-over need it there); with the screen off it rests longer until the
                // end is close (see WatchPace). Seeking or a new song wakes it at once.
                kotlinx.coroutines.withTimeoutOrNull(wait) { watchNudge.receive() }
                val ctx = appCtx ?: continue
                val (left, speed) = player?.let { p -> withContext(Dispatchers.Main) {
                    (if (p.duration > 0) p.duration - p.currentPosition else null) to p.playbackParameters.speed
                } } ?: (null to 1f)
                wait = WatchPace.waitMs(left, speed, com.music.aalap.MyApplication.isInForeground)
                nearEnd = left != null && left < WatchPace.NEAR_END_MS
                // Persist the position every few seconds so a relaunch resumes mid-track.
                if ((++posSaveTick % (if (nearEnd) 12 else 4) == 0 || wait > 2_000) && !webPlaybackActive()) {
                    withContext(Dispatchers.Main) { if (player?.isPlaying == true) savePosition() }
                }
                if (isCrossfading) continue
                // No crossfade while the audio chip plays on its own (see applyOffload).
                val crossfadeMs = if (offloading) 0 else com.music.aalap.data.preferences.getCrossfadeMs(ctx)
                managePreload(ctx, crossfadeMs)
                if (crossfadeMs <= 0) continue
                val state = boundState ?: continue
                if (state.repeat.value) continue // repeat-one loops the same track
                val p = player ?: continue
                val playing = withContext(Dispatchers.Main) { p.isPlaying }
                if (!playing) continue
                val dur = withContext(Dispatchers.Main) { p.duration }
                val pos = withContext(Dispatchers.Main) { p.currentPosition }
                if (dur <= 0 || pos < 0) continue
                if (pos >= dur - crossfadeMs) {
                    triggerCrossfade(ctx, crossfadeMs)
                }
            }
        }
    }

    /**
     * Queue the next track inside ExoPlayer ~30 s before the current one ends, so it
     * starts gaplessly and the session never reports "stopped" between tracks.
     * Crossfade and repeat keep their own paths; a stale preload is removed.
     */
    @Volatile private var preResolved: String? = null

    private suspend fun preResolveForBlend(next: String, ctx: Context, p: ExoPlayer) {
        if (preResolved == next || streamCache.containsKey(next)) return
        val (pos, dur) = withContext(Dispatchers.Main) { p.currentPosition to p.duration }
        if (dur <= 0 || dur - pos > 30_000L) return
        preResolved = next // once per song, even if it finds nothing (the blend tries again)
        scope.launch { runCatching { resolveStreamUrl(next, ctx) } }
    }

    private suspend fun managePreload(ctx: Context, crossfadeMs: Int) {
        val state = boundState ?: return
        val p = player ?: return
        val next = withContext(Dispatchers.Main) {
            val q = state.queue.value
            val cur = q.indexOfFirst { it.id == state.songId.value }
            // Looping the playlist forever: after the last song comes the first.
            (q.getOrNull(cur + 1) ?: q.firstOrNull()?.takeIf { state.repeatMode.value == RepeatMode.LIST && q.size > 1 })?.takeIf { cur >= 0 }
        }
        val wanted = next?.url?.takeIf { crossfadeMs <= 0 && !state.repeat.value && !webPlaybackActive() }
        val queued = preloadedNext
        if (queued != null && queued != wanted) {
            // Repeat/crossfade turned on or the queue changed: drop the queued track.
            withContext(Dispatchers.Main) {
                if (p.mediaItemCount > 1) p.removeMediaItems(1, p.mediaItemCount)
            }
            preloadedNext = null
        }
        // Crossfade blends on a second player instead, and used to look the next song up only
        // in the last seconds: when that took longer (lossless, YouTube), the song ended into
        // silence. Its stream is found ~30 s ahead instead (only the address, nothing played).
        if (crossfadeMs > 0 && next != null && !state.repeat.value && !webPlaybackActive()) {
            preResolveForBlend(next.url, ctx, p)
            return
        }
        if (wanted == null || preloadedNext != null || preloading) return
        val (pos, dur, ready) = withContext(Dispatchers.Main) {
            Triple(p.currentPosition, p.duration, p.playbackState == Player.STATE_READY && p.mediaItemCount == 1)
        }
        if (!ready || dur <= 0 || dur - pos > 30_000L) return
        val song = next
        preloading = true
        try {
            val url = runCatching { resolveStreamUrl(song.url, ctx) }.getOrNull() ?: return
            withContext(Dispatchers.Main) {
                // Only if nothing changed while resolving.
                if (player !== p || p.mediaItemCount != 1 || state.queue.value.none { it.url == song.url }) return@withContext
                val mime = streamMimeType(url, sourceCache[song.url].orEmpty())
                p.addMediaItem(buildMediaItem(url, mime, song.url, song.title, song.singer, song.coverUri))
                preloadedNext = song.url
                Log.d(TAG, "queued next track ahead: ${song.title}")
            }
        } finally {
            preloading = false
        }
    }

    /** Begin blending the current track into the next queue item. */
    private fun triggerCrossfade(ctx: Context, configuredMs: Int) {
        if (isCrossfading) return
        val state = boundState ?: return
        val q = state.queue.value
        if (q.isEmpty()) return
        val cur = q.indexOfFirst { it.id == state.songId.value }
        if (cur < 0 || cur >= q.size - 1) return // last track ends normally
        val nextSong = q[cur + 1]
        isCrossfading = true
        endedWhileCrossfading = false
        scope.launch {
            try {
                val nextUrl = resolveStreamUrl(nextSong.url, ctx, forPlayback = true) ?: run {
                    isCrossfading = false
                    // The song ran out while the next one was looked for (its end was left to
                    // the blend): move on now, or the music just stopped.
                    if (endedWhileCrossfading) withContext(Dispatchers.Main) { onTrackEnded?.invoke() }
                    return@launch
                }
                // Effective duration: never longer than the real time left on the outgoing track.
                val remaining = withContext(Dispatchers.Main) {
                    val p = player ?: return@withContext configuredMs.toLong()
                    val d = p.duration; val ps = p.currentPosition
                    if (d > 0 && ps >= 0) (d - ps) else configuredMs.toLong()
                }
                val effectiveMs = minOf(configuredMs.toLong(), remaining).coerceAtLeast(1000L).toInt()
                val djMode = com.music.aalap.data.preferences.isCrossfadeDjMode(ctx)

                // Stash for finalizeCrossfade, which updates the UI when the new track
                // is the sole audio source (not at blend-start while the old track fades).
                pendingNextSong = nextSong
                pendingNextSongIdx = cur + 1
                withContext(Dispatchers.Main) {
                    val (sp, sf) = createPlayerWithFilter(ctx, handleAudioFocus = false)
                    secondaryPlayer = sp
                    secondaryPlayerFilter = sf
                    // Tagged as the next song itself (it carried the outgoing song's id, so an
                    // error after the blend recovered the wrong song, or nothing).
                    sp.setMediaItem(buildMediaItem(
                        nextUrl, streamMimeType(nextUrl, sourceCache[nextSong.url].orEmpty()),
                        query = nextSong.url, title = nextSong.title, artist = nextSong.singer, cover = nextSong.coverUri,
                    ))
                    sp.prepare()
                    sp.volume = 0f
                    sp.playWhenReady = true
                }
                performCrossfade(effectiveMs, djMode)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e(TAG, "crossfade failed", e)
                val ended = endedWhileCrossfading
                withContext(Dispatchers.Main) {
                    cancelCrossfade()
                    if (ended) onTrackEnded?.invoke()
                }
            }
        }
    }

    private suspend fun performCrossfade(effectiveMs: Int, djMode: Boolean) {
        val steps = 50
        val delayPerStep = (effectiveMs / steps).coerceAtLeast(20)
        if (djMode) {
            currentPlayerFilter?.apply {
                filterType = com.music.aalap.audio.BiquadFilter.FilterType.LOW_PASS
                cutoffFrequencyHz = CF_LPF_START_HZ; enabled = true
            }
            secondaryPlayerFilter?.apply {
                filterType = com.music.aalap.audio.BiquadFilter.FilterType.HIGH_PASS
                cutoffFrequencyHz = CF_HPF_START_HZ; enabled = true
            }
        }
        crossfadeJob?.cancel()
        val job = scope.launch {
            try {
                for (step in 0..steps) {
                    if (!isActive) break
                    val progress = step.toFloat() / steps
                    val angle = (progress * PI / 2).toFloat()
                    withContext(Dispatchers.Main) {
                        player?.volume = cos(angle)
                        secondaryPlayer?.volume = sin(angle)
                        if (djMode) {
                            val fp = sigmoid(progress)
                            currentPlayerFilter?.cutoffFrequencyHz = expInterpolate(CF_LPF_START_HZ, CF_LPF_END_HZ, fp)
                            secondaryPlayerFilter?.cutoffFrequencyHz = expInterpolate(CF_HPF_START_HZ, CF_HPF_END_HZ, fp)
                        }
                    }
                    kotlinx.coroutines.delay(delayPerStep.toLong())
                }
                finalizeCrossfade()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            }
        }
        crossfadeJob = job
        job.join()
    }

    private suspend fun finalizeCrossfade() {
        withContext(Dispatchers.Main) {
            val incoming = secondaryPlayer ?: run { isCrossfading = false; return@withContext }
            val old = player
            // Promote the incoming (secondary) player to primary.
            currentPlayerFilter?.enabled = false
            secondaryPlayerFilter?.enabled = false
            player = incoming
            currentPlayerFilter = secondaryPlayerFilter
            secondaryPlayer = null
            secondaryPlayerFilter = null
            incoming.volume = 1f
            // Already playing when it takes over, so its listener won't say so by itself.
            audible.value = incoming.isPlaying
            playerPlaying.value = incoming.isPlaying
            // The promoted player now owns audio focus / becoming-noisy handling.
            incoming.setAudioAttributes(buildAudioAttributes(), /* handleAudioFocus = */ true)
            incoming.setHandleAudioBecomingNoisy(true)
            // Error recovery and end-of-track detection follow the promoted player.
            incoming.addListener(midPlayErrorListener)
            // The session moves to the new player before the old one stops: the other way round,
            // the lock screen, notification and Bluetooth / car saw "stopped" for a moment.
            onPlayerSwapped?.invoke(incoming)
            runCatching { old?.stop(); old?.release() }
            isCrossfading = false
            // Now that the new track is the sole audio source, switch the in-app UI
            // (cover art, canvas, title) and update the playback identity for error recovery.
            pendingNextSong?.let { next ->
                currentRequest = next.url
                boundState?.updateSongState(
                    next.coverUri, next.title, next.singer, true,
                    next.id, pendingNextSongIdx, next.album,
                )
                pendingNextSong = null
            }
        }
        // Watch the newly-promoted track for its own end.
        startPositionWatch()
    }

    // ── Sleep timer ──
    // Pauses playback after a delay. A new call replaces any pending timer;
    // passing 0 (or calling cancelSleepTimer) clears it.
    @Volatile private var sleepJob: kotlinx.coroutines.Job? = null
    @Volatile var sleepTimerEndAt: Long = 0L
        private set

    /** Playback speed (pitch preserved). Mostly for podcasts; saved for new players too. */
    fun setSpeed(context: Context, speed: Float) {
        com.music.aalap.data.preferences.setPlaybackSpeedPref(context, speed)
        player?.setPlaybackSpeed(speed)
        secondaryPlayer?.setPlaybackSpeed(speed)
    }

    fun setSleepTimer(durationMillis: Long) {
        sleepJob?.cancel()
        if (durationMillis <= 0L) {
            sleepTimerEndAt = 0L
            return
        }
        sleepTimerEndAt = System.currentTimeMillis() + durationMillis
        sleepJob = scope.launch {
            kotlinx.coroutines.delay(durationMillis)
            withContext(Dispatchers.Main) { pause() }
            sleepTimerEndAt = 0L
        }
    }

    fun cancelSleepTimer() {
        sleepJob?.cancel()
        sleepJob = null
        sleepTimerEndAt = 0L
    }
}
