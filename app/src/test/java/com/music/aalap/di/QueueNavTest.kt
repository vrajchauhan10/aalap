package com.music.aalap.di

import com.music.aalap.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Test

class QueueNavTest {
    private fun s(id: Int) = SongsModel(id, "Song $id", "", "Artist", "", "q$id")
    private val hist = listOf(s(1), s(2), s(3)) // 3 is playing

    @Test fun backMidSongRestartsIt() {
        assertEquals(QueueNav.Back.Restart, QueueNav.back(45_000, 2, 5, hist, 3, loopsQueue = false))
    }

    @Test fun backAtTheStartGoesToTheSongBefore() {
        assertEquals(QueueNav.Back.Index(1), QueueNav.back(1_500, 2, 5, hist, 3, loopsQueue = false))
    }

    @Test fun aSwipeAlwaysGoesBack() {
        assertEquals(QueueNav.Back.Index(1), QueueNav.back(45_000, 2, 5, hist, 3, loopsQueue = false, restartFirst = false))
    }

    @Test fun firstSongOfAQueueGoesToHistoryNeverToTheLastSong() {
        // A new queue (started from search): song 3 is its first; before it you played 2.
        assertEquals(QueueNav.Back.FromHistory(s(2)), QueueNav.back(500, 0, 10, hist, 3, loopsQueue = false))
        // Nothing played before: start this one again (it used to jump to the queue's last song).
        assertEquals(QueueNav.Back.Restart, QueueNav.back(500, 0, 10, listOf(s(3)), 3, loopsQueue = false))
        // Repeat all is on: round to the last song.
        assertEquals(QueueNav.Back.Index(9), QueueNav.back(500, 0, 10, listOf(s(3)), 3, loopsQueue = true))
    }

    @Test fun historyGrowsAndGoingBackWalksIt() {
        var h = QueueNav.played(emptyList(), s(1))
        h = QueueNav.played(h, s(2)); h = QueueNav.played(h, s(2)); h = QueueNav.played(h, s(3))
        assertEquals(listOf(1, 2, 3), h.map { it.id })
        assertEquals(listOf(1, 2), QueueNav.withoutCurrent(h, 3).map { it.id })
        // Back from 3 to 2, then back again: to 1, not to 3.
        h = QueueNav.leaving(h, 3); h = QueueNav.played(h, s(2))
        assertEquals(s(1), QueueNav.previousInHistory(h, 2))
    }

    @Test fun historyIsCapped() {
        var h = emptyList<SongsModel>()
        repeat(150) { h = QueueNav.played(h, s(it)) }
        assertEquals(QueueNav.HISTORY_CAP, h.size)
        assertEquals(149, h.last().id)
    }
}
