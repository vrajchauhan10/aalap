package com.music.aalap.di

/**
 * The loop button. Tap cycles Off → loop the queue → loop this song; press and hold
 * for the "once" versions.
 */
enum class RepeatMode(val label: String) {
    OFF("Loop off"),
    /** The whole queue (playlist, album…) over and over: back to the first song at the end, no recommendations. */
    LIST("Looping the playlist"),
    /** The queue one more time, then recommendations carry on as usual. */
    LIST_ONCE("Playing the playlist once more"),
    /** This song over and over. */
    SONG("Looping this song"),
    /** This song one more time, then the queue carries on. */
    SONG_ONCE("Playing this song once more");

    companion object {
        /**
         * The song at [cur] of a queue of [size] ended under [mode]: which index plays next
         * (null = carry on into recommendations) and the mode afterwards ("once" is used up).
         */
        fun afterEnd(mode: RepeatMode, cur: Int, size: Int): Pair<Int?, RepeatMode> = when {
            size == 0 -> null to mode
            mode == SONG -> cur to SONG
            mode == SONG_ONCE -> cur to OFF
            cur in 0 until size - 1 -> cur + 1 to mode
            mode == LIST -> 0 to LIST
            mode == LIST_ONCE -> 0 to OFF
            else -> null to mode
        }
    }
}
