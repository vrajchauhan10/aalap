package com.music.aalap

import com.metrolist.spotify.SpotifyAuth
import com.music.aalap.data.recommendation.engine.Candidate
import com.music.aalap.data.recommendation.engine.Feel
import com.music.aalap.data.recommendation.engine.SongMatcher
import com.music.aalap.data.recommendation.engine.SongVersion
import com.music.aalap.data.recommendation.engine.Vibe

/**
 * A quick check that the shared code works on this phone: the iOS app's first screen runs it.
 * Same answers are expected on Android (see SelfCheckTest). The last check uses the network.
 */
object SelfCheck {
    data class Result(val name: String, val ok: Boolean, val detail: String)

    private inline fun check(name: String, block: () -> Pair<Boolean, String>): Result =
        runCatching { block() }.fold(
            onSuccess = { (ok, detail) -> Result(name, ok, detail) },
            onFailure = { Result(name, false, "${it::class.simpleName}: ${it.message}") },
        )

    /** Checks that need no network. */
    fun offline(): List<Result> = listOf(
        check("Song matching") {
            val same = SongMatcher.sameSong(
                Candidate("Badnaam (Official Video)", "Mankirt Aulakh"),
                Candidate("Badnam", "Mankirt Aulakh"),
            )
            same to "Badnaam (Official Video) = Badnam: $same"
        },
        check("Accent folding") {
            val k = SongMatcher.fold("café")
            (k == "cafe") to "café → $k"
        },
        check("Song versions") {
            val v = SongVersion.differentRecording(262_000, 330_000) && !SongVersion.differentRecording(262_000, 265_000)
            v to "4:22 vs 5:30 differ, 4:22 vs 4:25 same: $v"
        },
        check("Vibe words") {
            val d = Vibe.lexicon("Shree Hanuman Chalisa").containsKey(Feel.DEVOTIONAL)
            d to "Hanuman Chalisa is devotional: $d"
        },
        check("Number text") {
            val s = fixed(3.14159, 2)
            (s == "3.14") to "3.14159 → $s"
        },
    )

    /** Signs in to Spotify's web player anonymously: network, one-time code (HMAC-SHA1), JSON. */
    suspend fun online(): Result {
        val r = SpotifyAuth.fetchAnonymousToken()
        return r.fold(
            onSuccess = { Result("Spotify connection", it.accessToken.isNotBlank(), "got a signed-out token (${it.accessToken.length} chars)") },
            onFailure = { Result("Spotify connection", false, "${it::class.simpleName}: ${it.message}") },
        )
    }
}
