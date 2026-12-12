package com.music.aalap.di

import com.music.aalap.data.entity.SongsModel

/**
 * The Back button and the queue's History, as Apple Music and most players do them. Pure, so
 * it's tested.
 *
 *  - Back more than [RESTART_AFTER_MS] into a song starts it again; within the first seconds it
 *    goes to the song before. It used to always jump to the song before, and on the first song
 *    of a queue it wrapped round to the *last* one.
 *  - The song before is the one before it in the queue; at the start of a queue (you started
 *    something new from search, a list…), the song you played before that, from History.
 */
object QueueNav {
    const val RESTART_AFTER_MS = 3_000L
    const val HISTORY_CAP = 100

    sealed class Back {
        /** Back to the start of this song. */
        data object Restart : Back()
        /** The queue's song at [index]. */
        data class Index(val index: Int) : Back()
        /** A song from History, put back in front of the queue. */
        data class FromHistory(val song: SongsModel) : Back()
    }

    /**
     * What Back does. [history] is oldest first and may end with the current song;
     * [restartFirst] false is a swipe on the mini player (always the song before).
     */
    fun back(positionMs: Long, curIdx: Int, queueSize: Int, history: List<SongsModel>, currentId: Int, loopsQueue: Boolean, restartFirst: Boolean = true): Back {
        if (restartFirst && positionMs > RESTART_AFTER_MS) return Back.Restart
        if (curIdx > 0) return Back.Index(curIdx - 1)
        previousInHistory(history, currentId)?.let { return Back.FromHistory(it) }
        if (loopsQueue && queueSize > 1) return Back.Index(queueSize - 1)
        return Back.Restart
    }

    /** The song played before the current one (null with none). */
    fun previousInHistory(history: List<SongsModel>, currentId: Int): SongsModel? =
        withoutCurrent(history, currentId).lastOrNull()

    /** History as the queue shows it: what played before the current song, oldest first. */
    fun withoutCurrent(history: List<SongsModel>, currentId: Int): List<SongsModel> =
        if (history.lastOrNull()?.id == currentId) history.dropLast(1) else history

    /** A song started: added to History (not twice in a row), capped at [HISTORY_CAP]. */
    fun played(history: List<SongsModel>, song: SongsModel): List<SongsModel> =
        if (history.lastOrNull()?.id == song.id) history else (history + song).takeLast(HISTORY_CAP)

    /**
     * Going back: the song you're leaving comes off History (it's coming up again), so the
     * next Back goes further back instead of returning to it.
     */
    fun leaving(history: List<SongsModel>, currentId: Int): List<SongsModel> = withoutCurrent(history, currentId)
}
