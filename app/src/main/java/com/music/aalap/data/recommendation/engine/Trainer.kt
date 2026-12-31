package com.music.aalap.data.recommendation.engine

import android.content.Context
import android.util.Log
import com.music.aalap.data.api.Response
import com.music.aalap.data.entity.SongsModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch

/**
 * Teaches the engine what each song is, from what people put together: for each of your
 * languages it reads playlists named for a mood ("romantic hindi songs"), an era ("90s
 * bollywood") or a genre ("desi hip hop"), and labels every song on them. A song on several
 * playlists gets each label, so "romantic" and "90s" and "sufi" add up into one picture.
 * Labels also say the song's language, for songs whose language nothing else told.
 *
 * Runs once a week, only on Wi-Fi, one request at a time with pauses, no work per song. While it
 * knows fewer than [TrainerRules.GROW_TARGET] songs a round can come every 6 hours on Wi-Fi (your
 * languages only), each reading new playlists, until it does.
 */
object Trainer {
    private const val TAG = "Trainer"
    private const val WEEK = 7 * 86_400_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var running = false


    /** Era labels, oldest to newest (the engine moves at most one step at a time). */
    val ERAS get() = EngineGenres.ERAS

    /** Genres strong enough that what follows must share them (rap after rap, ghazal after ghazal). */
    val STRONG_GENRES get() = EngineGenres.STRONG_GENRES

    /** Genres that never come into a queue that didn't start with them. */
    val OWN_WORLD get() = EngineGenres.OWN_WORLD

    /** A song's genres, with devotional added when that's its main feel (bhajans, stotrams). */
    fun genresOf(labels: Set<String>, vibe: Vibe): Set<String> = EngineGenres.genresOf(labels, vibe)

    /**
     * A remix, lofi, slowed, mashup, cover… of a song. Skipped when learning: the matcher counts it
     * as the original, so "Brown Rang (LoFi Remix)" on a chill playlist made Brown Rang itself
     * "chill", and romantic songs followed a party song. Pure, unit-tested.
     */
    fun isVersion(title: String): Boolean = EngineGenres.isVersion(title)

    /** The feeds for one language. Pure, unit-tested (in [TrainerRules]). */
    fun feeds(lang: String): List<TrainerFeed> = TrainerRules.feeds(lang)

    private fun prefs(c: Context) = c.getSharedPreferences("reco_trainer", Context.MODE_PRIVATE)

    // When rounds run. They started 30 s after the app opened, right when Home was being made and
    // you were picking a song; after a few days away one was always due, and its playlist reads and
    // database writes held both up (Quick picks took minutes, songs too). Now: when you leave the
    // app (music keeps it running), or once it's been open a few minutes; a round already going
    // pauses for the first minutes after you come back.
    @Volatile private var openedAt = 0L
    private const val QUIET_AFTER_OPEN_MS = 3 * 60_000L
    private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private var pending: Runnable? = null

    private fun later(ms: Long, run: () -> Unit) {
        pending?.let(main::removeCallbacks)
        pending = Runnable { runCatching(run) }.also { main.postDelayed(it, ms) }
    }

    fun appOpened(context: Context) {
        openedAt = android.os.SystemClock.elapsedRealtime()
        later(QUIET_AFTER_OPEN_MS) { maybeRun(context) }
    }

    fun appLeft(context: Context) = later(20_000) { maybeRun(context) }

    /** On screen and only just opened: wait. */
    private fun busyMoment() = com.music.aalap.ui.theme.ScreenState.onScreen &&
        android.os.SystemClock.elapsedRealtime() - openedAt < QUIET_AFTER_OPEN_MS

    /** Starts a round when one is due (a week since the last, or your languages changed) and on Wi-Fi. */
    fun maybeRun(context: Context, force: Boolean = false) {
        val c = context.applicationContext
        // The music model retrains on its own schedule (daily, with enough new listening).
        MusicModel.maybeTrain(c)
        val chosen = com.music.aalap.data.preferences.RecoPrefs.languageMix(c).filterValues { it > 0 }.keys
        if (chosen.isEmpty() || running) return
        // Also every language you actually play (Punjabi songs you start, English…): they were never
        // learned when only Hindi was picked, so a Punjabi party song had no genre or mood of its own.
        val played = runCatching { Personalizer.profile(c).language }.getOrDefault(emptyMap())
        val p = prefs(c)
        // Yours first (any network), then every other language Aalap plays (on Wi-Fi only), so a
        // Gujarati or Tamil song you start one day already has its moods, eras and genres.
        val core = trainLanguages(chosen + p.getStringSet("asked", emptySet()).orEmpty(), played)
        val langs = core + com.music.aalap.data.preferences.RecoPrefs.LANGUAGES.map { it.first }.filter { it !in core }
        // v3: versions (remix, lofi…) no longer teach their original. Everything is learned again;
        // the labels from before stay until that round ends, then the ones it didn't confirm go
        // (clearing first left a gap where only the first feed's mood, romantic, was known).
        if (p.getInt("version", 2) < 3) {
            p.edit().putInt("version", 3).putLong("purge_before", System.currentTimeMillis()).putLong("at", 0L).putInt("done", 0).remove("langs").apply()
        }
        // v4: playlists are also kept as sentences for the music model.
        val key = langs.joinToString(",") + "#v4"
        val since = System.currentTimeMillis() - p.getLong("at", 0)
        // Still small: learn again soon (on Wi-Fi), round after round, until it knows enough songs.
        val grow = p.getLong("at", 0) > 0 && TrainerRules.growing(
            runCatching { RecoDb.get(c).knowledge().songs }.getOrDefault(Int.MAX_VALUE), since, com.music.aalap.data.preferences.OfflineState.unmetered)
        val due = force || grow || p.getString("langs", null) != key || since > WEEK
        if (!due) return
        // The first round runs on any network (a few MB, once): without it nothing knows its era or
        // genre. Weekly refreshes wait for Wi-Fi.
        // Two weeks without a refresh (you're rarely on Wi-Fi): it runs on mobile data too, so new
        // songs keep getting their labels by themselves.
        val firstRound = p.getLong("at", 0) == 0L || System.currentTimeMillis() - p.getLong("at", 0) > 2 * WEEK ||
            // The music model has no playlists to learn from yet (first run after this update).
            runCatching { RecoDb.get(c).seqCount() == 0 }.getOrDefault(false)
        // A language you just turned on runs at once too: until it has a round, none of its songs
        // know their era, so they can't join a mixed queue for long.
        val newLanguage = p.getString("langs", null)?.substringBefore('#')?.split(',')?.toSet()?.let { old -> langs.any { it !in old } } ?: true
        if (!force && !firstRound && !newLanguage && !com.music.aalap.data.preferences.OfflineState.unmetered) { Log.d(TAG, "waiting for Wi-Fi"); return }
        running = true
        Log.d(TAG, "round starting: ${langs.joinToString()}")
        scope.launch {
            try {
                // Resumes where it stopped if the app closed midway.
                var done = if (p.getString("langs", null) == key) p.getInt("done", 0) else 0
                val all = langs.flatMap { l -> feeds(l).map { l to it } }
                val api = com.music.aalap.data.api.Api(c)
                val db = RecoDb.get(c)
                for ((i, pair) in all.withIndex()) {
                    if (i < done) continue
                    // You came back to the app: Home and your songs first.
                    if (!force) while (busyMoment()) delay(15_000)
                    // Weekly refreshes stop when Wi-Fi goes; a first round or a new language carries on
                    // (it used to stop here at once on mobile data, so a new language was never learned).
                    if (!force && !firstRound && !newLanguage && !com.music.aalap.data.preferences.OfflineState.unmetered) break
                    // The other languages only on Wi-Fi; the round resumes there next time.
                    if (pair.first !in core && !com.music.aalap.data.preferences.OfflineState.unmetered) break
                    // Growth rounds read your languages only: the others get their weekly round.
                    if (grow && pair.first !in core) { done = i + 1; continue }
                    val (lang, feed) = pair
                    runCatching { learn(api, db, lang, feed, p.getInt("round", 0)) }.onFailure { Log.w(TAG, "${feed.query}: $it") }
                    done = i + 1
                    p.edit().putString("langs", key).putInt("done", done).apply()
                    delay(1_500)
                }
                if (done >= all.size) {
                    // New playlists read: the music model learns them now.
                    MusicModel.maybeTrain(c, force = true)
                    p.getLong("purge_before", 0L).takeIf { it > 0 }?.let { before ->
                        runCatching { db.clearLearnedTagsBefore(before) }
                        p.edit().remove("purge_before").apply()
                    }
                    // The next round reads the next playlists of each feed.
                    p.edit().putLong("at", System.currentTimeMillis()).putInt("done", 0).putString("langs", key)
                        .putInt("round", p.getInt("round", 0) + 1).apply()
                    VibeStore.invalidate()
                    Log.d(TAG, "round done: ${all.size} feeds in ${langs.joinToString()}")
                }
            } finally { running = false }
        }
    }

    /**
     * A queue started in [lang]: learn it too if it isn't learned yet (kept, at most 3 such
     * languages, newest kept). Starts a round when this adds a language.
     */
    fun requestLanguage(context: Context, lang: String) {
        val c = context.applicationContext
        val l = lang.lowercase().trim().let { if (it == "urdu") "hindi" else it }
        if (l.isBlank()) return
        val p = prefs(c)
        val trained = p.getString("langs", null)?.substringBefore('#')?.split(',')?.toSet().orEmpty()
        if (l in trained) return
        val asked = (p.getStringSet("asked", emptySet()).orEmpty().toList().filter { it != l } + l).takeLast(3).toSet()
        p.edit().putStringSet("asked", asked).apply()
        maybeRun(c)
    }

    /** The languages to learn (see [TrainerRules.trainLanguages]). */
    fun trainLanguages(chosen: Collection<String>, played: Map<String, Double>): List<String> = TrainerRules.trainLanguages(chosen, played)

    /** Android's playlists: the app's Spotify-backed `Api`. */
    private class ApiPlaylists(val api: com.music.aalap.data.api.Api) : PlaylistSource {
        override suspend fun categoryPlaylists(query: String, max: Int): List<String> =
            api.getCategoryPlaylists(query).toList()
                .filterIsInstance<Response.Success<List<com.music.aalap.data.entity.LibraryEntry>>>().lastOrNull()?.data.orEmpty()
                .take(max).map { it.spotifyId }
        override suspend fun playlistSongs(id: String, max: Int): List<SongsModel> =
            api.getPlaylistSongs(id).toList()
                .filterIsInstance<Response.Success<List<SongsModel>>>().firstOrNull()?.data.orEmpty().take(max)
    }

    private suspend fun learn(api: com.music.aalap.data.api.Api, db: RecoDb, lang: String, feed: TrainerFeed, round: Int) =
        TrainerRules.learn(ApiPlaylists(api), db, lang, feed, com.music.aalap.data.preferences.OfflineState.unmetered, round)
}
