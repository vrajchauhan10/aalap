package com.music.aalap.data.recommendation.engine

import com.music.aalap.Log

/**
 * A readable, step-by-step account of how the next songs are chosen (debug builds
 * only): `adb logcat -s AalapReco` shows the seed, what each source returned, the
 * merged list, every candidate's scores and why the pick won.
 */
object RecoTrace {
    private const val TAG = "AalapReco"
    /** The Android app turns this on in debug builds. */
    var on: Boolean = false

    fun log(msg: String) { if (on) msg.lines().forEach { Log.d(TAG, it) } }

    fun songs(list: List<Song>, max: Int = 6) =
        list.take(max).joinToString("\n") { "      · ${it.title} — ${it.artists.substringBefore(",")}" }
}
