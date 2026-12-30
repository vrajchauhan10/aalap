package com.music.aalap.data.recommendation.engine

import com.music.aalap.Log
import com.music.aalap.LruMap
import com.music.aalap.fixed
import com.music.aalap.nowMs
import com.music.aalap.data.entity.SongsModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Works out each song's [Vibe] (feel, energy, style) and language from what the app
 * knows, without any paid audio-analysis service:
 *
 *  1. its title and album words (lofi, remix, bhajan, dard, ishq, workout…),
 *  2. mood playlists it's on (the songs of the Party, Sad, Devotional… stations are
 *     labelled with that feel whenever a station is built, and in the background),
 *  3. the artist's other songs (an artist's usual feel and language),
 *  4. what the world plays right after it (its "up next" lists), which share its feel.
 *
 * Also keeps today's chart songs (Top 50 India, Trending India, Top 50 Global…) as
 * trending. Results are cached in memory; labels persist in the song_tags table.
 */
object VibeStore {
    private const val TAG = "VibeStore"
    const val TREND = "TREND"
    private const val NEIGHBOUR_AGE_MS = 14 * 86_400_000L
    private const val LEARN_EVERY_MS = 3 * 86_400_000L
    private const val CHARTS_EVERY_MS = 20 * 3_600_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val cache = LruMap<String, Vibe>(8000)
    private val languages = LruMap<String, String>(8000)
    private data class ArtistInfo(val feel: Map<Feel, Double>, val mass: Double, val language: String, val at: Long, val audioEnergy: Double? = null,
        /** Share of the artist's labelled songs that are in [language]. */
        val languageShare: Double = 0.0)
    private val artists = LruMap<String, ArtistInfo>(3000)
    @kotlin.concurrent.Volatile private var trending: Pair<Long, Set<String>>? = null

    /** Labels changed (new mood or chart songs): recompute what's cached. */
    fun invalidate() { cache.evictAll(); artists.clear(); trending = null; labelCache.evictAll(); languages.evictAll() }

    /** Forget one song's worked-out feel, labels and language (it was just labelled). */
    fun forget(id: String) { cache.remove(id); labelCache.remove(id); languages.remove(id) }

    // ── a song's own evidence ──────────────────────────────────────────────

    /** A song's words read once (the same songs come up as neighbours of many candidates). */
    private val words = LruMap<String, Map<Feel, Double>>(4_000)

    private fun direct(s: Song, tags: List<RecoDb.Tag>?): Map<Feel, Double> {
        val key = s.title + "\u0000" + s.info.album
        val read = words.get(key) ?: Vibe.lexicon(s.title, s.info.album).also { words.put(key, it) }
        val out = HashMap<Feel, Double>(read)
        tags?.forEach { t ->
            val feel = runCatching { Feel.valueOf(t.tag) }.getOrNull() ?: return@forEach
            out[feel] = minOf(3.0, (out[feel] ?: 0.0) + 1.6 * t.weight)
        }
        return out
    }

    private fun artistInfo(db: RecoDb, key: String): ArtistInfo {
        if (key.isBlank()) return ArtistInfo(emptyMap(), 0.0, "", 0)
        artists.get(key)?.takeIf { nowMs() - it.at < 3_600_000L }?.let { return it }
        val songs = db.songsByArtist(key)
        val tags = db.tags(songs.map { it.id })
        // Share of the artist's songs with each feel as their main one (songs with no
        // evidence count too, so a few strongly labelled songs can't speak for all).
        val count = HashMap<Feel, Double>()
        var withEvidence = 0
        val lang = HashMap<String, Int>()
        songs.forEach { s ->
            val d = direct(s, tags[s.id])
            d.maxByOrNull { it.value }?.takeIf { it.value >= 0.5 }?.let { (f, _) -> count[f] = (count[f] ?: 0.0) + 1; withEvidence++ }
            s.info.language.takeIf { it.isNotBlank() }?.let { LanguageGuess.canon(it) }?.let { lang[it] = (lang[it] ?: 0) + 1 }
        }
        val n = songs.size.coerceAtLeast(1).toDouble()
        val share = count.mapValues { it.value / n }
        // Devotional and instrumental are what an artist does now and then, unless it's mostly what they do.
        val feel = share.mapValues { (f, v) -> if ((f == Feel.DEVOTIONAL || f == Feel.FOCUS) && v < 0.4) v * 0.3 else v }
        // The artist's typical measured energy (when at least two of their songs were measured).
        val measured = db.audio(songs.map { it.id }).values
        val info = ArtistInfo(
            feel = feel,
            mass = withEvidence.toDouble(),
            language = lang.maxByOrNull { it.value }?.key.orEmpty(),
            languageShare = if (lang.isEmpty()) 0.0 else lang.values.max().toDouble() / lang.values.sum(),
            at = nowMs(),
            audioEnergy = measured.takeIf { it.size >= 2 }?.map { it.energy }?.average(),
        )
        artists[key] = info
        return info
    }

    /** Vibes for [songs] (by canonical id). */
    fun vibes(context: Any?, songs: Collection<Song>): Map<String, Vibe> {
        val out = HashMap<String, Vibe>()
        val todo = songs.filter { s -> cache.get(s.id)?.also { out[s.id] = it } == null }.distinctBy { it.id }
        if (todo.isEmpty()) return out
        val db = RecoDb.get(context)
        val tags = db.tags(todo.map { it.id })
        // What the world plays after each song (when its lists were fetched lately).
        val neighbourIds = HashMap<String, List<String>>()
        todo.forEach { s ->
            val ids = Source.entries.flatMap { src -> db.cachedList(s.id, src, NEIGHBOUR_AGE_MS).orEmpty().take(8) }.distinct().take(16)
            if (ids.isNotEmpty()) neighbourIds[s.id] = ids
        }
        val audio = db.audio(todo.map { it.id })
        val nSongs = db.songs(neighbourIds.values.flatten().toSet())
        val nTags = db.tags(nSongs.keys)
        for (s in todo) {
            val raw = HashMap(direct(s, tags[s.id]))
            val key = SongMatcher.artistKeys(s.artists).firstOrNull().orEmpty()
            val a = artistInfo(db, key)
            // The artist's usual feel (shares of their songs), counting more the more of them are known.
            if (a.feel.isNotEmpty()) Vibe.addInto(raw, a.feel, 1.4 * minOf(1.0, a.mass / 5.0))
            neighbourIds[s.id]?.let { ids ->
                val n = HashMap<Feel, Double>()
                var k = 0
                ids.mapNotNull { nSongs[it] }.forEach { ns -> Vibe.addInto(n, direct(ns, nTags[ns.id]), 1.0); k++ }
                // What other apps play right after it is strong evidence once there's enough of it:
                // up to 1.2 with 8 or more known neighbours (was at most 0.7, so one stray gym
                // playlist outvoted sixteen romantic neighbours).
                if (k > 0) Vibe.addInto(raw, n, 0.15 * minOf(k, 8) / k)
            }
            // Measured from the sound: the song's own, else its artist's typical energy.
            val own = audio[s.id]
            // A measured calm song isn't "energetic" because a workout playlist carries it, nor a
            // measured loud one "sad" or "chill".
            own?.let { Vibe.agreeWithSound(raw, it.energy) }
            val v = Vibe.of(raw, Vibe.styles(s.title, s.info.album, s.artists)).withAudio(own?.energy ?: a.audioEnergy, own?.bpm)
            cache.put(s.id, v)
            out[s.id] = v
            // (The language isn't worked out here: a rougher guess saved at this point hid the
            // careful one in [language], so "(Telugu)" in a title lost to its singer's usual Hindi.)
        }
        return out
    }

    fun vibe(context: Any?, song: Song): Vibe = vibes(context, listOf(song))[song.id] ?: Vibe.UNKNOWN

    /**
     * A blind test of how well songs are understood (debug, IO thread): for up to [sample] songs whose
     * mood playlists agree, the mood is worked out again without those labels (from the title, the
     * artist, what plays next to it and its sound) and compared. Returns (songs tested, right).
     */
    fun blindTest(context: Any?, sample: Int = 400): Pair<Int, Int> {
        val db = RecoDb.get(context)
        val moods = Feel.entries.map { it.name }.toSet()
        val ids = Feel.entries.flatMap { db.idsWithTag(it.name, 0L, sample) }.distinct().shuffled(kotlin.random.Random(7)).take(sample)
        val songs = db.songs(ids); val tags = db.tags(ids); val audio = db.audio(ids)
        var tested = 0; var right = 0
        for (id in ids) {
            val s = songs[id] ?: continue
            val own = tags[id].orEmpty()
            val truth = own.filter { it.tag in moods }.maxByOrNull { it.weight }?.takeIf { it.weight >= 0.85 }?.let { Feel.valueOf(it.tag) } ?: continue
            val raw = HashMap(direct(s, own.filter { it.tag !in moods }))
            val a = artistInfo(db, SongMatcher.artistKeys(s.artists).firstOrNull().orEmpty())
            if (a.feel.isNotEmpty()) Vibe.addInto(raw, a.feel, 1.4 * minOf(1.0, a.mass / 5.0))
            val nIds = Source.entries.flatMap { src -> db.cachedList(id, src, NEIGHBOUR_AGE_MS).orEmpty().take(8) }.distinct().take(16)
            val nSongs = db.songs(nIds); val nTags = db.tags(nSongs.keys)
            val n = HashMap<Feel, Double>(); nSongs.values.forEach { ns -> Vibe.addInto(n, direct(ns, nTags[ns.id]), 1.0) }
            if (nSongs.isNotEmpty()) Vibe.addInto(raw, n, 0.15 * minOf(nSongs.size, 8) / nSongs.size)
            audio[id]?.let { Vibe.agreeWithSound(raw, it.energy) }
            val guess = raw.maxByOrNull { it.value }?.key ?: continue
            tested++
            if (guess == truth) right++
        }
        return tested to right
    }

    /** Debug: where a song's feel comes from (its words and labels, its artist, what plays next to it). */
    fun explain(context: Any?, song: Song): String {
        val db = RecoDb.get(context)
        val own = direct(song, db.tags(listOf(song.id))[song.id])
        val a = artistInfo(db, SongMatcher.artistKeys(song.artists).firstOrNull().orEmpty())
        val ids = Source.entries.flatMap { src -> db.cachedList(song.id, src, NEIGHBOUR_AGE_MS).orEmpty().take(8) }.distinct().take(16)
        val ns = db.songs(ids); val nt = db.tags(ns.keys)
        val n = HashMap<Feel, Double>(); ns.values.forEach { Vibe.addInto(n, direct(it, nt[it.id]), 1.0) }
        fun m(x: Map<Feel, Double>) = x.entries.sortedByDescending { it.value }.take(3).joinToString(" ") { "${it.key.label}:" + fixed(it.value, 2) }
        return "own[${m(own)}] tags${db.tags(listOf(song.id))[song.id].orEmpty().map { it.tag + "/" + it.src }} " +
            "artist[${m(a.feel)} known=${a.mass.toInt()}] next(${ns.size})[${m(n)}]"
    }

    /** The song's language (Urdu counts as Hindi), or the best guess ([LanguageGuess.resolve]); "" when unknown. */
    fun language(context: Any?, song: Song): String {
        song.info.language.takeIf { it.isNotBlank() }?.let { return indianTitleWins(LanguageGuess.canon(it), song) }
        languages.get(song.id)?.let { return it }
        val artist = artistInfo(RecoDb.get(context), SongMatcher.artistKeys(song.artists).firstOrNull().orEmpty())
        return LanguageGuess.resolve(song.title, song.info.album, song.artists, artist.language, artist.languageShare) {
            labels(context, song).language // learned from the language playlists it's on (Trainer)
        }
            // English from tags, but the title clearly reads Indian (a bhajan on an English chill
            // playlist): the title wins. Such songs had made a bhajan queue "English".
            .let { indianTitleWins(it, song) }
            .also { languages.put(song.id, it) }
    }

    /** "English" (stored or from tags) for a title that clearly reads Indian (a bhajan): the title wins. */
    private fun indianTitleWins(lang: String, song: Song): String =
        if (lang == "english") guessLanguage(song.title, song.info.album).takeIf { it.isNotBlank() && it != "english" } ?: lang else lang

    /**
     * What the trained playlists say about a song: its era (an index into [EngineGenres.ERAS]), its
     * genres, and a language hint. Falls back to its artist's usual era when the song itself
     * wasn't on an era playlist.
     */
    data class Labels(val era: Int?, val genres: Set<String>, val language: String)

    private val labelCache = LruMap<String, Labels>(4000)

    fun labels(context: Any?, song: Song): Labels {
        labelCache.get(song.id)?.let { return it }
        val db = RecoDb.get(context)
        val own = db.tags(listOf(song.id))[song.id].orEmpty()
        val l = labelsOf(own).let { mine ->
            if (mine.era != null && mine.genres.isNotEmpty()) mine else {
                // The artist's usual era and genres: the most common among their labelled songs.
                val key = SongMatcher.artistKeys(song.artists).firstOrNull().orEmpty()
                val songs = if (key.isBlank()) emptyList() else db.songsByArtist(key).take(60)
                val theirs = db.tags(songs.map { it.id }).values.map { labelsOf(it) }
                val era = mine.era ?: theirs.mapNotNull { it.era }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.takeIf { it.value >= 2 }?.key
                val genres = mine.genres.ifEmpty {
                    val counts = theirs.flatMap { it.genres }.groupingBy { it }.eachCount()
                    counts.filter { it.value >= 2 && it.value * 3 >= theirs.count { t -> t.genres.isNotEmpty() } }.keys
                }
                mine.copy(era = era, genres = genres)
            }
        }
        labelCache.put(song.id, l)
        return l
    }

    /** Era, genres and language from a song's tags. Pure, unit-tested. */
    fun labelsOf(tags: List<RecoDb.Tag>): Labels {
        // A song on a "new this week" playlist is new, whatever older playlist also carries it
        // (decade playlists often slip recent hits in); otherwise the strongest era label.
        val eraTags = tags.filter { it.tag in EngineGenres.ERAS }
        // Several era labels: the newest wins (recent hits get slipped into nostalgia playlists,
        // old songs almost never into new ones).
        val era = eraTags.maxOfOrNull { EngineGenres.ERAS.indexOf(it.tag) }?.takeIf { it >= 0 }
        val genres = tags.filter { it.tag.startsWith("G_") }.mapTo(HashSet()) { it.tag.removePrefix("G_").lowercase() }
        val lang = tags.filter { it.tag.startsWith("LANG_") }.groupBy { it.tag }.maxByOrNull { (_, v) -> v.sumOf { it.weight } }?.key?.removePrefix("LANG_").orEmpty()
        return Labels(era, genres, lang)
    }

    /** Saves a song's measured tempo and energy (from [com.music.aalap.audio.AudioAnalysis]). */
    /** The tempo measured for [song] when it played before (null: not measured yet). IO thread. */
    fun tempoOf(context: Any?, song: SongsModel): Double? = runCatching {
        val db = RecoDb.get(context)
        val id = db.resolve(SongBridge.toCandidate(song)).id
        db.audio(listOf(id))[id]?.bpm
    }.getOrNull()

    /** Whether [song]'s key has been listened for (found or not). IO thread. */
    fun keyTried(context: Any?, song: SongsModel): Boolean = runCatching {
        val db = RecoDb.get(context)
        db.hasKey(db.resolve(SongBridge.toCandidate(song)).id)
    }.getOrDefault(true)

    fun saveAudio(context: Any?, song: SongsModel, r: com.music.aalap.audio.AudioFeatures.Result) {
        scope.launch {
            runCatching {
                val db = RecoDb.get(context)
                val s = db.resolve(SongBridge.toCandidate(song))
                db.putAudio(s.id, r.bpm, r.energy, r.loudnessDb, r.beatStrength)
                // Its key (or -1: listened, no clear key), so songs measured once aren't listened to again.
                db.putKey(s.id, r.key ?: -1)
                cache.remove(s.id)
                SongMatcher.artistKeys(s.artists).firstOrNull()?.let { artists.remove(it) }
                Log.d(TAG, "measured '${s.title}': ${fixed(r.bpm, 0)} bpm, energy ${fixed(r.energy, 2)}")
            }
        }
    }

    fun guessLanguage(title: String, album: String = ""): String = LanguageGuess.of(title, album)

    // ── labels ─────────────────────────────────────────────────────────────

    /** The songs of a mood station ([moodName] = Party, Sad…) carry that feel. */
    fun tagMood(context: Any?, songs: List<SongsModel>, moodName: String) {
        val feel = Vibe.forMoodName(moodName)
        if (songs.isEmpty() || feel.isEmpty()) return
        scope.launch {
            runCatching {
                val db = RecoDb.get(context)
                val cands = songs.map(SongBridge::toCandidate)
                // A cover or instrumental version on a mood playlist can match the original
                // song by title; only label songs whose artist is the playlist track's artist.
                val ids = db.resolveAll(cands).zip(cands).filter { (s, c) -> SongMatcher.artistsOverlap(s.artists, c.artists) }.map { it.first.id }
                feel.forEach { (f, w) -> db.putTags(ids, f.name, "mood", w) }
                invalidate()
                Log.d(TAG, "tagged ${ids.size} songs as $moodName")
            }.onFailure { Log.w(TAG, "tagMood failed: $it") }
        }
    }

    /** Songs on today's charts. */
    fun tagTrending(context: Any?, songs: List<SongsModel>) {
        if (songs.isEmpty()) return
        val db = RecoDb.get(context)
        val ids = db.resolveAll(songs.map(SongBridge::toCandidate)).map { it.id }
        db.putTags(ids, TREND, "chart", 1.0)
        trending = null
    }

    /** Canonical ids of songs on the charts in the last 3 days. */
    fun trendingIds(context: Any?): Set<String> {
        trending?.takeIf { nowMs() - it.first < 10 * 60_000L }?.let { return it.second }
        val ids = runCatching { RecoDb.get(context).idsWithTag(TREND, nowMs() - 3 * 86_400_000L).toSet() }.getOrDefault(emptySet())
        trending = nowMs() to ids
        return ids
    }
}
