package com.music.aalap.core

import com.music.aalap.data.recommendation.engine.Candidate
import com.music.aalap.data.recommendation.engine.EngineHost
import com.music.aalap.data.recommendation.engine.RecoTrace
import com.music.aalap.data.recommendation.engine.Song
import com.music.aalap.data.recommendation.engine.Source
import com.music.aalap.data.recommendation.engine.sources.NextSongSource
import com.music.aalap.data.recommendation.engine.SourceResult

/**
 * YouTube Music's "Up next" radio for the song: what its listeners worldwide play after it. Android's
 * first and strongest source; the iPhone asked only Spotify and JioSaavn before, so its next songs
 * differed from Android's for the same song. Official recordings only, as on Android (a user's upload
 * is often a cut, a cover or a different take).
 */
internal object YouTubeMusicNextSource : NextSongSource {
    override val source = Source.YOUTUBE
    override suspend fun getNextSongs(seed: Song): SourceResult {
        val videoId = seed.info.ytId.ifBlank {
            YouTubeStream.videoIdFor(seed.title, seed.artists, seed.info.durationSec * 1000L).orEmpty()
        }
        if (videoId.isBlank()) return SourceResult(emptyList())
        RecoTrace.log("    YouTube Music: video $videoId → its Up next radio")
        val next = YouTubeStream.upNext(videoId)
            .filter { it.type != "MUSIC_VIDEO_TYPE_UGC" && it.type != "MUSIC_VIDEO_TYPE_PODCAST_EPISODE" }
            .map { Candidate(title = it.title, artists = it.artists, durationSec = it.seconds, cover = it.thumbnail, ytId = it.videoId) }
        return SourceResult(next, seedUpdate = seed.info.copy(ytId = videoId))
    }
}

/** What plays after a song on Spotify (its song radio), found by search when the song has no Spotify id yet. */
internal object SpotifyNextSource : NextSongSource {
    override val source = Source.SPOTIFY
    override suspend fun getNextSongs(seed: Song): SourceResult {
        val found = if (seed.info.spotifyId.isBlank()) AalapCore.findTrack(seed.info) else null
        val id = seed.info.spotifyId.ifBlank { found?.spotifyId.orEmpty() }
        if (id.isBlank()) return SourceResult(emptyList())
        RecoTrace.log("    Spotify: track $id → its song radio")
        return SourceResult(
            AalapCore.radioCandidates(id).filter { it.spotifyId != id },
            seedUpdate = found?.let { seed.info.copy(spotifyId = it.spotifyId, isrc = seed.info.isrc.ifBlank { it.isrc }) },
        )
    }
}

/** JioSaavn's song radio: strong for Indian and regional music, and it tells us each song's language. */
internal object JioSaavnNextSource : NextSongSource {
    override val source = Source.JIOSAAVN
    override suspend fun getNextSongs(seed: Song): SourceResult {
        val hit = if (seed.info.saavnId.isBlank()) SaavnResolver.findSong(seed.title, seed.artists, seed.info.durationSec) else null
        val id = seed.info.saavnId.ifBlank { hit?.saavnId.orEmpty() }
        if (id.isBlank()) return SourceResult(emptyList())
        RecoTrace.log("    JioSaavn: song $id → its station")
        return SourceResult(
            SaavnResolver.radio(id),
            seedUpdate = hit?.let { seed.info.copy(saavnId = it.saavnId, language = seed.info.language.ifBlank { it.language }) },
        )
    }
}

/**
 * The iPhone's answers for the shared queue engine: the same sources in the same order as Android
 * (YouTube Music, Spotify, JioSaavn; Last.fm is off on both without a key), plus your likes, the time
 * of day and how you're listening, which Android's picks also weigh.
 */
object AalapEngineHost : EngineHost {
    /**
     * How you're listening now ("bt", "wired", "speaker"): set by the app when the audio route changes
     * (iOS tells it; nothing is polled). Headphones and the car tend to want different songs.
     */
    var output: String? = null

    override fun sources(c: Any?): List<NextSongSource> = listOf(YouTubeMusicNextSource, SpotifyNextSource, JioSaavnNextSource)
    override suspend fun searchCandidate(c: Any?, query: String): Candidate? = AalapCore.searchCandidate(query)
    override suspend fun artistTop(c: Any?, artist: String): List<Candidate> = AalapCore.artistTopCandidates(artist)
    override fun isLiked(c: Any?, appId: Int): Boolean = appId in AalapLibrary.likedAppIds()
    override fun contextTokens(c: Any?): List<String> = com.music.aalap.data.recommendation.engine.ContextNow.tokens(c)
    override fun audioOutput(c: Any?): String? = output
}
