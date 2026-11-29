package com.music.aalap.data.preferences

import android.content.Context
import com.music.aalap.data.recommendation.engine.RecoDb
import com.music.aalap.data.recommendation.engine.SongBridge

/**
 * Plays for Wrapped. The History list keeps only the last 24 hours, so Wrapped reads the
 * recommendation database's own play log (every play since 2.5, on this phone only), shaped
 * like history entries so both are counted the same way. Newest first. IO thread.
 */
object WrappedSource {
    fun plays(context: Context, sinceMs: Long): List<HistoryEntry> = runCatching {
        val db = RecoDb.get(context)
        val log = db.plays(RecoDb.userId(context), sinceMs = sinceMs, limit = 50_000)
        if (log.isEmpty()) return getListeningHistory(context).filter { it.ts >= sinceMs }
        val songs = db.songs(log.map { it.songId }.toSet())
        log.mapNotNull { p ->
            val s = songs[p.songId] ?: return@mapNotNull null
            val m = SongBridge.toSongsModel(s)
            HistoryEntry(
                ts = p.playedAt, songId = m.id, title = m.title, singer = m.singer, album = m.album,
                image = m.coverUri, url = m.url, spotifyTrackId = m.spotifyTrackId, durationMs = m.durationMs,
                // The latest play isn't closed yet (its length is set when the next one starts).
                listenedMs = if (p.listenedMs > 0) p.listenedMs else -1L,
            )
        }
    }.getOrElse { getListeningHistory(context).filter { it.ts >= sinceMs } }

    private fun p(c: Context) = c.getSharedPreferences("wrapped", Context.MODE_PRIVATE)

    /** The last year whose Wrapped opened by itself. */
    fun shownYear(c: Context): Int = p(c).getInt("year_shown", 0)
    fun setShownYear(c: Context, year: Int) = p(c).edit().putInt("year_shown", year).apply()

    /** Set just before opening Wrapped on a year (the year-end story); read once by the screen. */
    @Volatile var openYear: Int? = null
}
