package com.music.aalap.data.recommendation.engine

import com.music.aalap.Log
import com.music.aalap.localUtcOffsetMs
import com.music.aalap.nowMs
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.pow

/**
 * Builds the [TasteProfile] from the database and scores candidates:
 *
 *     finalScore = 0.6·globalScore + 0.2·tasteScore + 0.2·habitScore
 *
 * The profile is rebuilt on its own after new plays (at most once every 30 s), so
 * the taste follows how the app is actually used.
 */
object Personalizer {
    private const val HALF_LIFE_DAYS = 60.0
    private const val REBUILD_MS = 30_000L

    /** Set by each platform at start-up (see [TasteSources]). */
    var sources: TasteSources = NoTasteSources

    @kotlin.concurrent.Volatile private var cached: Triple<String, Long, TasteProfile>? = null

    /** 0..1: how much of a play you heard (1 when unknown, e.g. the play still going). */
    private fun listened(p: RecoDb.Play, s: Song): Double {
        val dur = s.info.durationSec * 1000L
        if (p.listenedMs <= 0 || dur <= 0) return 1.0
        return (p.listenedMs.toDouble() / dur).coerceIn(0.0, 1.0)
    }

    /** Drops the cached profile (a play was just logged, a song liked…). */
    fun invalidate() { cached = null }

    /**
     * Your eras and genres move slowly and need every song's playlist labels, so they're worked
     * out at most every 6 hours, not after each play.
     */
    private data class Slow(val userId: String, val at: Long, val era: Map<Int, Double>, val genre: Map<String, Double>)
    @kotlin.concurrent.Volatile private var slow: Slow? = null
    private const val SLOW_MS = 6 * 3_600_000L
    private const val LABELLED_PLAYS = 600

    private fun erasAndGenres(db: RecoDb, userId: String, plays: List<Pair<String, Affinity.Heard>>, now: Long): Slow {
        slow?.takeIf { it.userId == userId && now - it.at < SLOW_MS }?.let { return it }
        val recent = plays.take(LABELLED_PLAYS)
        val labels = db.tags(recent.map { it.first }.distinct()).mapValues { VibeStore.labelsOf(it.value) }
        val era = recent.mapNotNull { (id, h) -> labels[id]?.era?.let { it to h } }
        val genre = recent.flatMap { (id, h) -> labels[id]?.genres.orEmpty().map { it to h } }
        return Slow(userId, now, if (era.size < MIN_LABELLED) emptyMap() else Affinity.of(era), if (genre.size < MIN_LABELLED) emptyMap() else Affinity.of(genre))
            .also { slow = it }
    }
    private const val MIN_LABELLED = 15
    /** The same plays whose feels are worked out below, so their artists are looked up once. */
    private const val GUESSED_PLAYS = 1500

    /** 0 night (0–5h), 1 morning (6–11h), 2 afternoon (12–17h), 3 evening (18–23h). */
    fun dayPart(ts: Long): Int = (((ts + localUtcOffsetMs(ts)) / 3_600_000L).mod(24L).toInt()) / 6

    fun profile(context: Any?, userId: String = RecoDb.userId(context)): TasteProfile {
        cached?.let { (u, at, p) -> if (u == userId && nowMs() - at < REBUILD_MS) return p }
        val p = runCatching { build(context, userId) }.getOrElse {
            Log.w("Personalizer", "taste build failed: $it"); TasteProfile.EMPTY
        }
        cached = Triple(userId, nowMs(), p)
        return p
    }

    private fun build(context: Any?, userId: String): TasteProfile {
        val db = RecoDb.get(context)
        val now = nowMs()
        val plays = db.plays(userId, limit = 4000)
        val likedApp = runCatching { sources.likedAppIds(context) }.getOrDefault(emptySet())
        val likedDb = db.likedIds(userId)
        val songs = db.songs(plays.map { it.songId }.toSet() + likedDb)
        // The app's like list is the truth (unlikes included); the database just knows the liked songs' details.
        val liked = songs.values.filter { SongBridge.appId(it) in likedApp }.mapTo(HashSet()) { it.id }

        val artist = HashMap<String, Double>()
        val artistPlays = HashMap<String, Int>()
        // Plays and skips fade with age too: an artist you skipped a year ago gets another chance.
        val fadedPlays = HashMap<String, Double>()
        val fadedSkips = HashMap<String, Double>()
        val songAff = HashMap<String, Double>()
        val heardSongs = ArrayList<Pair<String, Affinity.Heard>>(plays.size)
        val langHeard = ArrayList<Pair<String, Affinity.Heard>>(plays.size)
        val langNow = ArrayList<Pair<String, Affinity.Heard>>()
        val langArtist = HashMap<String, HashMap<String, Double>>()
        val langFinished = HashMap<String, Int>()
        // Each song's language once, worked out as the queue does (most songs carry no label from a
        // service, and those used to say nothing about the languages you like).
        val languageOf = HashMap<String, String>()
        val partNow = dayPart(now)
        val partArtist = HashMap<String, Int>()
        var partTotal = 0

        for (p in plays) {
            val s = songs[p.songId] ?: continue
            val keys = SongMatcher.artistKeys(s.artists)
            val main = keys.firstOrNull() ?: continue
            val decay = (0.5).pow((now - p.playedAt) / 86_400_000.0 / HALF_LIFE_DAYS)
            // How much of it you heard: all of it counts fully, half of it about two thirds;
            // a skip in the first 10 seconds says more than one at 25 seconds.
            val heard = listened(p, s)
            val w = TasteProfile.playWeight(p.skipped, p.listenedMs, heard) * decay
            keys.forEachIndexed { i, k -> artist[k] = (artist[k] ?: 0.0) + w * (if (i == 0) 1.0 else 0.6) }
            artistPlays[main] = (artistPlays[main] ?: 0) + 1
            fadedPlays[main] = (fadedPlays[main] ?: 0.0) + decay
            val said = Affinity.Heard(p.skipped, heard, decay)
            heardSongs += p.songId to said
            // Older plays only when a service labels the song: guessing looks its artist up in the database.
            val lang = if (heardSongs.size > GUESSED_PLAYS && s.info.language.isBlank()) "" else
                languageOf.getOrPut(p.songId) { runCatching { VibeStore.language(context, s) }.getOrDefault("") }
            val sameTime = dayPart(p.playedAt) == partNow
            if (lang.isNotBlank()) {
                langHeard += lang to said
                if (sameTime) langNow += lang to said
                if (!p.skipped) langFinished[lang] = (langFinished[lang] ?: 0) + 1
                langArtist.getOrPut(lang) { HashMap() }.let { m -> keys.forEachIndexed { i, k -> m[k] = (m[k] ?: 0.0) + w * (if (i == 0) 1.0 else 0.6) } }
            }
            if (p.skipped) {
                fadedSkips[main] = (fadedSkips[main] ?: 0.0) + decay
            } else {
                songAff[p.songId] = (songAff[p.songId] ?: 0.0) + decay * (0.35 + 0.65 * heard)
                if (sameTime) {
                    partArtist[main] = (partArtist[main] ?: 0) + 1
                    partTotal++
                }
            }
        }
        // Likes, follows and imported favourites lift artists even before they're played much.
        // A like counts a third of what it used to and at most 3 per artist, so a big
        // like list can't outweigh what you actually play.
        val fromLikes = HashMap<String, Double>()
        liked.mapNotNull { songs[it] }.forEach { s ->
            SongMatcher.artistKeys(s.artists).firstOrNull()?.let { fromLikes[it] = minOf(3.0, (fromLikes[it] ?: 0.0) + 0.5) }
        }
        fromLikes.forEach { (k, v) -> artist[k] = (artist[k] ?: 0.0) + v }
        val followed = followedArtistKeys(context)
        followed.forEach { artist[it] = (artist[it] ?: 0.0) + 2.0 }
        // Spotify's own view of your listening: your top artists there.
        sources.topArtists(context).forEachIndexed { i, name ->
            SongMatcher.artistKeys(name).firstOrNull()?.let { artist[it] = (artist[it] ?: 0.0) + 2.5 * (1.0 - i / 80.0) }
        }
        // YouTube Music recent plays count like imported favourites (its subscriptions are follows, below).
        sources.historyArtistCounts(context).forEach { (name, n) ->
            SongMatcher.artistKeys(name).firstOrNull()?.let { artist[it] = (artist[it] ?: 0.0) + minOf(3.0, 0.4 * n) }
        }
        sources.importedArtistCounts(context).forEach { (name, n) ->
            SongMatcher.artistKeys(name).firstOrNull()?.let { artist[it] = (artist[it] ?: 0.0) + minOf(3.0, 0.5 * n) }
        }

        val completed = plays.count { !it.skipped }.coerceAtLeast(1)
        val partShare = partTotal.toDouble() / completed
        val dayPartPref = if (partShare < 0.05) emptyMap() else artistPlays.filter { it.value >= 3 }.mapValues { (a, total) ->
            ((partArtist[a] ?: 0).toDouble() / total / partShare / 2.0).coerceIn(0.0, 1.0)
        }
        val recentCut = now - 3 * 3_600_000L
        val links = ArtistLinks.build(credits = songs.values.map { SongMatcher.artistKeys(it.artists) }, inARow = finishedInARow(plays, songs))
        val labelled = runCatching { erasAndGenres(db, userId, heardSongs, now) }.getOrNull()

        // Feels: which ones you finish and which you skip, overall and at this time of day.
        val vibes = runCatching { VibeStore.vibes(context, plays.take(GUESSED_PLAYS).mapNotNull { songs[it.songId] }.distinctBy { it.id }) }.getOrDefault(emptyMap())
        val finishedFeel = HashMap<Feel, Double>()
        val skippedFeel = HashMap<Feel, Double>()
        val partFeel = HashMap<Feel, Double>()
        var feelPlays = 0
        for (p in plays.take(GUESSED_PLAYS)) {
            val v = vibes[p.songId]?.takeIf { it.known } ?: continue
            val decay = (0.5).pow((now - p.playedAt) / 86_400_000.0 / HALF_LIFE_DAYS)
            feelPlays++
            if (p.skipped) Vibe.addInto(skippedFeel, v.weights, decay * v.confidence)
            else {
                val heard = songs[p.songId]?.let { listened(p, it) } ?: 1.0
                Vibe.addInto(finishedFeel, v.weights, decay * v.confidence * (0.35 + 0.65 * heard))
                if (dayPart(p.playedAt) == partNow) Vibe.addInto(partFeel, v.weights, decay * v.confidence)
            }
        }
        val feelPref = if (feelPlays < 15) emptyMap() else Feel.entries.associateWith { f ->
            val fin = finishedFeel[f] ?: 0.0; val sk = skippedFeel[f] ?: 0.0
            // Finish rate, pulled toward 50% when there's little to go on.
            (fin + 0.5) / (fin + 1.4 * sk + 1.0)
        }.let { m -> val top = m.values.maxOrNull() ?: 1.0; m.mapValues { (it.value / top).coerceIn(0.0, 1.0) } }

        // New vs known: how often you skip songs the first time you hear them, vs songs you know.
        val firstHeard = HashSet<String>()
        var newPlays = 0; var newSkips = 0; var knownPlays = 0; var knownSkips = 0
        for (p in plays.asReversed()) {
            if (firstHeard.add(p.songId)) { newPlays++; if (p.skipped) newSkips++ } else { knownPlays++; if (p.skipped) knownSkips++ }
        }
        val familiarTarget = if (newPlays < 10 || knownPlays < 10) 0.35 else
            (0.35 + 0.8 * (newSkips.toDouble() / newPlays - knownSkips.toDouble() / knownPlays)).coerceIn(0.2, 0.6)
        val profile = TasteProfile(
            artistWeight = TasteProfile.normalise(artist),
            skipRate = artistPlays.filter { it.value >= 3 }.mapValues { (a, _) -> Affinity.skipRate(fadedSkips[a] ?: 0.0, fadedPlays[a] ?: 0.0) },
            songAffinity = TasteProfile.normalise(songAff),
            liked = liked,
            followed = followed,
            language = Affinity.of(langHeard),
            dayPart = dayPartPref,
            playCount = plays.size,
            recentIds = (plays.take(30) + plays.filter { it.playedAt >= recentCut }).mapTo(HashSet()) { it.songId },
            recentSkips = SkipMemory.tiredOf(plays.map { SkipMemory.Heard(it.songId, it.playedAt, it.listenedMs, it.skipped) }, now),
            feelPref = feelPref,
            dayPartFeel = partFeel.values.sum().takeIf { it > 0 }?.let { t -> partFeel.mapValues { it.value / t } }.orEmpty(),
            familiarTarget = familiarTarget,
            heard = plays.filter { !it.skipped }.mapTo(HashSet()) { it.songId },
            rediscover = plays.filter { !it.skipped }.groupBy { it.songId }
                .filter { (_, ps) -> ps.size >= 3 && now - ps.maxOf { it.playedAt } > 45 * 86_400_000L }.keys,
            // A language's own favourites, once you've finished a few songs in it.
            artistByLanguage = langArtist.filterKeys { (langFinished[it] ?: 0) >= 5 }.mapValues { TasteProfile.normalise(it.value) },
            languageNow = if (langNow.size < 15) emptyMap() else Affinity.of(langNow),
            links = links,
            eraPref = labelled?.era.orEmpty(),
            genrePref = labelled?.genre.orEmpty(),
            artistToday = plays.takeWhile { now - it.playedAt < 12 * 3_600_000L }.filter { !it.skipped }
                .mapNotNull { p -> songs[p.songId]?.let { SongMatcher.artistKeys(it.artists).firstOrNull() } }.groupingBy { it }.eachCount(),
        )
        // Snapshot for the user_taste table (and the Profile "Your taste" card).
        runCatching {
            val top = profile.artistWeight.entries.sortedByDescending { it.value }.take(60)
            db.saveArtistWeights(userId, JsonObject(top.associate { it.key to JsonPrimitive(it.value) }).toString())
        }
        return profile
    }

    /** Main artists of songs you finished one after the other (within 30 minutes). [plays] newest first. */
    private fun finishedInARow(plays: List<RecoDb.Play>, songs: Map<String, Song>): List<Pair<String, String>> =
        plays.zipWithNext().mapNotNull { (later, earlier) ->
            if (later.skipped || earlier.skipped || later.playedAt - earlier.playedAt > 30 * 60_000L) return@mapNotNull null
            val a = songs[earlier.songId]?.let { SongMatcher.artistKeys(it.artists).firstOrNull() } ?: return@mapNotNull null
            val b = songs[later.songId]?.let { SongMatcher.artistKeys(it.artists).firstOrNull() } ?: return@mapNotNull null
            if (a == b) null else a to b
        }

    private fun followedArtistKeys(context: Any?): Set<String> {
        val hidden = sources.hiddenArtistNames(context)
        return sources.followedArtistNames(context).mapNotNull { SongMatcher.artistKeys(it).firstOrNull() }.filter { it !in hidden }.toSet()
    }

    /** Scores [candidates] (with their normalised global scores) after [seed]. */
    fun score(
        context: Any?,
        userId: String,
        seed: Song?,
        candidates: List<Pair<Song, Double>>,
        sourcesById: Map<String, Set<Source>> = emptyMap(),
        profile: TasteProfile = profile(context, userId),
    ): List<Scored> {
        val now = nowMs()
        val habits = seed?.let { s -> RecoDb.get(context).transitionsFrom(userId, s.id).associateBy { it.toId } }.orEmpty()
        val vibes = runCatching { VibeStore.vibes(context, candidates.map { it.first }) }.getOrDefault(emptyMap())
        return candidates.map { (song, global) ->
            val taste = profile.taste(song.info, song.id, vibes[song.id], VibeStore.language(context, song))
            val habit = habits[song.id]?.let { TasteProfile.habit(it.count, it.lastAt, now) } ?: 0.0
            Scored(song, global, taste, habit, TasteProfile.final(global, taste, habit, profile.isNew), sourcesById[song.id].orEmpty())
        }
    }

    /** An artist's name as Spotify / YouTube Music / your follows spell it. */
    private fun displayFromServices(context: Any?, key: String): String? =
        (sources.topArtists(context) + sources.serviceArtistNames(context))
            .firstOrNull { SongMatcher.artistKeys(it).firstOrNull() == key }

    /** Finished plays per artist (main credit), most played first, with the name as you see it. */
    fun artistPlayCounts(context: Any?): List<Pair<String, Int>> {
        val userId = RecoDb.userId(context)
        val db = RecoDb.get(context)
        val plays = db.plays(userId, limit = 5000).filter { !it.skipped }
        val songs = db.songs(plays.map { it.songId }.toSet())
        val counts = HashMap<String, Int>()
        val display = HashMap<String, String>()
        plays.forEach { p ->
            val s = songs[p.songId] ?: return@forEach
            val name = s.artists.split(",").firstOrNull()?.trim().orEmpty()
            val key = SongMatcher.artistKeys(name).firstOrNull() ?: return@forEach
            counts[key] = (counts[key] ?: 0) + 1
            if (key !in display) display[key] = name
        }
        return counts.entries.sortedByDescending { it.value }.map { (display[it.key] ?: it.key) to it.value }
    }

    /** Human-readable summary for Profile: top artists, languages, and when you listen. */
    data class Summary(val artists: List<String>, val languages: List<String>, val plays: Int, val skipRate: Double)

    fun summary(context: Any?, topN: Int = 6): Summary {
        val userId = RecoDb.userId(context)
        val p = profile(context, userId)
        val db = RecoDb.get(context)
        val plays = db.plays(userId, limit = 4000)
        val songs = db.songs(plays.map { it.songId }.toSet())
        // Show names as people write them: the most common spelling for each artist key.
        val display = HashMap<String, String>()
        songs.values.forEach { s ->
            s.artists.split(",").map { it.trim() }.forEach { n -> SongMatcher.artistKeys(n).firstOrNull()?.let { if (it !in display) display[it] = n } }
        }
        return Summary(
            artists = p.artistWeight.entries.sortedByDescending { it.value }.take(topN).map { display[it.key] ?: displayFromServices(context, it.key) ?: it.key.replaceFirstChar(Char::titlecase) },
            languages = p.language.entries.sortedByDescending { it.value }.take(3).map { it.key.replaceFirstChar(Char::titlecase) },
            plays = plays.size,
            skipRate = if (plays.isEmpty()) 0.0 else plays.count { it.skipped }.toDouble() / plays.size,
        )
    }
}
