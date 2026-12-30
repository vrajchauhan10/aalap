package com.music.aalap.ui.notification

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.music.aalap.MainActivity
import com.music.aalap.data.api.Api
import com.music.aalap.data.api.Response
import com.music.aalap.data.entity.SongsModel
import com.music.aalap.di.CurrentSongState
import com.music.aalap.di.SongPlayer
import com.music.aalap.di.SpotifyWebPlayer
import com.music.aalap.ui.repository.AppRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Hosts a [MediaSession] over the app's single ExoPlayer (owned by [SongPlayer]).
 * This is what surfaces the track in the system notification center / lock screen
 * and routes the notification's transport controls (play/pause/seek/next/prev)
 * back into playback. Next/previous are wired to the in-app queue because our
 * player only ever holds one resolved stream at a time (YouTube URLs are resolved
 * lazily per track), so we advance the queue ourselves rather than via a playlist.
 *
 * It is a [MediaLibraryService] (not just a session service) so Android Auto can
 * browse the library — Liked Songs, Downloads, playlists and albums — and start
 * playback from the car.
 */
@AndroidEntryPoint
class PlaybackService : MediaLibraryService() {

    @Inject lateinit var currentSongState: CurrentSongState
    @Inject lateinit var repository: AppRepository

    private var mediaSession: MediaLibrarySession? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // Android Auto browse cache: mediaId → track, and mediaId → the list it was
    // browsed from (so playing a track queues its whole playlist/album).
    private val trackById = com.music.aalap.di.CappedMap<String, SongsModel>()
    private val queueByTrackId = com.music.aalap.di.CappedMap<String, List<SongsModel>>(200)
    private var webPlayer: WebMediaPlayer? = null
    private var snapshotObserver: androidx.compose.runtime.snapshots.ObserverHandle? = null
    private var showingWeb = false

    override fun onCreate() {
        super.onCreate()
        SongPlayer.ensureCreated(this)
        // Let the player advance the in-app queue itself during a crossfade.
        SongPlayer.bindState(currentSongState)
        val base = SongPlayer.exoPlayer ?: return

        // Tapping the notification opens the app on the player (the song that's playing).
        val activityIntent = Intent(this, MainActivity::class.java).apply {
            action = com.music.aalap.di.VoicePlay.ACTION_OPEN_PLAYER
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val sessionActivity = PendingIntent.getActivity(
            this, 0, activityIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        // Clears the island notification of the 9.9.0 test builds (removed again: it showed the song twice in the shade).
        getSystemService(android.app.NotificationManager::class.java)?.apply {
            cancel(1002); deleteNotificationChannel("live_now_playing"); deleteNotificationChannel("live_now_playing_low"); deleteNotificationChannel("live_now_playing_v3")
        }

        webPlayer = WebMediaPlayer(mainLooper, currentSongState) { forward -> advance(forward) }

        mediaSession = MediaLibrarySession.Builder(this, wrap(base), LibraryCallback())
            .setSessionActivity(sessionActivity)
            .setCustomLayout(customLayout())
            .build()
        // vivo's Origin Island / music card only pick up media notifications that are "ongoing"
        // while playing, as Spotify's is; Media3's default one isn't, so the island skipped Aalap.
        setMediaNotificationProvider(OngoingWhilePlaying(androidx.media3.session.DefaultMediaNotificationProvider(this)))

        // Compose only delivers state-change notifications once a UI has started. When
        // playback is driven from the widget/notification with no screen open, nothing
        // would, and the snapshotFlows below never fired. Deliver them here too.
        val mainHandler = android.os.Handler(mainLooper)
        val applyPending = java.util.concurrent.atomic.AtomicBoolean(false)
        snapshotObserver = androidx.compose.runtime.snapshots.Snapshot.registerGlobalWriteObserver {
            if (applyPending.compareAndSet(false, true)) mainHandler.post {
                applyPending.set(false)
                androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            }
        }

        refreshNotificationButtons = { mediaSession?.setCustomLayout(customLayout()); refreshCarButtons() }
        // Debug builds: the session's old-style token, so the debug endpoint can send a
        // voice request the way Google Assistant does (MediaControllerCompat.playFromSearch).
        if (com.music.aalap.BuildConfig.DEBUG) debugCompatToken = mediaSession?.sessionCompatToken

        // Home-screen widgets mirror the current track, play state and like.
        serviceScope.launch {
            androidx.compose.runtime.snapshotFlow {
                listOf(
                    currentSongState.title.value, currentSongState.singer.value, currentSongState.coverUri.value,
                    currentSongState.playingState.value, currentSongState.likeState.value, currentSongState.songId.value,
                    // The two songs the up-next widget names (a reorder keeps the queue's size).
                    currentSongState.queue.value.let { q -> q.drop(q.indexOfFirst { it.id == currentSongState.songId.value } + 1).take(2).map { it.id } },
                )
            }.collect { pushWidgets() }
        }
        // While playing with the screen on, move the large widget's progress bar once a second:
        // only the bar and the times. It used to send the whole widget (cover picture and every
        // button) twice a second, for the small widgets too, which show no progress at all.
        // Paused or with the screen off it sleeps until that changes.
        serviceScope.launch {
            val playing = androidx.compose.runtime.snapshotFlow { currentSongState.playingState.value }
            playing.combine(screenOn()) { p, on -> p && on }.distinctUntilChanged().collectLatest { active ->
                if (!active) return@collectLatest
                var placed = false
                var placedAt = 0L
                while (true) {
                    // Whether the widget is on the home screen asks Android each time: every 10 s.
                    if (placedAt == 0L || android.os.SystemClock.elapsedRealtime() - placedAt > 10_000) {
                        val now = com.music.aalap.ui.widget.AalapWidgets.largePlaced(this@PlaybackService)
                        // Screen just came on, or the widget was just added: draw all of it once.
                        if (now && !placed) pushWidgets()
                        placed = now
                        placedAt = android.os.SystemClock.elapsedRealtime()
                    }
                    if (placed) com.music.aalap.ui.widget.AalapWidgets.tick(
                        this@PlaybackService, SongPlayer.getCurrentPosition(), SongPlayer.getDuration())
                    kotlinx.coroutines.delay(if (placed) 1_000 else 10_000)
                }
            }
        }

        // Keep the notification's Like / Shuffle buttons in step with the app, whichever
        // side (notification, player screen, mini player) changed them.
        serviceScope.launch {
            androidx.compose.runtime.snapshotFlow {
                Triple(currentSongState.songId.value, currentSongState.likeState.value, currentSongState.shuffle.value)
            }.collect { mediaSession?.setCustomLayout(customLayout()); refreshCarButtons() }
        }

        // When a crossfade promotes a new ExoPlayer instance, re-bind the session to it
        // (runs on the main thread; setPlayer is the supported way to swap a session's player).
        SongPlayer.onPlayerSwapped = { newPlayer ->
            if (!showingWeb) mediaSession?.player = wrap(newPlayer)
        }
        // The activity releases the ExoPlayer when it is destroyed (back press, theme
        // switch, low memory) while this service lives on. The next play builds a fresh
        // player; without re-binding, the session kept the released one, so audio played
        // but the notification / lock screen never appeared.
        SongPlayer.onPlayerCreated = { newPlayer ->
            android.os.Handler(mainLooper).post {
                if (!showingWeb && mediaSession != null) mediaSession?.player = wrap(newPlayer)
            }
        }

        // When stream resolution fails for a track, skip it automatically so the
        // queue keeps moving instead of going silent (issues 2 + 3).
        SongPlayer.onStreamFailed = { _ ->
            advance(forward = true)
        }
        SongPlayer.onTrackEnded = { onTrackEnded() }
        SongPlayer.onPreloadedTrackStarted = { query -> onPreloadedTrackStarted(query) }

        // As the hidden web player streams, keep the notification in sync and swap
        // the session between the web player (during web playback) and the ExoPlayer.
        SpotifyWebPlayer.onStateChanged = {
            syncSessionPlayer()
            if (showingWeb) {
                webPlayer?.refresh()
                // Reflect the web player's real play/pause state into the in-app UI
                // so the on-screen icon matches after the notification's pause.
                currentSongState.updatePlayingState(SpotifyWebPlayer.isPlaying)
            }
        }
    }

    // ── Notification extra buttons (beside previous / play / next) ──

    private val cmdLike = SessionCommand(ACTION_LIKE, android.os.Bundle.EMPTY)
    private val cmdShuffle = SessionCommand(ACTION_SHUFFLE, android.os.Bundle.EMPTY)
    private val cmdLess = SessionCommand(ACTION_LESS, android.os.Bundle.EMPTY)
    private val cmdMix = SessionCommand(ACTION_PLAY_MIX, android.os.Bundle.EMPTY)

    /** A widget's mix button: Aaj ka Aalap, Drive mix or Liked Songs starts playing at once. */
    private fun playMix(mix: String?) = serviceScope.launch {
        val app = applicationContext
        val (songs, name) = when (mix) {
            "today" -> com.music.aalap.data.recommendation.HomeMixes.todayCached()
                .ifEmpty { runCatching { com.music.aalap.data.recommendation.HomeMixes.todayPlaylist(app) }.getOrDefault(emptyList()) }
                .map { it.song }.let { l -> withContext(Dispatchers.IO) { com.music.aalap.data.recommendation.engine.Feedback.keep(app, l) } } to "Aaj ka Aalap"
            "drive" -> runCatching { com.music.aalap.data.api.Discover.moodMix(app, com.music.aalap.data.api.Mood.ROAD_TRIP) }.getOrDefault(emptyList()) to "Drive mix"
            "liked" -> lastSuccess(repository.provideLikedSongs()).orEmpty().shuffled() to "Liked Songs"
            else -> return@launch
        }
        if (songs.isEmpty()) return@launch
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            com.music.aalap.di.SmartPlay.playAll(app, currentSongState, songs, name)
        }
    }
    private val cmdMore = SessionCommand(ACTION_MORE, android.os.Bundle.EMPTY)

    /**
     * The car's now-playing buttons: Less like this, Like, and More like this (radio from
     * this song). Only the car gets these; the phone notification keeps Like and Shuffle.
     */
    private fun carLayout(): ImmutableList<CommandButton> {
        val liked = currentTrackLiked()
        return ImmutableList.of(
            CommandButton.Builder().setDisplayName("Less like this")
                .setIconResId(com.music.aalap.R.drawable.ic_thumb_down).setSessionCommand(cmdLess).build(),
            CommandButton.Builder().setDisplayName(if (liked) "Remove from Liked Songs" else "Add to Liked Songs")
                .setIconResId(if (liked) com.music.aalap.R.drawable.ic_notif_heart_filled else com.music.aalap.R.drawable.ic_notif_heart)
                .setSessionCommand(cmdLike).build(),
            CommandButton.Builder().setDisplayName("More like this")
                .setIconResId(com.music.aalap.R.drawable.ic_thumb_up).setSessionCommand(cmdMore).build(),
        )
    }

    private fun refreshCarButtons() {
        val s = mediaSession ?: return
        s.connectedControllers.filter { it.packageName == CAR }.forEach { s.setCustomLayout(it, carLayout()) }
    }

    /** Less / more like the song playing now (same as the player's menu). */
    private fun carFeedback(kind: com.music.aalap.data.recommendation.engine.Feedback.Kind) {
        val song = currentSongState.queue.value.firstOrNull { it.id == currentSongState.songId.value } ?: return
        com.music.aalap.di.SmartPlay.feedback(this, currentSongState, song, kind)
    }

    private fun currentTrackLiked(): Boolean =
        com.music.aalap.data.preferences.isSongLiked(this, currentSongState.songId.value.toString())

    private fun customLayout(): ImmutableList<CommandButton> {
        if (!com.music.aalap.data.preferences.isNotificationExtraButtons(this)) return ImmutableList.of()
        val liked = currentTrackLiked()
        val shuffled = currentSongState.shuffle.value
        return ImmutableList.of(
            CommandButton.Builder()
                .setDisplayName(if (liked) "Remove from Liked Songs" else "Add to Liked Songs")
                .setIconResId(if (liked) com.music.aalap.R.drawable.ic_notif_heart_filled else com.music.aalap.R.drawable.ic_notif_heart)
                .setSessionCommand(cmdLike)
                .build(),
            CommandButton.Builder()
                .setDisplayName(if (shuffled) "Shuffle off" else "Shuffle on")
                .setIconResId(if (shuffled) com.music.aalap.R.drawable.ic_notif_shuffle_on else com.music.aalap.R.drawable.ic_notif_shuffle)
                .setSessionCommand(cmdShuffle)
                .build(),
        )
    }

    /** Whether the screen is on, now and whenever it changes (Android tells us; nothing polls). */
    private fun screenOn() = kotlinx.coroutines.flow.callbackFlow {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: android.content.Intent) {
                trySend(i.action == android.content.Intent.ACTION_SCREEN_ON)
            }
        }
        registerReceiver(receiver, android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_ON).apply {
            addAction(android.content.Intent.ACTION_SCREEN_OFF)
        })
        trySend((getSystemService(POWER_SERVICE) as android.os.PowerManager).isInteractive)
        awaitClose { runCatching { unregisterReceiver(receiver) } }
    }

    private fun pushWidgets() {
        val dur = SongPlayer.getDuration()
        com.music.aalap.ui.widget.AalapWidgets.update(
            this,
            com.music.aalap.ui.widget.WidgetState(
                title = currentSongState.title.value,
                artist = currentSongState.singer.value,
                coverUri = currentSongState.coverUri.value,
                playing = currentSongState.playingState.value,
                liked = currentTrackLiked(),
                progress = if (dur > 0) (SongPlayer.getCurrentPosition().toFloat() / dur).coerceIn(0f, 1f) else 0f,
                positionMs = SongPlayer.getCurrentPosition().coerceAtLeast(0L),
                durationMs = dur.coerceAtLeast(0L),
                upNext = currentSongState.queue.value.let { q ->
                    val i = q.indexOfFirst { it.id == currentSongState.songId.value }
                    q.drop(i + 1).take(2).map { "${it.title} · ${it.singer.substringBefore(",").trim()}" }
                },
            ),
        )
    }

    /**
     * Play pressed with nothing loaded and the app UI never opened (widget, headset,
     * notification after a restart): bring back the last session's track so play works.
     */
    private fun resumeLastSessionIfIdle() {
        if (currentSongState.title.value.isNotBlank()) return
        val (song, positionMs) = com.music.aalap.data.preferences.loadLastPlayback(this) ?: return
        if (currentSongState.queue.value.isEmpty()) currentSongState.updateQueue(listOf(song))
        currentSongState.updateSongState(song.coverUri, song.title, song.singer, false, song.id, 0, song.album)
        SongPlayer.setRestorePoint(song.url, positionMs)
    }

    /** Like/unlike the current track locally and on the Spotify account. */
    private fun toggleLike() {
        val id = currentSongState.songId.value.toString()
        val track = currentSongState.queue.value.firstOrNull { it.id == currentSongState.songId.value }
        val nowLiked = !currentTrackLiked()
        if (nowLiked) com.music.aalap.data.preferences.addLikedSongId(this, id)
        else com.music.aalap.data.preferences.removeLikedSongId(this, id)
        com.music.aalap.data.api.SpotifySync.setTrackSaved(this, track?.spotifyTrackId.orEmpty(), nowLiked)
        // Flip the shared like flag so open screens re-read the liked state.
        currentSongState.updateLikeState(!currentSongState.likeState.value)
    }

    /** Point the media session at whichever engine is currently producing audio. */
    private fun syncSessionPlayer() {
        val wantWeb = SongPlayer.webPlaybackActive()
        if (wantWeb == showingWeb) return
        showingWeb = wantWeb
        val session = mediaSession ?: return
        session.player = if (wantWeb) {
            webPlayer ?: return
        } else {
            wrap(SongPlayer.exoPlayer ?: return)
        }
    }

    /** Wrap an ExoPlayer so the media session routes next/previous to our in-app queue
     *  (the player only ever holds one resolved stream at a time). */
    private fun wrap(base: Player): ForwardingPlayer = object : ForwardingPlayer(base) {
        // A voice or car request is played by Aalap's own engine; the session then hands
        // the player an empty list, which must not stop the song that just started.
        override fun setMediaItems(mediaItems: MutableList<MediaItem>) { if (mediaItems.isNotEmpty()) super.setMediaItems(mediaItems) }
        override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) { if (mediaItems.isNotEmpty()) super.setMediaItems(mediaItems, resetPosition) }
        override fun setMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long) { if (mediaItems.isNotEmpty()) super.setMediaItems(mediaItems, startIndex, startPositionMs) }

        override fun getAvailableCommands(): Player.Commands =
            super.getAvailableCommands().buildUpon()
                .add(COMMAND_SEEK_TO_NEXT)
                .add(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                .add(COMMAND_SEEK_TO_PREVIOUS)
                .add(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                .add(COMMAND_SEEK_FORWARD)
                .add(COMMAND_SEEK_BACK)
                .build()

        override fun isCommandAvailable(command: Int): Boolean = when (command) {
            COMMAND_SEEK_TO_NEXT, COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            COMMAND_SEEK_TO_PREVIOUS, COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            COMMAND_SEEK_FORWARD, COMMAND_SEEK_BACK -> true
            else -> super.isCommandAvailable(command)
        }

        // ForwardingPlayer hands listeners the base player's commands, so on every
        // track change the session dropped the next we add above: the notification
        // kept "previous" (ExoPlayer has it) but lost "next" (#89).
        private val wrappedListeners = HashMap<Player.Listener, Player.Listener>()
        private val self = this

        override fun addListener(listener: Player.Listener) {
            // A Proxy, not Kotlin `by` delegation: Player.Listener's methods are all Java
            // defaults, which `by` does not forward, so the session saw no events at all.
            val wrapped = java.lang.reflect.Proxy.newProxyInstance(
                Player.Listener::class.java.classLoader,
                arrayOf(Player.Listener::class.java),
            ) { proxy, method, args ->
                when (method.name) {
                    "onAvailableCommandsChanged" -> listener.onAvailableCommandsChanged(self.availableCommands)
                    "equals" -> proxy === args?.get(0)
                    "hashCode" -> System.identityHashCode(proxy)
                    "toString" -> "CommandsFixingListener($listener)"
                    else -> method.invoke(listener, *(args ?: emptyArray()))
                }
            } as Player.Listener
            wrappedListeners[listener] = wrapped
            super.addListener(wrapped)
        }

        override fun removeListener(listener: Player.Listener) {
            super.removeListener(wrappedListeners.remove(listener) ?: listener)
        }

        // Nothing loaded yet (fresh start): resume the restored session track instead
        // of a no-op. Covers the widget, the notification and headset buttons.
        override fun play() {
            if (mediaItemCount == 0) {
                resumeLastSessionIfIdle()
                startWithNetwork { SongPlayer.play() }
            } else {
                super.play()
            }
        }

        override fun hasNextMediaItem() = true
        override fun hasPreviousMediaItem() = true
        override fun seekToNext() = startWithNetwork { advance(forward = true) }
        override fun seekToNextMediaItem() = startWithNetwork { advance(forward = true) }
        override fun seekToPrevious() = startWithNetwork { advance(forward = false) }
        override fun seekToPreviousMediaItem() = startWithNetwork { advance(forward = false) }
    }

    /**
     * Pressed play / next / previous on the widget, notification or a headset while Aalap
     * is in the background: the phone blocks background apps from the internet (battery
     * saver, background limits), so the song couldn't be found and Aalap thought it was
     * offline. Like any music app, Aalap first becomes a "playing music" foreground
     * service (allowed right after you press a button), which lifts the block; then it
     * re-reads the connection and starts the song.
     */
    private fun startWithNetwork(start: () -> Unit) {
        val needed = !com.music.aalap.MyApplication.isInForeground && SongPlayer.exoPlayer?.isPlaying != true
        if (needed) StartupService.start(this)
        if (!needed) { start(); return }
        android.os.Handler(mainLooper).postDelayed({
            com.music.aalap.data.preferences.OfflineState.recheck(force = true)
            start()
        }, 700)
    }

    /** Songs added after the queue ran out: "Playing from" shows their own album, not the old playlist. */
    private val recommendedIds = com.music.aalap.di.cappedSet<Int>(1000)

    private fun playingFrom(song: SongsModel): String =
        if (song.id in recommendedIds) song.album else currentSongState.album.value

    private fun playIndex(index: Int) {
        val song = currentSongState.queue.value.getOrNull(index) ?: return
        currentSongState.updateSongState(
            song.coverUri, song.title, song.singer, true,
            song.id, index, playingFrom(song)
        )
        SongPlayer.playSong(song.url, applicationContext)
    }

    /** Advance the in-app queue one step in the given direction and start it. */
    private fun advance(forward: Boolean) {
        // Back from the notification, headphones, widget or car: the same rule as the player.
        if (!forward) { currentSongState.previous(applicationContext); return }
        val queue = currentSongState.queue.value
        if (queue.isEmpty()) return
        val curId = currentSongState.songId.value
        val cur = queue.indexOfFirst { it.id == curId }
            .let { if (it >= 0) it else currentSongState.songIndex.value }
            .coerceIn(0, queue.size - 1)
        // Next on the last song (from the notification, headphones, the car): like the app's
        // own Next, it loops only when the loop button says so; otherwise it carries on into
        // recommendations instead of jumping back to the first song.
        if (forward && cur >= queue.size - 1 && !currentSongState.loopsQueue) { continueIntoRecommendations(); return }
        val nextIdx = if (forward) {
            if (cur < queue.size - 1) cur + 1 else 0
        } else {
            if (cur > 0) cur - 1 else queue.size - 1
        }
        val song = queue[nextIdx]
        currentSongState.updateSongState(
            song.coverUri, song.title, song.singer, true,
            song.id, nextIdx, playingFrom(song)
        )
        SongPlayer.playSong(song.url, applicationContext)
    }

    /**
     * A track played to its end (screen on or off): repeat it, play the next queue
     * item, or at the end of the queue continue into Spotify radio. With no radio,
     * stop instead of wrapping around, which replayed the same song on a single.
     */
    private fun onTrackEnded() {
        val queue = currentSongState.queue.value
        val cur = queue.indexOfFirst { it.id == currentSongState.songId.value }
        // The loop button decides first: this song again, the next one, or the queue from the top.
        when (val next = currentSongState.nextAfterEnd()) {
            null -> {}
            cur -> { SongPlayer.seekTo(0); SongPlayer.play(); return }
            else -> { playIndex(next); return }
        }
        continueIntoRecommendations()
    }

    /** At the end of the queue: append what's recommended after it and play the first of those. */
    private fun continueIntoRecommendations() {
        val queue = currentSongState.queue.value
        // Awake and "playing music" while the recommendations come in (see onUpdateNotification).
        SongPlayer.chaining = true
        serviceScope.launch {
            val seed = queue.lastOrNull()
            val known = queue.mapTo(HashSet()) { it.id }
            // The first chained song is enough to keep playing; the rest append as they're picked.
            var advanced = false
            withContext(Dispatchers.IO) {
                runCatching {
                    if (seed != null) repository.provideRecommendations(seed, known).collect { next ->
                        val current = currentSongState.queue.value
                        if (current.none { it.id == next.id }) { recommendedIds += next.id; currentSongState.updateQueue(current + next) }
                        if (!advanced) {
                            advanced = true
                            withContext(Dispatchers.Main) { advance(forward = true) }
                        }
                    }
                }
            }
            SongPlayer.chaining = false
            if (!advanced) currentSongState.updatePlayingState(false)
        }
    }

    /** The player moved on to the queued-ahead track by itself: show it as current. */
    private fun onPreloadedTrackStarted(query: String) {
        val queue = currentSongState.queue.value
        val idx = queue.indexOfFirst { it.url == query }
        if (idx < 0) {
            // Removed from the queue after it was queued ahead: play the real next one.
            advance(forward = true)
            return
        }
        val song = queue[idx]
        currentSongState.updateSongState(
            song.coverUri, song.title, song.singer, true, song.id, idx, song.album,
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = mediaSession

    // ── Android Auto browse tree ──────────────────────────────────────────

    companion object {
        /** Car and assistant apps that browse a music app's library. */
        val TRUSTED_BROWSERS = setOf(
            "com.google.android.projection.gearhead",  // Android Auto
            "com.google.android.googlequicksearchbox",  // Google Assistant
            "com.google.android.apps.bard",             // Gemini
            "com.google.android.carassistant",
            "com.google.android.wearable.app",
            "com.samsung.android.bixby.agent",
        )

        /** Re-sends the notification's extra buttons (after the setting changes). */
        @Volatile var refreshNotificationButtons: (() -> Unit)? = null
        @Volatile var debugCompatToken: android.support.v4.media.session.MediaSessionCompat.Token? = null
        const val ROOT = "root"
        const val NODE_RECENT = "recent"
        const val NODE_LIKED = "liked"
        const val NODE_DOWNLOADS = "downloads"
        const val NODE_PLAYLISTS = "playlists"
        const val NODE_ALBUMS = "albums"
        // Android Auto shows the root's first four folders as tabs.
        const val NODE_FOR_YOU = "foryou"
        const val NODE_LIBRARY = "library"
        const val NODE_MOODS = "moods"
        const val NODE_RADIO = "radio"
        const val ACTION_LESS = "com.music.aalap.LESS"
        const val ACTION_PLAY_MIX = "com.music.aalap.PLAY_MIX"
        const val ACTION_MORE = "com.music.aalap.MORE"
        const val CAR = "com.google.android.projection.gearhead"
        const val ACTION_LIKE = "com.music.aalap.LIKE"
        const val ACTION_SHUFFLE = "com.music.aalap.SHUFFLE"
    }

    private inner class LibraryCallback : MediaLibrarySession.Callback {

        /**
         * Who may browse your library (Liked Songs, playlists, mixes) and like songs: Aalap,
         * Android itself (notification, lock screen, Bluetooth: "trusted" controllers), and
         * the car and assistant apps. Any other app can still play / pause / skip, as with
         * any music app, but can't read your library.
         */
        private fun trusted(c: MediaSession.ControllerInfo) =
            c.packageName == packageName || c.isTrusted || c.packageName in TRUSTED_BROWSERS

        // Allow controllers (the system notification) to send our Like / Shuffle commands.
        override fun onPostConnect(session: MediaSession, controller: MediaSession.ControllerInfo) {
            if (controller.packageName == CAR) session.setCustomLayout(controller, carLayout())
        }

        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val base = super.onConnect(session, controller)
            if (!trusted(controller)) return MediaSession.ConnectionResult.accept(
                androidx.media3.session.SessionCommands.Builder().build(), base.availablePlayerCommands,
            )
            val commands = base.availableSessionCommands.buildUpon()
                .add(cmdLike)
                .add(cmdShuffle)
                .add(cmdLess)
                .add(cmdMore)
                .add(cmdMix)
                .build()
            return MediaSession.ConnectionResult.accept(commands, base.availablePlayerCommands)
        }

        /**
         * Play pressed (headset, lock screen, Bluetooth) with nothing loaded. Aalap's songs are found
         * when they play, so there are no ready items to hand back: bring back the last session
         * here and let it start through Aalap's own engine. The failed future tells Media3 not to
         * load items of its own; it then presses play on the player, which is a no-op while the
         * song is being found (SongPlayer.play).
         */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            android.os.Handler(mainLooper).post {
                resumeLastSessionIfIdle()
                startWithNetwork { SongPlayer.play() }
            }
            return Futures.immediateFailedFuture(IllegalStateException("Aalap resumes through its own player"))
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: android.os.Bundle,
        ): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                ACTION_LIKE -> toggleLike()
                ACTION_SHUFFLE -> currentSongState.updateShuffleState(!currentSongState.shuffle.value)
                ACTION_LESS -> carFeedback(com.music.aalap.data.recommendation.engine.Feedback.Kind.LESS)
                ACTION_MORE -> carFeedback(com.music.aalap.data.recommendation.engine.Feedback.Kind.MORE)
                ACTION_PLAY_MIX -> playMix(args.getString(com.music.aalap.ui.widget.AalapWidgets.EXTRA_MIX))
            }
            session.setCustomLayout(customLayout())
            refreshCarButtons()
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            if (!trusted(browser)) Futures.immediateFuture(LibraryResult.ofError(LibraryResult.RESULT_ERROR_PERMISSION_DENIED))
            // Android's "resume" controls (after Aalap was closed or the phone restarted) ask
            // for the recent song only; play there comes back through onPlaybackResumption.
            else if (params?.isRecent == true) Futures.immediateFuture(LibraryResult.ofItem(folder(NODE_RECENT, "Recent"), params))
            else Futures.immediateFuture(LibraryResult.ofItem(folder(ROOT, "Aalap", grid = true), params))

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = future {
            if (!trusted(browser)) LibraryResult.ofError(LibraryResult.RESULT_ERROR_PERMISSION_DENIED)
            else LibraryResult.ofItemList(ImmutableList.copyOf(childrenOf(parentId)), params)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(
            trackById[mediaId]?.takeIf { trusted(browser) }?.let { LibraryResult.ofItem(playable(it), null) }
                ?: LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE),
        )

        /**
         * "Hey Google, play Kesariya on Aalap" with the screen off or in the car arrives as
         * a media item carrying the spoken words (search query). Aalap plays it itself.
         */
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            val voice = mediaItems.firstOrNull { it.requestMetadata.searchQuery != null || (it.mediaId.isEmpty() && trackById[it.mediaId] == null) }
            if (voice != null) {
                val req = com.music.aalap.di.VoicePlay.fromExtras(voice.requestMetadata.searchQuery.orEmpty(), voice.requestMetadata.extras)
                startWithNetwork { com.music.aalap.di.VoicePlay.handle(this@PlaybackService, currentSongState, req, fromApp = false) }
                return Futures.immediateFuture(mutableListOf())
            }
            return super.onAddMediaItems(mediaSession, controller, mediaItems)
        }

        // A browsed track was tapped in the car: queue the list it came from and
        // play through our own engine (streams are resolved lazily per track, so
        // we never hand the session a playlist of URIs).
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val requested = mediaItems.getOrNull(startIndex) ?: mediaItems.firstOrNull()
            if (requested != null && requested.requestMetadata.searchQuery != null) {
                val req = com.music.aalap.di.VoicePlay.fromExtras(requested.requestMetadata.searchQuery.orEmpty(), requested.requestMetadata.extras)
                startWithNetwork { com.music.aalap.di.VoicePlay.handle(this@PlaybackService, currentSongState, req, fromApp = false) }
                return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(emptyList(), C.INDEX_UNSET, C.TIME_UNSET))
            }
            val song = requested?.let { trackById[it.mediaId] }
            if (song != null) {
                val queue = queueByTrackId[requested.mediaId] ?: listOf(song)
                currentSongState.updateQueue(queue)
                val idx = queue.indexOfFirst { it.id == song.id }.coerceAtLeast(0)
                currentSongState.updateSongState(
                    song.coverUri, song.title, song.singer, true,
                    song.id, idx, song.album,
                )
                SongPlayer.playSong(song.url, applicationContext)
            }
            return Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(emptyList(), C.INDEX_UNSET, C.TIME_UNSET),
            )
        }
    }

    private suspend fun childrenOf(parentId: String): List<MediaItem> = when {
        parentId == NODE_RECENT ->
            com.music.aalap.data.preferences.loadLastPlayback(applicationContext)?.first
                ?.let { registerTracks(NODE_RECENT, listOf(it)) }.orEmpty()
        // Four tabs in the car. Mix folders open as a grid of covers; songs as a list.
        parentId == ROOT -> listOf(
            folder(NODE_FOR_YOU, "For you", grid = true),
            folder(NODE_LIBRARY, "Library", grid = true),
            folder(NODE_MOODS, "Moods", grid = true),
            folder(NODE_RADIO, "Radio", grid = true),
        )
        parentId == NODE_FOR_YOU -> listOfNotNull(
            com.music.aalap.data.preferences.loadLastPlayback(applicationContext)?.first?.let {
                folder("mix/continue", "Continue", it.coverUri, "Pick up where you left off")
            },
            folder("mix/today", "Aaj ka Aalap", com.music.aalap.data.recommendation.HomeMixes.todayCached().firstOrNull()?.song?.coverUri.orEmpty(), "Today's 30"),
            folder("mix/drive", "Drive mix", "", "Upbeat songs for the road"),
            folder("mix/quick", "Quick picks", "", "Picked for you"),
            folder("mix/top", "Top 50 India", "", "Most played today"),
        )
        parentId == NODE_LIBRARY -> listOf(
            folder(NODE_LIKED, "Liked Songs"),
            folder(NODE_DOWNLOADS, "Downloads", subtitle = "Plays without internet"),
            folder(NODE_PLAYLISTS, "Playlists"),
            folder(NODE_ALBUMS, "Albums"),
        )
        parentId == NODE_MOODS -> com.music.aalap.data.api.Mood.entries.map { folder("mood/${it.name}", it.label, subtitle = it.blurb) }
        parentId == NODE_RADIO -> com.music.aalap.data.api.Discover.topArtists(applicationContext, 10)
            .map { folder("radio/${android.net.Uri.encode(it)}", "$it radio", subtitle = "Their best, then music like them") }
        parentId == "mix/continue" -> {
            val last = com.music.aalap.data.preferences.loadLastPlayback(applicationContext)?.first
            registerTracks(parentId, listOfNotNull(last) + currentSongState.queue.value.filter { it.id != last?.id }.take(30))
        }
        parentId == "mix/today" -> registerTracks(parentId,
            (com.music.aalap.data.recommendation.HomeMixes.todayCached().ifEmpty { runCatching { com.music.aalap.data.recommendation.HomeMixes.todayPlaylist(applicationContext) }.getOrDefault(emptyList()) }).map { it.song })
        parentId == "mix/drive" -> registerTracks(parentId,
            runCatching { com.music.aalap.data.api.Discover.moodMix(applicationContext, com.music.aalap.data.api.Mood.ROAD_TRIP) }.getOrDefault(emptyList()))
        parentId == "mix/quick" -> registerTracks(parentId, runCatching { com.music.aalap.data.recommendation.HomeMixes.quickPicks(applicationContext) }.getOrDefault(emptyList()))
        parentId == "mix/top" -> registerTracks(parentId, runCatching { com.music.aalap.data.recommendation.HomeMixes.trendingSongs(applicationContext) }.getOrDefault(emptyList()).take(50))
        parentId.startsWith("mood/") -> {
            val mood = runCatching { com.music.aalap.data.api.Mood.valueOf(parentId.removePrefix("mood/")) }.getOrNull()
            registerTracks(parentId, mood?.let { runCatching { com.music.aalap.data.api.Discover.moodMix(applicationContext, it) }.getOrNull() }.orEmpty())
        }
        parentId.startsWith("radio/") -> {
            val name = android.net.Uri.decode(parentId.removePrefix("radio/"))
            registerTracks(parentId, runCatching { com.music.aalap.data.recommendation.HomeMixes.artistRadio(applicationContext, com.music.aalap.data.entity.ArtistsModel(name, "")) }.getOrDefault(emptyList()))
        }
        parentId == NODE_LIKED ->
            registerTracks(NODE_LIKED, lastSuccess(repository.provideLikedSongs()).orEmpty())
        parentId == NODE_DOWNLOADS ->
            registerTracks(
                NODE_DOWNLOADS,
                com.music.aalap.data.preferences.getDownloadedSongs(applicationContext),
            )
        parentId == NODE_PLAYLISTS ->
            libraryEntries().filter {
                it.isPlaylist && it.spotifyId != Api.LIKED_SONGS_ID && it.spotifyId != Api.DOWNLOADS_ID
            }.map { folder("playlist/${it.spotifyId}", it.name, it.coverUri) }
        parentId == NODE_ALBUMS ->
            libraryEntries().filter { !it.isPlaylist }.map {
                folder(
                    "album/${android.net.Uri.encode(it.name)}/${android.net.Uri.encode(it.artists)}",
                    it.name,
                    it.coverUri,
                )
            }
        parentId.startsWith("playlist/") -> {
            val songs = lastSuccess(repository.providePlaylistSongs(parentId.removePrefix("playlist/")))
            registerTracks(parentId, songs.orEmpty())
        }
        parentId.startsWith("album/") -> {
            val parts = parentId.removePrefix("album/").split('/')
            val name = android.net.Uri.decode(parts.getOrElse(0) { "" })
            val artist = android.net.Uri.decode(parts.getOrElse(1) { "" })
            registerTracks(parentId, lastSuccess(repository.provideAlbumSongs(name, artist)).orEmpty())
        }
        else -> emptyList()
    }

    private suspend fun libraryEntries() =
        lastSuccess(repository.provideLibrary()).orEmpty()

    /** Runs a paged/cached response flow to completion and keeps the final data. */
    private suspend fun <T> lastSuccess(flow: Flow<Response<T>>): T? =
        runCatching { flow.toList() }.getOrNull()
            ?.filterIsInstance<Response.Success<T>>()
            ?.lastOrNull()?.data

    private fun registerTracks(parentId: String, songs: List<SongsModel>): List<MediaItem> {
        songs.forEach { song ->
            trackById["song/${song.id}"] = song
            queueByTrackId["song/${song.id}"] = songs
        }
        return songs.map { playable(it) }
    }

    private fun folder(id: String, title: String, coverUri: String = "", subtitle: String = "", grid: Boolean = false): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .apply { if (subtitle.isNotBlank()) setSubtitle(subtitle) }
                    // Car layout hints: folders inside this one as a grid of covers, songs as a list.
                    .setExtras(android.os.Bundle().apply {
                        putInt("android.media.browse.CONTENT_STYLE_BROWSABLE_HINT", if (grid) 2 else 1)
                        putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", 1)
                    })
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .apply { if (coverUri.isNotBlank()) setArtworkUri(android.net.Uri.parse(coverUri)) }
                    .build(),
            )
            .build()

    private fun playable(song: SongsModel): MediaItem =
        MediaItem.Builder()
            .setMediaId("song/${song.id}")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(song.title)
                    .setArtist(song.singer)
                    .setAlbumTitle(song.album)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .apply { if (song.coverUri.isNotBlank()) setArtworkUri(android.net.Uri.parse(song.coverUri)) }
                    .build(),
            )
            .build()

    private fun <T> future(block: suspend () -> T): ListenableFuture<T> {
        val f = SettableFuture.create<T>()
        serviceScope.launch {
            try {
                f.set(block())
            } catch (e: Exception) {
                f.setException(e)
            }
        }
        return f
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiped out of Recents: the music plays on (as in any music app); only a paused,
        // idle player lets the service go.
        if (!SongPlayer.isPlaying() && !SongPlayer.isBetweenSongs()) stopSelf()
    }

    /**
     * Stays a foreground service ("playing music") between songs too: while the next song is
     * being found the player is idle for a few seconds, and Media3 then dropped the foreground,
     * so with the screen off Android cut the network or closed Aalap (LOW_MEMORY at "service"
     * importance), and the music stopped after a few songs.
     */
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        super.onUpdateNotification(session, startInForegroundRequired || SongPlayer.isBetweenSongs())
    }

    override fun onDestroy() {
        serviceScope.cancel()
        snapshotObserver?.dispose()
        refreshNotificationButtons = null
        SongPlayer.onPlayerSwapped = null
        SongPlayer.onPlayerCreated = null
        SongPlayer.onStreamFailed = null
        SongPlayer.onTrackEnded = null
        SongPlayer.onPreloadedTrackStarted = null
        SpotifyWebPlayer.onStateChanged = null
        webPlayer?.release()
        webPlayer = null
        mediaSession?.release()
        mediaSession = null
        super.onDestroy()
    }
}

/** The normal Media3 notification, marked "ongoing" while a song is playing (not when paused, so it can still be swiped away). */
private class OngoingWhilePlaying(private val base: androidx.media3.session.MediaNotification.Provider) :
    androidx.media3.session.MediaNotification.Provider by base {
    override fun createNotification(
        mediaSession: MediaSession,
        customLayout: com.google.common.collect.ImmutableList<androidx.media3.session.CommandButton>,
        actionFactory: androidx.media3.session.MediaNotification.ActionFactory,
        onNotificationChangedCallback: androidx.media3.session.MediaNotification.Provider.Callback,
    ): androidx.media3.session.MediaNotification {
        val n = base.createNotification(mediaSession, customLayout, actionFactory, onNotificationChangedCallback)
        if (mediaSession.player.isPlaying) n.notification.flags = n.notification.flags or android.app.Notification.FLAG_ONGOING_EVENT
        return n
    }
}
