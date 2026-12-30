package com.music.aalap.di

import com.music.aalap.data.entity.SongsModel
import kotlin.random.Random

/** How shuffle reorders a queue, and how turning it off puts the list back. Pure, so it's tested. */
object ShuffleRules {
    /** The queue with the playing song kept first and the rest in random order (the whole list when nothing is playing). */
    fun turnOn(queue: List<SongsModel>, currentId: Int, random: Random = Random.Default): List<SongsModel> {
        val cur = queue.indexOfFirst { it.id == currentId }
        return if (cur >= 0) listOf(queue[cur]) + queue.filterIndexed { i, _ -> i != cur }.shuffled(random) else queue.shuffled(random)
    }

    /**
     * The original order back, plus songs added while shuffled; null when the queue was replaced
     * by another list in the meantime (then it's left as it is).
     */
    fun turnOff(queue: List<SongsModel>, original: List<SongsModel>?, currentId: Int): List<SongsModel>? {
        if (original == null || original.none { it.id == currentId }) return null
        return original + queue.filter { s -> original.none { it.id == s.id } }
    }
}

/**
 * The queue, shared by Android and iPhone: what is playing, what's next, shuffle, repeat and
 * History, with the rules Android has always used. It holds no player: the platform plays
 * [current] and tells this when a song ended ([onEnded]) or the user pressed Next / Back.
 */
class PlayerQueue(private val random: Random = Random.Default) {
    var queue: List<SongsModel> = emptyList(); private set
    var index: Int = 0; private set
    var shuffle: Boolean = false; private set
    var repeat: RepeatMode = RepeatMode.OFF; private set
    /** Songs that played, oldest first (the queue's History, and Back at the start of a queue). */
    var history: List<SongsModel> = emptyList(); private set
    private var unshuffled: List<SongsModel>? = null

    val current: SongsModel? get() = queue.getOrNull(index)
    val loopsQueue: Boolean get() = repeat == RepeatMode.LIST || repeat == RepeatMode.LIST_ONCE
    val upcoming: List<SongsModel> get() = if (index + 1 < queue.size) queue.subList(index + 1, queue.size) else emptyList()

    /** What the player should do next. */
    sealed class Step {
        data class Play(val index: Int) : Step()
        /** The queue is out: ask for more songs (recommendations) or stop. */
        data object Extend : Step()
        /** Back to the start of the current song. */
        data object Restart : Step()
    }

    private fun idOfCurrent() = current?.id ?: 0

    /** Starts [songs] at [startAt]; [shuffled] starts a shuffled copy (the Shuffle button on a list). */
    fun start(songs: List<SongsModel>, startAt: Int = 0, shuffled: Boolean = false, order: List<SongsModel>? = null): SongsModel? {
        val list = songs.distinctBy { it.id }
        if (list.isEmpty()) return null
        // The song you tapped, found again after repeats are taken out: counting by position
        // started the song beside it whenever the list had a song twice above the one tapped.
        val tapped = songs.getOrNull(startAt.coerceIn(0, songs.size - 1))?.id
        if (shuffled) {
            queue = (order ?: list.shuffled(random)).distinctBy { it.id }
            unshuffled = list; shuffle = true; index = 0
        } else {
            queue = list; unshuffled = null; shuffle = false
            index = list.indexOfFirst { it.id == tapped }.coerceAtLeast(0)
        }
        return current
    }

    /** The current song started: it goes into History (not twice in a row). */
    fun markStarted() { current?.let { history = QueueNav.played(history, it) } }

    /** "Play next": right after the playing song (a copy further down is moved up). */
    fun playNext(song: SongsModel) {
        val playing = idOfCurrent()
        val q = queue.toMutableList().apply { removeAll { it.id == song.id } }
        val cur = q.indexOfFirst { it.id == playing }
        q.add((if (cur >= 0) cur + 1 else 0).coerceAtMost(q.size), song)
        queue = q
        index = q.indexOfFirst { it.id == playing }.coerceAtLeast(0)
    }

    /** "Add to queue": at the end; false when it's already queued. */
    fun addToQueue(song: SongsModel): Boolean {
        if (queue.any { it.id == song.id }) return false
        queue = queue + song
        return true
    }

    /** Adds recommendations to the end (skipping songs already queued). */
    fun extend(songs: List<SongsModel>): Int {
        val fresh = songs.filter { s -> queue.none { it.id == s.id } }.distinctBy { it.id }
        queue = queue + fresh
        return fresh.size
    }

    fun remove(songId: Int) {
        val playing = idOfCurrent()
        queue = queue.filter { it.id != songId || it.id == playing }
        index = queue.indexOfFirst { it.id == playing }.coerceAtLeast(0)
    }

    /** Moves the song at absolute index [from] to [to]. */
    fun move(from: Int, to: Int) {
        if (from !in queue.indices || to !in queue.indices || from == to) return
        val playing = idOfCurrent()
        val q = queue.toMutableList(); q.add(to, q.removeAt(from))
        queue = q
        index = q.indexOfFirst { it.id == playing }.coerceAtLeast(0)
    }

    /** Plays the song at [i] (a tap in the queue). */
    fun jump(i: Int): Step = if (i in queue.indices) { index = i; Step.Play(i) } else Step.Restart

    fun toggleShuffle() {
        val playing = idOfCurrent()
        shuffle = !shuffle
        if (shuffle) {
            unshuffled = queue
            queue = ShuffleRules.turnOn(queue, playing, random)
            if (queue.isNotEmpty() && playing != 0 && queue.first().id == playing) index = 0
        } else {
            val original = unshuffled; unshuffled = null
            ShuffleRules.turnOff(queue, original, playing)?.let { queue = it; index = it.indexOfFirst { s -> s.id == playing }.coerceAtLeast(0) }
        }
    }

    fun setRepeat(mode: RepeatMode) { repeat = mode }

    /** The repeat button: Off → loop the queue → loop this song → Off. */
    fun cycleRepeat() {
        repeat = when (repeat) {
            RepeatMode.OFF -> RepeatMode.LIST
            RepeatMode.LIST, RepeatMode.LIST_ONCE -> RepeatMode.SONG
            else -> RepeatMode.OFF
        }
    }

    /** The playing song ended. Uses up a "once" repeat. */
    fun onEnded(): Step {
        val (next, mode) = RepeatMode.afterEnd(repeat, index, queue.size)
        repeat = mode
        return if (next == null) Step.Extend else { index = next; Step.Play(next) }
    }

    /** The user pressed Next: always the following song; at the end it loops (queue loop) or asks for more. */
    fun skipNext(): Step {
        if (index + 1 < queue.size) { index += 1; return Step.Play(index) }
        if (loopsQueue && queue.isNotEmpty()) {
            if (repeat == RepeatMode.LIST_ONCE) repeat = RepeatMode.OFF
            index = 0
            return Step.Play(0)
        }
        return Step.Extend
    }

    /**
     * The user pressed Back: more than 3 s in restarts the song, otherwise the song before (from
     * History at the start of a queue). [restartFirst] false is a swipe on the mini player.
     */
    fun back(positionMs: Long, restartFirst: Boolean = true): Step {
        val playing = idOfCurrent()
        return when (val b = QueueNav.back(positionMs, index, queue.size, history, playing, loopsQueue, restartFirst)) {
            QueueNav.Back.Restart -> Step.Restart
            is QueueNav.Back.Index -> { history = QueueNav.leaving(history, playing); index = b.index; Step.Play(b.index) }
            is QueueNav.Back.FromHistory -> {
                history = QueueNav.leaving(history, playing)
                queue = listOf(b.song) + queue.filter { it.id != b.song.id }
                index = 0
                Step.Play(0)
            }
        }
    }

    /** Plays a song from History again: right after the current song, starting now. */
    fun playFromHistory(song: SongsModel): Step {
        val playing = idOfCurrent()
        val rest = queue.filter { it.id != song.id }
        val at = (rest.indexOfFirst { it.id == playing } + 1).coerceAtLeast(0)
        queue = rest.take(at) + song + rest.drop(at)
        index = at
        return Step.Play(at)
    }
}
