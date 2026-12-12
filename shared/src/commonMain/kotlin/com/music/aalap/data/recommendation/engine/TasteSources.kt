package com.music.aalap.data.recommendation.engine

/**
 * Where the taste profile learns from besides the plays in [RecoDb]: your likes, follows, and
 * what other services say you listen to. Each platform fills this in from what it has; the
 * scoring that uses it is shared. [c] is the platform handle (an Android Context, or null).
 */
interface TasteSources {
    /** App ids ([SongBridge.appId]) of the songs you liked. */
    fun likedAppIds(c: Any?): Set<Int> = emptySet()
    fun followedArtistNames(c: Any?): List<String> = emptyList()
    fun hiddenArtistNames(c: Any?): Set<String> = emptySet()
    /** Your top artists on Spotify, most listened first. */
    fun topArtists(c: Any?): List<String> = emptyList()
    /** Artists from another service's recent history (name, plays). */
    fun historyArtistCounts(c: Any?): List<Pair<String, Int>> = emptyList()
    /** Artists from an imported library (name, songs). */
    fun importedArtistCounts(c: Any?): List<Pair<String, Int>> = emptyList()
    /** Every artist name your connected services know, to spell a name as you'd see it. */
    fun serviceArtistNames(c: Any?): List<String> = emptyList()
}

object NoTasteSources : TasteSources
