package com.music.aalap.data.recommendation

import com.music.aalap.data.entity.SongsModel
import com.music.aalap.Lock
import com.music.aalap.nowMs

/**
 * How the current music started, for the recommendations that follow it:
 *
 *  - [anchor]: the song you chose. Recommendations keep to its feel (an energetic
 *    pick keeps the queue energetic) until you choose something else.
 *  - [pool]: the playlist you tapped it in (Liked Songs, a playlist…). Its songs are
 *    mixed into the recommendations now and then, at random, when they fit, instead
 *    of the whole list playing in order. (The playlist's Play button still plays it all.)
 *
 * Also remembers which queued songs the engine added ([isAuto]), so a skip can make
 * it rethink the ones still to come.
 */
object PlayContext {
    data class Snapshot(
        val anchor: SongsModel? = null,
        val at: Long = 0,
        val pool: List<SongsModel> = emptyList(),
        val poolName: String = "",
    )

    @kotlin.concurrent.Volatile var current: Snapshot = Snapshot()
        private set

    private val lock = Lock()
    private val auto = LinkedHashSet<Int>()

    /** You chose a single song; what follows is its radio. */
    fun chose(song: SongsModel) {
        current = Snapshot(song, nowMs())
        steerTo(null)
    }

    /**
     * The player's steer buttons: where the next picks should go. It belongs to the queue it was
     * set in: skipping or playing on keeps it, but choosing a song yourself (search, a list,
     * an album) starts a new queue and clears it. It also ends after an hour, or when you
     * steer again; tapping the same one turns it off.
     */
    @kotlin.concurrent.Volatile private var steerNow: com.music.aalap.data.recommendation.engine.Steer? = null
    @kotlin.concurrent.Volatile private var steerAt = 0L
    /** The screen listens here to show which steer button is on (Android mirrors it into Compose state). */
    var onSteerChanged: ((com.music.aalap.data.recommendation.engine.Steer?) -> Unit)? = null
    fun steerTo(s: com.music.aalap.data.recommendation.engine.Steer?) { steerNow = s; steerAt = nowMs(); onSteerChanged?.invoke(s) }
    fun steer(): com.music.aalap.data.recommendation.engine.Steer? =
        steerNow?.takeIf { nowMs() - steerAt < 3_600_000L }

    /** You tapped [song] in [list]; what follows blends recommendations with the list. */
    fun choseFromList(song: SongsModel, list: List<SongsModel>, name: String) {
        current = Snapshot(song, nowMs(), list.filter { it.id != song.id }.distinctBy { it.id }, name)
        steerTo(null)
    }

    /** You started a whole list in order (its Play / Shuffle button). */
    fun playingList(list: List<SongsModel>, name: String) {
        current = Snapshot(null, nowMs(), emptyList(), name)
        steerTo(null)
    }

    fun markAuto(appId: Int) {
        lock.withLock {
            auto += appId
            if (auto.size > 400) { val iter = auto.iterator(); repeat(100) { if (iter.hasNext()) { iter.next(); iter.remove() } } }
        }
    }

    fun isAuto(appId: Int): Boolean = lock.withLock { appId in auto }

    private val nudgeList = ArrayList<Triple<SongsModel, Double, Long>>()

    /** "More like this" (+1) or "less like this" (-1) on [song]: the session turns toward or away from it. */
    fun nudge(song: SongsModel, weight: Double) {
        lock.withLock {
            nudgeList += Triple(song, weight, nowMs())
            if (nudgeList.size > 20) nudgeList.removeAt(0)
        }
    }

    /** Nudges from the last two hours (song, weight). */
    fun nudges(): List<Pair<SongsModel, Double>> {
        val cut = nowMs() - 2 * 3_600_000L
        return lock.withLock { nudgeList.filter { it.third >= cut }.map { it.first to it.second } }
    }
}
