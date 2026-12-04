package com.music.aalap.data.recommendation.engine

import android.content.Context
import android.util.Log
import com.music.aalap.data.api.Response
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
 * Runs at most once a week, only on Wi-Fi, one request at a time with pauses: a few minutes of
 * light network work in the background, no work per song.
 */
object Trainer {
    private const val TAG = "Trainer"
    private const val WEEK = 7 * 86_400_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var running = false

    /** What a feed teaches: a feel (Feel name), an era or a genre. */
    data class Feed(val query: String, val tag: String, val kind: String)

    /** Era labels, oldest to newest (the engine moves at most one step at a time). */
    val ERAS = listOf("ERA_5060", "ERA_7080", "ERA_90", "ERA_00", "ERA_10", "ERA_NEW")

    /** Genres strong enough that what follows must share them (rap after rap, ghazal after ghazal). */
    val STRONG_GENRES = setOf("rap", "ghazal", "sufi", "devotional")

    /** Genres that never come into a queue that didn't start with them. */
    val OWN_WORLD = setOf("ghazal", "sufi", "devotional")

    /** A song's genres, with devotional added when that's its main feel (bhajans, stotrams). */
    fun genresOf(labels: Set<String>, vibe: Vibe): Set<String> =
        if (vibe.known && vibe.dominant == Feel.DEVOTIONAL) labels + "devotional" else labels

    /**
     * A remix, lofi, slowed, mashup, cover… of a song. Skipped when learning: the matcher counts it
     * as the original, so "Brown Rang (LoFi Remix)" on a chill playlist made Brown Rang itself
     * "chill", and romantic songs followed a party song. Pure, unit-tested.
     */
    fun isVersion(title: String): Boolean = VERSION.containsMatchIn(title)

    private val VERSION = Regex(
        "(?i)\\b(lo-?fi|slowed|reverb|remix|mashup|mash-up|unplugged|sped ?up|8d|karaoke|instrumental|cover|reprise|" +
            "jhankar|bass ?boosted|nightcore|acoustic version|female version|male version|rewind|unwind|chill mix|lofi mix)\\b",
    )

    /** English: its own decades and genres (the Indian feeds' Bollywood eras and sufi/ghazal don't fit). */
    private fun englishFeeds(): List<Feed> = listOf(
        Feed("romantic english love songs", "ROMANTIC", "mood"),
        Feed("sad english songs", "SAD", "mood"),
        Feed("english party hits", "PARTY", "mood"),
        Feed("workout gym hits", "ENERGETIC", "mood"),
        Feed("happy feel good pop", "HAPPY", "mood"),
        Feed("chill lofi english", "CHILL", "mood"),
        Feed("christian worship gospel", "DEVOTIONAL", "mood"),
        Feed("50s 60s oldies", "ERA_5060", "era"),
        Feed("70s 80s hits", "ERA_7080", "era"),
        Feed("90s hits", "ERA_90", "era"),
        Feed("2000s hits", "ERA_00", "era"),
        Feed("2010s hits", "ERA_10", "era"),
        Feed("new music friday", "ERA_NEW", "era"),
        Feed("hip hop rap hits", "G_RAP", "genre"),
        Feed("edm dance electronic", "G_DANCE", "genre"),
        Feed("pop hits", "G_POP", "genre"),
        Feed("rock classics", "G_ROCK", "genre"),
        Feed("metal", "G_METAL", "genre"),
        Feed("r&b soul", "G_RNB", "genre"),
        Feed("indie alternative", "G_INDIE", "genre"),
        Feed("country hits", "G_COUNTRY", "genre"),
        Feed("acoustic covers chill", "G_ACOUSTIC", "genre"),
    )

    /** The feeds for one language. Pure, unit-tested. */
    fun feeds(lang: String): List<Feed> {
        val l = lang.lowercase()
        if (l == "english") return englishFeeds()
        val film = if (l == "hindi") "bollywood" else l
        return listOf(
            Feed("romantic $l songs", "ROMANTIC", "mood"),
            Feed("sad $l songs", "SAD", "mood"),
            Feed("party $l songs", "PARTY", "mood"),
            Feed("$l gym workout", "ENERGETIC", "mood"),
            Feed("happy $l songs", "HAPPY", "mood"),
            Feed("$l lofi chill", "CHILL", "mood"),
            Feed("$l devotional", "DEVOTIONAL", "mood"),
            Feed("50s 60s old $film classics", "ERA_5060", "era"),
            Feed("70s 80s $film songs", "ERA_7080", "era"),
            Feed("90s $film songs", "ERA_90", "era"),
            Feed("2000s $film songs", "ERA_00", "era"),
            Feed("2010s $film songs", "ERA_10", "era"),
            Feed("new $l songs this week", "ERA_NEW", "era"),
            Feed("$l rap hip hop", "G_RAP", "genre"),
            Feed("$l sufi qawwali", "G_SUFI", "genre"),
            Feed("$l ghazal", "G_GHAZAL", "genre"),
            Feed("$l indie", "G_INDIE", "genre"),
            Feed("$l folk", "G_FOLK", "genre"),
            Feed("$l dance edm remix", "G_DANCE", "genre"),
            Feed("$l pop hits", "G_POP", "genre"),
            Feed("$l unplugged acoustic", "G_ACOUSTIC", "genre"),
        ) + extraFeeds(l)
    }

    /** What each language is known for: its devotional songs, dance forms and rap. */
    private fun extraFeeds(l: String): List<Feed> = when (l) {
        "hindi" -> listOf(Feed("bhajan", "DEVOTIONAL", "mood"), Feed("aarti", "G_DEVOTIONAL", "genre"), Feed("desi hip hop", "G_RAP", "genre"))
        "gujarati" -> listOf(Feed("garba", "PARTY", "mood"), Feed("garba dandiya", "G_DANCE", "genre"), Feed("gujarati bhajan", "G_DEVOTIONAL", "genre"))
        "punjabi" -> listOf(Feed("bhangra", "G_DANCE", "genre"), Feed("gurbani shabad", "G_DEVOTIONAL", "genre"))
        "marathi" -> listOf(Feed("lavani", "G_FOLK", "genre"), Feed("marathi bhaktigeet", "G_DEVOTIONAL", "genre"))
        "tamil" -> listOf(Feed("tamil kuthu", "PARTY", "mood"), Feed("tamil bhakti", "G_DEVOTIONAL", "genre"))
        "telugu" -> listOf(Feed("telugu mass songs", "PARTY", "mood"), Feed("telugu bhakti", "G_DEVOTIONAL", "genre"))
        "bengali" -> listOf(Feed("rabindra sangeet", "G_FOLK", "genre"), Feed("baul", "G_FOLK", "genre"))
        else -> emptyList()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("reco_trainer", Context.MODE_PRIVATE)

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
        val due = force || p.getString("langs", null) != key || System.currentTimeMillis() - p.getLong("at", 0) > WEEK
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
                    // Weekly refreshes stop when Wi-Fi goes; a first round or a new language carries on
                    // (it used to stop here at once on mobile data, so a new language was never learned).
                    if (!force && !firstRound && !newLanguage && !com.music.aalap.data.preferences.OfflineState.unmetered) break
                    // The other languages only on Wi-Fi; the round resumes there next time.
                    if (pair.first !in core && !com.music.aalap.data.preferences.OfflineState.unmetered) break
                    val (lang, feed) = pair
                    runCatching { learn(api, db, lang, feed) }.onFailure { Log.w(TAG, "${feed.query}: $it") }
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
                    p.edit().putLong("at", System.currentTimeMillis()).putInt("done", 0).putString("langs", key).apply()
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

    /**
     * The languages to learn: the ones you picked (and those you started queues in), plus any you
     * play for at least 3% of your listening (at most 5 in all, those first). Pure, unit-tested.
     */
    fun trainLanguages(chosen: Collection<String>, played: Map<String, Double>): List<String> {
        val norm = { l: String -> l.lowercase().trim().let { if (it == "urdu") "hindi" else it } }
        val total = played.values.filter { it > 0 }.sum()
        val extra = if (total <= 0) emptyList() else played.entries
            .filter { it.key.isNotBlank() && it.value / total >= 0.03 }
            .sortedByDescending { it.value }.map { norm(it.key) }
        return (chosen.map(norm).sorted() + extra).distinct().take(5)
    }

    private suspend fun learn(api: com.music.aalap.data.api.Api, db: RecoDb, lang: String, feed: Feed) {
        val playlists = api.getCategoryPlaylists(feed.query).toList()
            .filterIsInstance<Response.Success<List<com.music.aalap.data.entity.LibraryEntry>>>().lastOrNull()?.data.orEmpty()
            .take(if (com.music.aalap.data.preferences.OfflineState.unmetered) 6 else 4) // more on Wi-Fi
        var n = 0
        for (pl in playlists) {
            val songs = api.getPlaylistSongs(pl.spotifyId).toList()
                .filterIsInstance<Response.Success<List<com.music.aalap.data.entity.SongsModel>>>().firstOrNull()?.data.orEmpty().take(80)
            if (songs.isEmpty()) continue
            val cands = songs.filterNot { isVersion(it.title) || isVersion(it.album) }.map(SongBridge::toCandidate)
            // Covers and karaoke versions match the original by title: only the playlist's own artists' songs count.
            val ids = db.resolveAll(cands).zip(cands).filter { (s, c) -> SongMatcher.artistsOverlap(s.artists, c.artists) }.map { it.first.id }
            // The playlist, in order, is also a sentence the music model learns from.
            db.putSeq("pl:${pl.spotifyId}", ids)
            // The first playlist is the clearest example; the second still counts, a bit less.
            val w = if (n == 0) 1.0 else 0.8
            db.putTags(ids, feed.tag, feed.kind, w)
            // A Hindi mood playlist mostly holds Hindi songs: a language hint for songs nothing else places.
            // English playlists (chill, workout, acoustic) often hold Indian songs: those aren't tagged English.
            val langIds = if (lang != "english") ids else db.resolveAll(cands).zip(cands)
                .filter { (s, c) -> SongMatcher.artistsOverlap(s.artists, c.artists) && LanguageGuess.of(c.title, c.album).let { g -> g.isBlank() || g == "english" } }
                .map { it.first.id }
            db.putTags(langIds, "LANG_$lang", "lang", 0.6)
            n++
            delay(600)
        }
    }
}
