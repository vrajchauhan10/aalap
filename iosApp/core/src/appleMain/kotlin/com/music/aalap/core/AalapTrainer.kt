package com.music.aalap.core

import com.music.aalap.Kv
import com.music.aalap.data.entity.SongsModel
import com.music.aalap.data.preferences.RecoPrefs
import com.music.aalap.data.recommendation.engine.MusicModel
import com.music.aalap.data.recommendation.engine.PlaylistSource
import com.music.aalap.data.recommendation.engine.Personalizer
import com.music.aalap.data.recommendation.engine.RecoDb
import com.music.aalap.data.recommendation.engine.TrainerRules
import com.music.aalap.data.recommendation.engine.VibeStore
import com.music.aalap.nowMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * The iPhone's weekly learning round (Android's `Trainer.maybeRun`): reads mood / era / genre
 * playlists for your languages and teaches the on-device engine what each song feels like. iOS
 * can't wake the app on a schedule, so the app calls [runSlice] when it's open; each call reads a
 * few feeds and remembers where it stopped, and a round that's cut short carries on next time.
 * Rules (feeds, languages, how playlists become labels) are shared in [TrainerRules].
 */
object AalapTrainer {
    private const val WEEK = 7 * 86_400_000L
    @kotlin.concurrent.Volatile private var running = false
    private fun prefs() = Kv.named("reco_trainer")

    private object CoreSource : PlaylistSource {
        override suspend fun categoryPlaylists(query: String, max: Int): List<String> =
            AalapCore.search(query).collections.filter { it.kind == "playlist" }.take(max).map { it.id }
        override suspend fun playlistSongs(id: String, max: Int): List<SongsModel> =
            AalapCore.open(AalapCollection(id, "playlist", "", "", "")).take(max).map { AalapCore.modelOf(it) }
    }

    /** Languages to learn: yours first, then the others Aalap plays (those only on an unmetered network). */
    private fun plan(): Pair<List<String>, List<String>> {
        val chosen = RecoPrefs.languageMix(null).filterValues { it > 0 }.keys
        val played = runCatching { Personalizer.profile(null).language }.getOrDefault(emptyMap())
        val core = TrainerRules.trainLanguages(chosen, played)
        return core to (core + RecoPrefs.LANGUAGES.map { it.first }.filter { it !in core })
    }

    private fun growing(at: Long, unmetered: Boolean) = at > 0 &&
        TrainerRules.growing(runCatching { RecoDb.get().knowledge().songs }.getOrDefault(Int.MAX_VALUE), nowMs() - at, unmetered)

    /** True when a round is due now (a week since the last, or the languages changed). */
    fun isDue(): Boolean {
        val (core, langs) = plan()
        if (core.isEmpty()) return false
        val p = prefs()
        val at = p.getLong("at", 0)
        return p.getString("langs", null) != langs.joinToString(",") + "#v4" || nowMs() - at > WEEK || growing(at, true)
    }

    /**
     * Reads up to [maxFeeds] feeds of the current round. Returns true when more of the round is
     * left (call again), false when it's finished, not due, or has to wait for an unmetered network.
     */
    suspend fun runSlice(unmetered: Boolean, maxFeeds: Int = 5, force: Boolean = false): Boolean {
        if (running) return false
        val (core, langs) = plan()
        if (core.isEmpty()) return false
        val p = prefs()
        val key = langs.joinToString(",") + "#v4"
        val at = p.getLong("at", 0)
        // Still small: learn again soon (on an unmetered network), round after round.
        val grow = growing(at, unmetered)
        val due = force || grow || p.getString("langs", null) != key || nowMs() - at > WEEK
        if (!due) return false
        // The first round (a few MB, once) and a new language run on any network; weekly refreshes wait for Wi-Fi.
        val firstRound = at == 0L || nowMs() - at > 2 * WEEK || runCatching { RecoDb.get().seqCount() == 0 }.getOrDefault(false)
        val newLanguage = p.getString("langs", null)?.substringBefore('#')?.split(',')?.toSet()?.let { old -> langs.any { it !in old } } ?: true
        if (!force && !firstRound && !newLanguage && !unmetered) return false
        running = true
        try {
            var done = if (p.getString("langs", null) == key) p.getLong("done", 0).toInt() else 0
            val all = langs.flatMap { l -> TrainerRules.feeds(l).map { l to it } }
            val db = RecoDb.get()
            var read = 0
            while (done < all.size && read < maxFeeds) {
                val (lang, feed) = all[done]
                // The other languages only on an unmetered network; the round resumes there.
                if (lang !in core && !unmetered) return false
                // Growth rounds read your languages only.
                if (grow && lang !in core) { done++; continue }
                try { TrainerRules.learn(CoreSource, db, lang, feed, unmetered, p.getLong("round", 0).toInt()) } catch (e: CancellationException) { throw e } catch (e: Exception) { /* next feed */ }
                done++; read++
                p.putString("langs", key); p.putLong("done", done.toLong())
                delay(1_500)
            }
            if (done >= all.size) {
                MusicModel.maybeTrain(null, force = true)
                VibeStore.invalidate()
                p.putLong("at", nowMs()); p.putLong("done", 0); p.putString("langs", key)
                // The next round reads the next playlists of each feed.
                p.putLong("round", p.getLong("round", 0) + 1)
                return false
            }
            return true
        } finally { running = false }
    }
}
