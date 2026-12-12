package com.music.aalap.data.recommendation.engine

import android.content.Context

/** Android's answers for [TasteSources]: the app's likes and follows, Spotify, YouTube Music, Apple Music import. */
object AndroidTasteSources : TasteSources {
    private fun ctx(c: Any?) = c as Context

    override fun likedAppIds(c: Any?): Set<Int> = com.music.aalap.data.preferences.getLikedSongIds(ctx(c))

    override fun followedArtistNames(c: Any?): List<String> =
        ctx(c).getSharedPreferences("FollowedArtists", Context.MODE_PRIVATE).all.values.mapNotNull { it as? String } +
            com.music.aalap.data.preferences.getCachedFollowedArtists(ctx(c)).map { it.name } +
            com.music.aalap.data.api.YouTubeLibrary.artists(ctx(c)).map { it.name }

    override fun hiddenArtistNames(c: Any?): Set<String> = com.music.aalap.data.api.YouTubeLibrary.hiddenArtists(ctx(c))
    override fun topArtists(c: Any?): List<String> = com.music.aalap.data.api.SpotifyTaste.topArtists(ctx(c))
    override fun historyArtistCounts(c: Any?): List<Pair<String, Int>> = com.music.aalap.data.api.YouTubeLibrary.historyArtistCounts(ctx(c)).toList()
    override fun importedArtistCounts(c: Any?): List<Pair<String, Int>> = com.music.aalap.data.local.AppleMusicImport.artistCounts(ctx(c)).toList()
    override fun serviceArtistNames(c: Any?): List<String> =
        com.music.aalap.data.api.YouTubeLibrary.allFollowed(ctx(c), null).map { it.name }
}
