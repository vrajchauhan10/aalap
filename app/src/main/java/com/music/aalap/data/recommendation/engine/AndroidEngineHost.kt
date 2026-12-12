package com.music.aalap.data.recommendation.engine

import android.content.Context
import com.music.aalap.data.entity.SongsModel
import com.music.aalap.data.recommendation.engine.sources.JioSaavnRadioSource
import com.music.aalap.data.recommendation.engine.sources.LastFmSource
import com.music.aalap.data.recommendation.engine.sources.NextSongSource
import com.music.aalap.data.recommendation.engine.sources.SpotifyRadioSource
import com.music.aalap.data.recommendation.engine.sources.YouTubeMusicSource

/** Android's answers for the shared queue engine: its clients (Spotify, YouTube Music, JioSaavn), downloads, likes. */
class AndroidEngineHost(private val app: Context) : EngineHost {
    private fun ctx(c: Any?) = (c as? Context)?.applicationContext ?: app

    override fun sources(c: Any?): List<NextSongSource> =
        listOf(YouTubeMusicSource, SpotifyRadioSource(ctx(c)), JioSaavnRadioSource, LastFmSource)

    override fun isOffline() = com.music.aalap.data.preferences.OfflineState.isOffline
    override fun downloadedSongs(c: Any?): List<SongsModel> =
        com.music.aalap.data.preferences.getDownloadedEntries(ctx(c)).map { it.first }

    override suspend fun moodMix(c: Any?, mood: String): List<SongsModel> =
        com.music.aalap.data.api.Discover.moodMix(ctx(c), com.music.aalap.data.api.Mood.valueOf(mood))

    override suspend fun searchCandidate(c: Any?, query: String) = com.music.aalap.data.api.Api(ctx(c)).searchCandidate(query)
    override suspend fun artistTop(c: Any?, artist: String) = com.music.aalap.data.api.Api(ctx(c)).artistTopCandidates(artist)

    override fun contextTokens(c: Any?) = ContextNow.tokens(c)
    override fun isLiked(c: Any?, appId: Int) = com.music.aalap.data.preferences.isSongLiked(ctx(c), appId.toString())
    override fun pickResult(c: Any?, skipped: Boolean, listenedMs: Long, liked: Boolean) =
        com.music.aalap.data.recommendation.PickScore.record(ctx(c), skipped, listenedMs, liked)

    override fun oldHistory(c: Any?): List<HostPlay> = com.music.aalap.data.preferences.getListeningHistory(ctx(c)).map { e ->
        HostPlay(e.title, e.singer, e.durationMs / 1000, e.album, e.image, e.spotifyTrackId, e.ts)
    }

    override fun audioOutput(c: Any?): String? = runCatching {
        val am = ctx(c).getSystemService(android.media.AudioManager::class.java) ?: return null
        val types = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
        when {
            types.any { it == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET } -> "bt"
            types.any { it == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET || it == android.media.AudioDeviceInfo.TYPE_USB_HEADSET } -> "wired"
            else -> "speaker"
        }
    }.getOrNull()

    override fun requestLanguage(c: Any?, language: String) = Trainer.requestLanguage(ctx(c), language)
    override fun learnInBackground(c: Any?) = VibeLearner.learnInBackground(ctx(c))
}
