package com.music.aalap.data.recommendation.engine

import android.content.Context

/** [Pace.Target] from your listening history (songs you heard at least 30 s). */
object RecentPace {
    private const val DAYS_3 = 3L * 24 * 3_600_000

    /** Your pace, or null when you've switched "Follow my pace" off. */
    fun target(context: Context): Pace.Target? =
        if (com.music.aalap.data.preferences.RecoPrefs.followPace(context)) measured(context) else null

    /** Your pace whether or not mixes follow it (for showing it). */
    fun measured(context: Context): Pace.Target? = runCatching {
        val all = com.music.aalap.data.preferences.getListeningHistory(context)
            .filter { it.listenedMs < 0 || it.listenedMs >= 30_000 }
            .sortedByDescending { it.ts }
        val now = System.currentTimeMillis()
        val lately = all.filter { now - it.ts < DAYS_3 }.let { if (it.size >= 8) it else all }.distinctBy { it.title.lowercase() + "|" + it.singer.lowercase() }.take(25)
        if (lately.isEmpty()) return null
        val models = lately.map { com.music.aalap.data.entity.SongsModel(it.songId, it.title, it.album, it.singer, it.image, it.url, it.spotifyTrackId, durationMs = it.durationMs) }
        val songs = RecoDb.get(context).resolveAll(models.map(SongBridge::toCandidate))
        val vibes = VibeStore.vibes(context, songs)
        Pace.target(songs.map { vibes[it.id] ?: Vibe.UNKNOWN })
    }.getOrNull()
}
