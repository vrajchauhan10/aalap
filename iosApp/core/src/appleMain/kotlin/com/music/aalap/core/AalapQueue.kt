package com.music.aalap.core

import com.music.aalap.data.recommendation.PlayContext
import com.music.aalap.di.PlayerQueue
import com.music.aalap.di.RepeatMode

/**
 * The iPhone's view of the shared [PlayerQueue]: the same queue, shuffle, repeat and History rules
 * as Android, in the iPhone's own track type. Methods that move playback return an index to play
 * (0 or more), [EXTEND] (the queue is out: ask for more songs, or stop) or [RESTART].
 */
class AalapQueue {
    companion object {
        const val EXTEND = -1
        const val RESTART = -2
        /** Repeat modes as numbers: 0 off, 1 loop queue, 2 loop queue once, 3 loop song, 4 loop song once. */
        const val OFF = 0
        const val LIST = 1
        const val LIST_ONCE = 2
        const val SONG = 3
        const val SONG_ONCE = 4
    }

    private val core = PlayerQueue()
    private val known = HashMap<Int, AalapTrack>()

    private fun model(t: AalapTrack) = AalapCore.modelOf(t).also { known[it.id] = t }
    private fun track(id: Int): AalapTrack? = known[id]

    val queue: List<AalapTrack> get() = core.queue.mapNotNull { track(it.id) }
    val upcoming: List<AalapTrack> get() = core.upcoming.mapNotNull { track(it.id) }
    val history: List<AalapTrack> get() = core.history.mapNotNull { track(it.id) }
    val current: AalapTrack? get() = core.current?.let { track(it.id) }
    val index: Int get() = core.index
    val shuffle: Boolean get() = core.shuffle
    val repeat: Int get() = core.repeat.ordinal

    private fun step(s: PlayerQueue.Step): Int = when (s) {
        is PlayerQueue.Step.Play -> s.index
        PlayerQueue.Step.Extend -> EXTEND
        PlayerQueue.Step.Restart -> RESTART
    }

    /** Starts [tracks] at [startAt]; [shuffled] starts a shuffled copy (the Shuffle button on a list). */
    fun start(tracks: List<AalapTrack>, startAt: Int = 0, shuffled: Boolean = false): AalapTrack? {
        val models = tracks.map(::model)
        core.start(models, startAt, shuffled)
        // As on Android: one song you chose sets the feel of what follows; a list doesn't. The
        // iPhone never said, so a radio drifted away from the song it was started from.
        if (models.size == 1) PlayContext.chose(models[0]) else if (models.isNotEmpty()) PlayContext.playingList(models, "")
        val keep = (core.queue + core.history).mapTo(HashSet()) { it.id }
        known.keys.retainAll(keep)
        return current
    }

    fun markStarted() = core.markStarted()
    fun playNext(t: AalapTrack) = core.playNext(model(t))
    fun addToQueue(t: AalapTrack): Boolean = core.addToQueue(model(t))
    fun extend(tracks: List<AalapTrack>): Int = core.extend(tracks.map(::model))
    fun remove(trackId: String) { core.queue.firstOrNull { track(it.id)?.id == trackId }?.let { core.remove(it.id) } }
    fun move(from: Int, to: Int) = core.move(from, to)
    fun jump(i: Int): Int = step(core.jump(i))
    fun toggleShuffle() = core.toggleShuffle()
    fun cycleRepeat() = core.cycleRepeat()
    fun setRepeat(mode: Int) = core.setRepeat(RepeatMode.entries[mode.coerceIn(0, RepeatMode.entries.size - 1)])
    fun onEnded(): Int = step(core.onEnded())
    fun skipNext(): Int = step(core.skipNext())
    fun back(positionMs: Long, restartFirst: Boolean = true): Int = step(core.back(positionMs, restartFirst))
    fun playFromHistory(t: AalapTrack): Int = step(core.playFromHistory(model(t)))
}
