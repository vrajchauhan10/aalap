package com.music.aalap.core

import com.music.aalap.data.recommendation.engine.Candidate
import com.music.aalap.data.recommendation.engine.EngineHost
import com.music.aalap.data.recommendation.engine.RecoTrace
import com.music.aalap.data.recommendation.engine.Song
import com.music.aalap.data.recommendation.engine.Source
import com.music.aalap.data.recommendation.engine.sources.NextSongSource
import com.music.aalap.data.recommendation.engine.SourceResult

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

/** The iPhone's answers for the shared queue engine (Spotify as the source; more join as they're ported). */
object AalapEngineHost : EngineHost {
    override fun sources(c: Any?): List<NextSongSource> = listOf(SpotifyNextSource, JioSaavnNextSource)
    override suspend fun searchCandidate(c: Any?, query: String): Candidate? = AalapCore.searchCandidate(query)
    override suspend fun artistTop(c: Any?, artist: String): List<Candidate> = AalapCore.artistTopCandidates(artist)
}
