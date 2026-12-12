package com.music.aalap.data.recommendation.engine

import com.music.aalap.Lock
import com.music.aalap.Log
import com.music.aalap.LruMap
import com.music.aalap.nowMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Works out a song's era, genres and feel when no playlist told us: from the songs played next to
 * it everywhere (Spotify, YouTube Music, JioSaavn). A song surrounded by 90s romantic songs is a
 * 90s romantic song. Saved as labels, so a good song that was held back (unknown can't join a
 * queue) is confirmed and can be picked next time.
 *
 * Background, a few songs at a time, each song at most once a week.
 */
object Labeler {
    private const val TAG = "Labeler"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val tried = LruMap<String, Long>(3000)
    private val lock = Lock()
    private var running = 0

    fun learn(context: Any?, songs: List<Song>) {
        val now = nowMs()
        val todo = songs.filter { s -> (tried.get(s.id) ?: 0L) < now - 7 * 86_400_000L }
        if (todo.isEmpty()) return
        if (!lock.withLock { if (running >= 2) false else { running++; true } }) return
        todo.forEach { tried[it.id] = now }
        scope.launch {
            try {
                val db = RecoDb.get(context)
                for (s in todo) runCatching { label(context, db, s) }.onFailure { Log.w(TAG, "${s.title}: $it") }
            } finally { lock.withLock { running-- } }
        }
    }

    private suspend fun label(context: Any?, db: RecoDb, song: Song) {
        val fused = Fusion.fuse(QueueEngine.ranked(context, song, QueueEngine.BACKGROUND_TIMEOUT_MS)).take(15)
        val near = db.songs(fused.map { it.id }).values.toList()
        if (near.size < 4) return
        val labels = near.map { VibeStore.labels(context, it) }
        val vibes = VibeStore.vibes(context, near)
        val era = QueuePicker.stationEra(labels.mapNotNull { it.era })
        val genres = QueuePicker.stationGenres(labels.map { it.genres })
        val feel = QueuePicker.stationFeel(near.mapNotNull { n -> vibes[n.id]?.let { it to 1.0 } })
        val ids = listOf(song.id)
        era?.let { db.putTags(ids, EngineGenres.ERAS[it], "near", 0.7) }
        genres.forEach { db.putTags(ids, "G_" + it.uppercase(), "near", 0.6) }
        feel?.dominant?.let { db.putTags(ids, it.name, "near", 0.6) }
        VibeStore.forget(song.id)
        Log.d(TAG, "'${song.title}': era=${era?.let { EngineGenres.ERAS[it] }} genres=$genres feel=${feel?.dominant}")
    }
}
