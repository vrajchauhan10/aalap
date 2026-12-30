package com.music.aalap.di

import com.music.aalap.data.entity.SongsModel
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayerQueueTest {
    private fun s(id: Int) = SongsModel(id, "t$id", "a", "s", "", "q$id")
    private fun songs(n: Int) = (1..n).map(::s)
    private fun q(n: Int = 5, at: Int = 0) = PlayerQueue(Random(1)).also { it.start(songs(n), at) }
    private fun ids(p: PlayerQueue) = p.queue.map { it.id }

    @Test fun startsAtTheChosenSongAndDropsDuplicates() {
        val p = PlayerQueue()
        assertEquals(3, p.start(listOf(s(1), s(2), s(3), s(3)), 2)?.id)
        assertEquals(listOf(1, 2, 3), ids(p))
        assertNull(PlayerQueue().start(emptyList()))
    }

    @Test fun playNextGoesRightAfterCurrentAndMovesACopy() {
        val p = q(5, at = 1)            // playing 2
        p.playNext(s(5))
        assertEquals(listOf(1, 2, 5, 3, 4), ids(p)); assertEquals(1, p.index); assertEquals(2, p.current!!.id)
        p.playNext(s(1))                // a copy earlier in the queue moves up, current stays 2
        assertEquals(listOf(2, 1, 5, 3, 4), ids(p)); assertEquals(2, p.current!!.id)
    }

    @Test fun addToQueueIgnoresSongsAlreadyThere() {
        val p = q(3)
        assertTrue(p.addToQueue(s(9))); assertFalse(p.addToQueue(s(2)))
        assertEquals(listOf(1, 2, 3, 9), ids(p))
        assertEquals(1, p.extend(listOf(s(9), s(10), s(10))))
    }

    @Test fun removeAndMoveKeepThePlayingSong() {
        val p = q(5, at = 2)            // playing 3
        p.remove(1); assertEquals(3, p.current!!.id)
        p.remove(3); assertEquals(listOf(2, 3, 4, 5), ids(p))   // the playing song is never removed
        p.move(0, 3)
        assertEquals(listOf(3, 4, 5, 2), ids(p)); assertEquals(3, p.current!!.id); assertEquals(0, p.index)
    }

    @Test fun shuffleKeepsCurrentFirstAndRestoresOnOff() {
        val p = q(8, at = 3)            // playing 4
        p.toggleShuffle()
        assertEquals(4, p.current!!.id); assertEquals(0, p.index); assertEquals((1..8).toSet(), ids(p).toSet())
        p.addToQueue(s(20))
        p.toggleShuffle()
        assertEquals((1..8).toList() + 20, ids(p)); assertEquals(3, p.index)
    }

    @Test fun shuffleOffAfterANewListLeavesItAlone() {
        val p = q(4)
        p.toggleShuffle()
        p.start(listOf(s(50), s(51)))   // another list replaced it (start turns shuffle off)
        assertFalse(p.shuffle); assertEquals(listOf(50, 51), ids(p))
    }

    @Test fun shuffleButtonStartsAShuffledCopy() {
        val p = PlayerQueue(Random(2))
        val first = p.start(songs(6), shuffled = true)!!
        assertTrue(p.shuffle); assertEquals(first.id, p.current!!.id); assertEquals((1..6).toSet(), ids(p).toSet())
        p.toggleShuffle()
        assertEquals((1..6).toList(), ids(p))
    }

    @Test fun repeatTapCycle() {
        val p = q()
        p.cycleRepeat(); assertEquals(RepeatMode.LIST, p.repeat)
        p.cycleRepeat(); assertEquals(RepeatMode.SONG, p.repeat)
        p.cycleRepeat(); assertEquals(RepeatMode.OFF, p.repeat)
        p.setRepeat(RepeatMode.LIST_ONCE); p.cycleRepeat(); assertEquals(RepeatMode.SONG, p.repeat)
    }

    @Test fun endingFollowsTheRepeatMode() {
        val p = q(3)
        assertEquals(PlayerQueue.Step.Play(1), p.onEnded()); assertEquals(PlayerQueue.Step.Play(2), p.onEnded())
        assertEquals(PlayerQueue.Step.Extend, p.onEnded())                       // queue out: recommendations
        p.setRepeat(RepeatMode.LIST)
        assertEquals(PlayerQueue.Step.Play(0), p.onEnded()); assertEquals(RepeatMode.LIST, p.repeat)
        p.setRepeat(RepeatMode.SONG_ONCE)
        assertEquals(PlayerQueue.Step.Play(0), p.onEnded()); assertEquals(RepeatMode.OFF, p.repeat)   // once is used up
        p.setRepeat(RepeatMode.LIST_ONCE); p.jump(2)
        assertEquals(PlayerQueue.Step.Play(0), p.onEnded()); assertEquals(RepeatMode.OFF, p.repeat)
    }

    @Test fun nextSkipsEvenOnRepeatSongAndLoopsOrExtendsAtTheEnd() {
        val p = q(3); p.setRepeat(RepeatMode.SONG)
        assertEquals(PlayerQueue.Step.Play(1), p.skipNext())
        p.setRepeat(RepeatMode.OFF); p.skipNext()
        assertEquals(PlayerQueue.Step.Extend, p.skipNext())
        p.setRepeat(RepeatMode.LIST_ONCE)
        assertEquals(PlayerQueue.Step.Play(0), p.skipNext()); assertEquals(RepeatMode.OFF, p.repeat)
    }

    @Test fun backRestartsThenGoesBackThenUsesHistory() {
        val p = q(3, at = 1)
        p.markStarted()
        assertEquals(PlayerQueue.Step.Restart, p.back(5_000))
        assertEquals(PlayerQueue.Step.Play(0), p.back(1_000)); assertEquals(1, p.current!!.id)
        // First song of a queue: the song played before it comes back from History.
        val h = PlayerQueue()
        h.start(listOf(s(7)), 0); h.markStarted()
        h.start(listOf(s(8), s(9)), 0); h.markStarted()
        assertEquals(PlayerQueue.Step.Play(0), h.back(1_000))
        assertEquals(listOf(7, 8, 9), h.queue.map { it.id }); assertEquals(7, h.current!!.id)
    }

    @Test fun historyHasNoRepeatsInARowAndPlayFromHistoryGoesNext() {
        val p = q(4)
        p.markStarted(); p.markStarted(); p.jump(1); p.markStarted()
        assertEquals(listOf(1, 2), p.history.map { it.id })
        assertEquals(PlayerQueue.Step.Play(1), p.playFromHistory(s(1)))
        assertEquals(listOf(2, 1, 3, 4), ids(p)); assertEquals(1, p.current!!.id)
    }

    @Test fun shuffleRulesAreDeterministicWithASeed() {
        val a = ShuffleRules.turnOn(songs(10), 5, Random(9)); val b = ShuffleRules.turnOn(songs(10), 5, Random(9))
        assertEquals(a, b); assertEquals(5, a.first().id)
        assertNull(ShuffleRules.turnOff(songs(3), null, 1))
        assertNull(ShuffleRules.turnOff(songs(3), songs(2), 3))
    }

    @Test fun tappedSongPlaysEvenWhenTheListHasRepeats() {
        // A playlist with song 2 twice: tapping song 4 (position 4) must start song 4, not song 5.
        val q = PlayerQueue()
        val list = listOf(s(1), s(2), s(3), s(2), s(4), s(5))
        assertEquals(4, q.start(list, startAt = 4)?.id)
        assertEquals(5, q.start(list, startAt = 5)?.id)
        assertEquals(2, q.start(list, startAt = 3)?.id)
    }
}
