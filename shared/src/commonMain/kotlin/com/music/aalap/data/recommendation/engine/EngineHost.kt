package com.music.aalap.data.recommendation.engine

import com.music.aalap.data.entity.SongsModel
import com.music.aalap.data.recommendation.engine.sources.NextSongSource

/** One past play, as the platform's old history log stores it (for the one-time import). */
data class HostPlay(
    val title: String, val artists: String, val durationSec: Int, val album: String,
    val cover: String, val spotifyId: String, val at: Long,
)

/**
 * Everything the queue engine needs from the app around it (Android or iPhone): where next-song
 * suggestions come from, what is downloaded, which service lists to call. The engine's rules are
 * shared; each platform answers these with its own clients and storage. [c] is the platform handle.
 */
interface EngineHost {
    /** The services asked "what plays after this song" (YouTube Music, Spotify radio, JioSaavn…). */
    fun sources(c: Any?): List<NextSongSource>
    /** Offline mode: only downloads can play. */
    fun isOffline(): Boolean = false
    fun downloadedSongs(c: Any?): List<SongsModel> = emptyList()
    /** The songs of a mood station ([mood] is a mood name such as "PARTY"). */
    suspend fun moodMix(c: Any?, mood: String): List<SongsModel> = emptyList()
    /** The top search hit for [query] as a candidate. */
    suspend fun searchCandidate(c: Any?, query: String): Candidate? = null
    /** An artist's popular songs. */
    suspend fun artistTop(c: Any?, artist: String): List<Candidate> = emptyList()
    /** Where/when words for a play ("ctx:night ctx:bt ctx:weekend"). */
    fun contextTokens(c: Any?): List<String> = emptyList()
    fun isLiked(c: Any?, appId: Int): Boolean = false
    /** How a queued pick went (for "How well Aalap knows you"). */
    fun pickResult(c: Any?, skipped: Boolean, listenedMs: Long, liked: Boolean) {}
    /** How you are listening now: "bt", "wired" or "speaker" (null when unknown). */
    fun audioOutput(c: Any?): String? = null
    /** Asks the trainer (background, Wi-Fi) to learn songs in [language]. */
    fun requestLanguage(c: Any?, language: String) {}
    /** Background learning (charts, mood stations) through the platform's own client. */
    fun learnInBackground(c: Any?) {}
    /** Plays logged before the learning database existed. */
    fun oldHistory(c: Any?): List<HostPlay> = emptyList()
}

object Engine {
    /** Set by each platform at start-up. */
    var host: EngineHost = object : EngineHost { override fun sources(c: Any?) = emptyList<NextSongSource>() }
}
