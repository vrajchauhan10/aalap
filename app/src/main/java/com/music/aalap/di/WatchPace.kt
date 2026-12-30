package com.music.aalap.di

/**
 * How long the playback watcher may wait before looking at the position again.
 *
 * All its work (queueing the next song ~30 s ahead, starting a crossfade) happens near a song's
 * end. With the screen off it still woke the phone every second, and wrote the position to
 * storage every four, through the whole song. Now it rests up to 10 s until the end is close.
 * Pure, so it's tested on its own.
 */
internal object WatchPace {
    const val NEAR_END_MS = 20_000L
    /** The next song is looked up 30 s before the end; from here on it's once a second again. */
    const val BUSY_FROM_MS = 45_000L
    const val REST_MS = 10_000L

    /** [leftMs]: song time left (null = not known yet); [speed]: at 2× it runs out twice as fast. */
    fun waitMs(leftMs: Long?, speed: Float, onScreen: Boolean): Long {
        if (leftMs == null) return 1_000L
        if (leftMs < NEAR_END_MS) return 250L
        if (onScreen) return 1_000L
        val untilBusy = ((leftMs - BUSY_FROM_MS) / speed.coerceAtLeast(0.1f)).toLong()
        return untilBusy.coerceIn(1_000L, REST_MS)
    }
}
