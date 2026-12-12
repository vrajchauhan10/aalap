package com.music.aalap.data.recommendation.engine

import android.content.Context
import com.music.aalap.Log
import com.music.aalap.data.entity.SongsModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Android's background learning for [VibeStore]: reads the charts and builds the mood stations
 * through the app's Spotify client, which labels songs. (The iPhone does the same through
 * its own client; the labelling itself is shared in [VibeStore].)
 */
object VibeLearner {
    private const val TAG = "VibeStore"
    private const val LEARN_EVERY_MS = 3 * 86_400_000L
    private const val CHARTS_EVERY_MS = 20 * 3_600_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val learning = AtomicBoolean(false)

    /**
     * In the background, now and then: builds the mood stations (which labels their
     * songs with a feel) and reads the charts (trending). Every 3 days for moods,
     * daily for charts; never twice at once.
     */
    fun learnInBackground(context: Context) {
        val app = context.applicationContext
        if (!learning.compareAndSet(false, true)) return
        scope.launch {
            try {
                val p = app.getSharedPreferences("vibe_store", Context.MODE_PRIVATE)
                val now = System.currentTimeMillis()
                if (now - p.getLong("charts_at", 0) > CHARTS_EVERY_MS) {
                    val api = com.music.aalap.data.api.Api(app)
                    var n = 0
                    com.music.aalap.data.api.CHARTS.forEach { chart ->
                        runCatching {
                            val songs = api.getPlaylistSongs(chart.id).toList()
                                .filterIsInstance<com.music.aalap.data.api.Response.Success<List<SongsModel>>>()
                                .lastOrNull()?.data.orEmpty()
                            VibeStore.tagTrending(app, songs.take(60)); n += songs.size
                        }
                    }
                    if (n > 0) p.edit().putLong("charts_at", now).apply()
                    Log.d(TAG, "charts: $n trending songs")
                }
                if (now - p.getLong("moods_at", 0) > LEARN_EVERY_MS) {
                    var built = 0
                    com.music.aalap.data.api.Mood.entries.forEach { m ->
                        runCatching { if (com.music.aalap.data.api.Discover.moodMix(app, m).isNotEmpty()) built++ }
                    }
                    if (built >= 5) p.edit().putLong("moods_at", now).apply()
                    Log.d(TAG, "mood stations learned: $built")
                }
            } finally {
                learning.set(false)
            }
        }
    }
}

