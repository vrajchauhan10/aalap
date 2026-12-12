package com.music.aalap.core

import com.music.aalap.data.preferences.WrappedStats
import com.music.aalap.data.recommendation.engine.Feel
import com.music.aalap.data.recommendation.engine.RecoDb
import com.music.aalap.data.recommendation.engine.VibeStore
import com.music.aalap.localUtcOffsetMs
import com.music.aalap.nowMs

data class AalapWrappedItem(val name: String, val detail: String, val imageUrl: String, val plays: Int)
data class AalapRasa(val title: String, val meaning: String, val line: String, val share: Double)

/** Your listening over a period, from the on-device play log (skips left out). */
data class AalapWrappedData(
    val days: Int, val minutes: Long, val plays: Int, val distinctSongs: Int, val activeDays: Int,
    val topSongs: List<AalapWrappedItem>, val topArtists: List<AalapWrappedItem>,
    val listenerTitle: String, val listenerLine: String, val peakHour: String,
    val moods: List<AalapRasa>,
)

/** The numbers behind the iPhone's Wrapped (the screen only draws them). Same maths as Android's [WrappedStats]. */
object AalapWrapped {
    fun build(days: Int, top: Int = 5): AalapWrappedData {
        val db = RecoDb.get()
        val since = nowMs() - days * 86_400_000L
        val plays = db.plays(RecoDb.userId(), sinceMs = since, limit = 20_000).filter { !it.skipped }
        val songs = db.songs(plays.map { it.songId }.toSet())
        val perHour = IntArray(24)
        val dayKeys = HashSet<Long>()
        var ms = 0L
        for (p in plays) {
            val local = p.playedAt + localUtcOffsetMs(p.playedAt)
            perHour[((local / 3_600_000L) % 24).toInt()]++
            dayKeys += local / 86_400_000L
            ms += p.listenedMs
        }
        val bySong = plays.groupBy { it.songId }.mapValues { it.value.size }
        val topSongs = bySong.entries.sortedByDescending { it.value }.mapNotNull { (id, n) ->
            songs[id]?.info?.let { AalapWrappedItem(it.title, it.artists, it.cover, n) }
        }.take(top)
        val byArtist = HashMap<String, Int>(); val artistCover = HashMap<String, String>()
        for ((id, n) in bySong) {
            val c = songs[id]?.info ?: continue
            val a = c.artists.substringBefore(",").trim().ifBlank { continue }
            byArtist[a] = (byArtist[a] ?: 0) + n
            if (a !in artistCover && c.cover.isNotBlank()) artistCover[a] = c.cover
        }
        val topArtists = byArtist.entries.sortedByDescending { it.value }.take(top)
            .map { AalapWrappedItem(it.key, "", artistCover[it.key].orEmpty(), it.value) }
        // Mood: each song's feel weights, counted by how often you played it.
        val feels = HashMap<Feel, Double>()
        val vibes = VibeStore.vibes(null, songs.values)
        for ((id, n) in bySong) vibes[id]?.takeIf { it.known }?.weights?.forEach { (f, w) -> feels[f] = (feels[f] ?: 0.0) + w * n }
        val (lt, ll) = WrappedStats.listener(perHour)
        return AalapWrappedData(
            days = days, minutes = ms / 60_000, plays = plays.size, distinctSongs = bySong.size, activeDays = dayKeys.size,
            topSongs = topSongs, topArtists = topArtists, listenerTitle = lt, listenerLine = ll,
            peakHour = WrappedStats.peakHour(perHour)?.let(WrappedStats::hourLabel).orEmpty(),
            moods = WrappedStats.rasas(feels).map { (r, share) -> AalapRasa(r.title, r.meaning, r.line, share) },
        )
    }
}
