package com.music.aalap.data.recommendation.engine

import com.music.aalap.Log
import com.music.aalap.Lock
import com.music.aalap.Kv
import com.music.aalap.fmt
import com.music.aalap.nowMs
import kotlin.math.pow
import com.music.aalap.data.entity.SongsModel
import com.music.aalap.data.recommendation.engine.sources.NextSongSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random

/**
 * Builds the "up next" queue by chaining global listening behaviour:
 *
 *  1. RESOLVE the seed to its canonical song.
 *  2. FETCH each source's "played next" list in parallel (800 ms each for the first
 *     song; 4 s for songs 2…N, which build in the background), cached 24 h.
 *  3. NORMALIZE + DEDUPE every result to canonical ids.
 *  4. FUSE with Reciprocal Rank Fusion ([Fusion]).
 *  5. PERSONALIZE: 0.6·global + 0.2·taste + 0.2·habit ([Personalizer]).
 *  6. DIVERSIFY: no artist twice in a row, nothing recent or recently skipped, sampled
 *     from the top 5 ([Diversifier]).
 *  7. CHAIN: the pick becomes the next seed, until the queue has [DEFAULT_LENGTH] songs.
 *
 * Songs are emitted one by one, so the first is ready as soon as it's picked; the next
 * seed's sources start loading right away. A slow or failing source never blocks:
 * whatever it returns later still lands in the cache for next time.
 *
 * Fallbacks when no source answers: the listener's own transitions after the seed,
 * then the seed artist's top tracks.
 */
object QueueEngine {
    private const val TAG = "QueueEngine"
    // Ten ahead: a song started from search showed only five upcoming songs.
    const val DEFAULT_LENGTH = 10
    const val SOURCE_TIMEOUT_MS = 800L
    /** For the very first pick of a cold seed only: the song is already playing, so wait a bit longer before falling back. */
    const val FIRST_PICK_GRACE_MS = 2_500L
    const val CACHE_TTL_MS = 24 * 3_600_000L
    /**
     * Songs 2…N are built in the background while music plays (nothing waits on them),
     * so each source gets longer there: a source that answers in 2 s beats a fallback.
     */
    const val BACKGROUND_TIMEOUT_MS = 4_000L
    /** How many fused candidates per step go on to personalisation. */
    const val CANDIDATE_POOL = 40

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val inflightLock = Lock()
    private val inflight = HashMap<String, Deferred<List<String>?>>()

    fun sources(context: Any?): List<NextSongSource> = Engine.host.sources(context).filter { it.enabled }

    data class QueueItem(val scored: Scored, val via: String)

    // ── 2 + 3: fetch, normalise, cache ──────────────────────────────────────

    /** One network fetch per (seed, source) at a time; the result is cached even if nobody waits for it. */
    private fun fetchJob(context: Any?, seed: Song, src: NextSongSource): Deferred<List<String>?> {
        val key = "${seed.id}|${src.source}"
        inflightLock.withLock { inflight[key] }?.let { return it }
        val job = scope.async(start = CoroutineStart.LAZY) {
            try {
                RecoTrace.log("  ↳ asking ${src.source} for songs after '${seed.title}'…")
                val res = src.getNextSongs(seed)
                val db = RecoDb.get(context)
                res.seedUpdate?.let { db.enrich(seed.id, it) }
                val ids = db.resolveAll(res.ranked).map { it.id }.filter { it != seed.id }.distinct()
                if (ids.isNotEmpty()) db.putList(seed.id, src.source, ids)
                Log.d(TAG, "${src.source} after '${seed.title}': ${ids.size}")
                ids
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "${src.source} failed for '${seed.title}': $e")
                null
            } finally {
                inflightLock.withLock { inflight.remove(key) }
            }
        }
        val existing = inflightLock.withLock { inflight[key] ?: run { inflight[key] = job; null } }
        if (existing != null) { job.cancel(); return existing }
        job.start()
        return job
    }

    /** Every source's ranked canonical ids for [seed]: cached, or fetched within [timeoutMs]. */
    suspend fun ranked(context: Any?, seed: Song, timeoutMs: Long = SOURCE_TIMEOUT_MS): Map<Source, List<String>> = coroutineScope {
        val db = RecoDb.get(context)
        sources(context).map { src ->
            async {
                val list = db.cachedList(seed.id, src.source, CACHE_TTL_MS)
                    ?: withTimeoutOrNull(timeoutMs) { fetchJob(context, seed, src).await() }
                src.source to list
            }
        }.awaitAll().mapNotNull { (s, l) -> l?.takeIf { it.isNotEmpty() }?.let { s to it } }.toMap()
    }

    /** Starts loading [seed]'s sources in the background (no waiting). */
    fun prefetch(context: Any?, seed: Song) {
        val db = RecoDb.get(context)
        sources(context).forEach { src -> if (db.cachedList(seed.id, src.source, CACHE_TTL_MS) == null) fetchJob(context, seed, src) }
    }

    // ── 4 + 5: fuse and personalise ─────────────────────────────────────────

    suspend fun scoredAfter(
        context: Any?,
        userId: String,
        seed: Song,
        timeoutMs: Long = SOURCE_TIMEOUT_MS,
        graceMs: Long = 0,
    ): List<Scored> {
        var ranked = ranked(context, seed, timeoutMs)
        if (ranked.isEmpty() && graceMs > 0) ranked = ranked(context, seed, graceMs)
        // Only the strongest global candidates are re-ranked, so taste can reorder them but
        // can't pull in a song the world rarely plays after this one.
        val fused = Fusion.fuse(ranked).take(CANDIDATE_POOL)
        val top = fused.firstOrNull()?.score?.takeIf { it > 0 } ?: 1.0
        val db = RecoDb.get(context)
        if (RecoTrace.on) {
            val all = db.songs(ranked.values.flatMap { it.take(6) } + fused.take(8).map { it.id })
            RecoTrace.log("  SOURCES (what each service plays after '${seed.title}'):")
            for ((src, ids) in ranked) RecoTrace.log("    $src → ${ids.size} songs\n" + RecoTrace.songs(ids.mapNotNull { all[it] }))
            if (ranked.isEmpty()) RecoTrace.log("    (no source answered in time)")
            RecoTrace.log("  FUSION (rank fusion: a song high on several lists rises; top 8 of ${fused.size}):")
            fused.take(8).forEachIndexed { i, f ->
                RecoTrace.log("    ${i + 1}. ${all[f.id]?.title ?: f.id}  " + "rrf=%.4f  from %s".fmt(f.score, f.sources.joinToString("+")))
            }
        }
        // The listener's own habits after this seed join the pool even if no source suggested them.
        val habitIds = db.transitionsFrom(userId, seed.id).map { it.toId }
        val songs = db.songs(fused.map { it.id } + habitIds)
        val fusedIds = fused.mapTo(HashSet()) { it.id }
        val pairs = fused.mapNotNull { f -> songs[f.id]?.let { it to f.score / top } } +
            habitIds.filter { it !in fusedIds }.mapNotNull { id -> songs[id]?.let { it to 0.0 } }
        val scored = Personalizer.score(context, userId, seed, pairs, fused.associate { it.id to it.sources })
            .sortedByDescending { it.final }
        if (RecoTrace.on) {
            RecoTrace.log("  PERSONAL (final = 0.6·global + 0.2·your taste + 0.2·your habit; top 8):")
            scored.take(8).forEachIndexed { i, s ->
                RecoTrace.log("    ${i + 1}. ${s.song.title} — ${s.song.artists.substringBefore(",")}  " + "global %.2f  taste %.2f  habit %.2f  → %.3f".fmt(s.global, s.taste, s.habit, s.final))
            }
        }
        return scored
    }

    // ── 6 + 7: diversify and chain ──────────────────────────────────────────

    /**
     * build_queue: the next [length] songs after [seed], chained. [excludeAppIds] are
     * songs already in the player's queue.
     */
    fun buildQueue(
        context: Any?,
        seed: SongsModel,
        length: Int = DEFAULT_LENGTH,
        excludeAppIds: Set<Int> = emptySet(),
        userId: String = RecoDb.userId(context),
    ): Flow<QueueItem> = flow {
        ensureImported(context)
        val seedSong = RecoDb.get(context).resolve(SongBridge.toCandidate(seed))
        chain(context, userId, seedSong, length, excludeAppIds) { emit(it) }
    }.flowOn(Dispatchers.Default)

    /** The same queue as app songs, for the player. */
    fun queueSongs(context: Any?, seed: SongsModel, length: Int = DEFAULT_LENGTH, excludeAppIds: Set<Int> = emptySet()): Flow<SongsModel> =
        buildQueue(context, seed, length, excludeAppIds + seed.id).map {
            SongBridge.toSongsModel(it.scored.song).also { m -> com.music.aalap.data.recommendation.PlayContext.markAuto(m.id) }
        }

    /**
     * The listening session right now: the song you chose ([anchor], counts most), then
     * what you played in the last stretch of listening (finished songs count, skipped
     * ones count against their feel), newest first.
     */
    private fun buildSession(context: Any?, userId: String, seed: Song, anchor: Song?): MutableList<SessionSong> {
        val db = RecoDb.get(context)
        val now = nowMs()
        val plays = db.plays(userId, sinceMs = now - 3 * 3_600_000L, limit = 15)
        val stretch = ArrayList<RecoDb.Play>()
        var last = now
        for (p in plays) { if (last - p.playedAt > 30 * 60_000L) break; stretch += p; last = p.playedAt }
        val songs = db.songs(stretch.map { it.songId } + listOfNotNull(anchor?.id, seed.id))
        val vibes = VibeStore.vibes(context, songs.values)
        val out = ArrayList<SessionSong>()
        fun add(song: Song, w: Double) = out.add(SessionSong(song.id, song.artists, vibes[song.id] ?: Vibe.UNKNOWN, VibeStore.language(context, song), w))
        anchor?.let { add(it, 1.2) }
        stretch.forEachIndexed { i, p ->
            if (p.songId == anchor?.id) return@forEachIndexed
            val s = songs[p.songId] ?: return@forEachIndexed
            val base = 0.85.pow(i.toDouble())
            // The newest play is still going (not finished or skipped yet).
            add(s, if (i == 0 && !p.skipped) 0.8 else if (p.skipped) -0.9 * base else 0.8 * base)
        }
        if (out.none { it.id == seed.id }) songs[seed.id]?.let { add(it, if (anchor == null) 1.0 else 0.6) }
        // "More / less like this" from the last two hours turn the session toward or away.
        com.music.aalap.data.recommendation.PlayContext.nudges().forEach { (model, w) ->
            val s = db.resolve(SongBridge.toCandidate(model))
            out.add(SessionSong(s.id, s.artists, VibeStore.vibe(context, s), VibeStore.language(context, s), w))
        }
        return out
    }

    /** 0..1 per song: how high it comes after the session's songs together (cached lists only, no waiting). */
    private fun sessionRanks(context: Any?, seeds: List<Pair<String, Double>>): Map<String, Double> {
        val db = RecoDb.get(context)
        val total = HashMap<String, Double>()
        var weights = 0.0
        for ((id, w) in seeds) {
            val ranked = Source.entries.mapNotNull { src -> db.cachedList(id, src, CACHE_TTL_MS)?.takeIf { it.isNotEmpty() }?.let { src to it } }.toMap()
            if (ranked.isEmpty()) continue
            val fused = Fusion.fuse(ranked)
            val top = fused.firstOrNull()?.score?.takeIf { it > 0 } ?: continue
            fused.forEach { total[it.id] = (total[it.id] ?: 0.0) + w * it.score / top }
            weights += w
        }
        return if (weights == 0.0) emptyMap() else total.mapValues { it.value / weights }
    }

    suspend fun chain(
        context: Any?,
        userId: String,
        seed: Song,
        length: Int,
        excludeAppIds: Set<Int>,
        onPick: suspend (QueueItem) -> Unit,
    ) {
        val profile = Personalizer.profile(context, userId)
        Engine.host.learnInBackground(context)
        val db = RecoDb.get(context)
        val now = nowMs()
        val excluded = HashSet<String>(profile.recentIds + profile.recentSkips)
        excluded += seed.id
        // Nothing you played in the last 4 days comes back by itself (you can still play it yourself):
        // the world has plenty of songs of the same pace and feel to choose from.
        runCatching {
            db.plays(userId, sinceMs = now - NO_REPEAT_MS, limit = 3000).forEach { excluded += it.songId }
        }

        // The song you chose, while it's still this queue's (you haven't started something else).
        val play = com.music.aalap.data.recommendation.PlayContext.current
        val anchorModel = play.anchor?.takeIf { it.id in excludeAppIds && now - play.at < 4 * 3_600_000L }
        val anchor = anchorModel?.let { db.resolve(SongBridge.toCandidate(it)) }
        val pool = if (anchorModel != null) play.pool.filter { it.id !in excludeAppIds } else emptyList()
        val poolSongs = if (pool.isEmpty()) emptyList() else db.resolveAll(pool.map(SongBridge::toCandidate))
        val poolIds = poolSongs.mapTo(HashSet()) { it.id }

        // Offline: only your downloads can play, so they are the candidates, picked with the same
        // session, pace, language and taste rules (it used to wait on sources that can't answer,
        // then fall back to songs that weren't downloaded and got skipped).
        val offline = Engine.host.isOffline()
        val offlineSongs = if (!offline) emptyList() else runCatching {
            db.resolveAll(Engine.host.downloadedSongs(context).map { SongBridge.toCandidate(it) })
        }.getOrDefault(emptyList())
        val offlineIds = offlineSongs.mapTo(HashSet()) { it.id }

        val sessionSongs = buildSession(context, userId, seed, anchor)
        val trending = VibeStore.trendingIds(context)
        val favouriteIds = profile.songAffinity.entries.sortedByDescending { it.value }.take(40).map { it.key }
        var state = PickState(
            recentArtists = sessionSongs.mapNotNull { SongMatcher.artistKeys(it.artists).firstOrNull() },
            lastVibe = sessionSongs.firstOrNull { it.id == seed.id }?.vibe ?: VibeStore.vibe(context, seed),
        )
        // Your settings: the discovery dial and the language mix; and your feedback.
        val dial = com.music.aalap.data.preferences.RecoPrefs.discovery(context)
        val feedback = Feedback.snapshot(context, userId)
        val targets = Targets(
            familiar = if (profile.isNew) 0.0 else dial.familiar ?: profile.familiarTarget,
            maxLiked = 0.35,
            fromList = if (poolSongs.isNotEmpty()) 0.35 else 0.0,
            rediscover = if (dial == com.music.aalap.data.preferences.RecoPrefs.Discovery.SURPRISE) 0.05 else 0.1,
            surprise = if (profile.isNew) 0.0 else dial.surprise,
            languageMix = com.music.aalap.data.preferences.RecoPrefs.languageMix(context).takeIf {
                com.music.aalap.data.preferences.RecoPrefs.mixing(com.music.aalap.data.preferences.RecoPrefs.mixLanguages(context), it)
            }.orEmpty(),
        )
        val rediscoverIds = profile.rediscover.toList()
        // Your languages (all of them: a language you turned off never plays, whatever the mix).
        val chosenMix = com.music.aalap.data.preferences.RecoPrefs.languageMix(context)
        // "Mix languages" on: what plays after the seed is mostly in its own language, and the
        // other languages you asked for come from a radio of each in this feel (fetched
        // alongside; joins from the pick it's ready for), by their levels.
        val mixing = targets.languageMix.isNotEmpty()
        val langRadio = if (!mixing || offline) null else scope.async { languageRadio(context, chosenMix, state.lastVibe ?: Vibe.UNKNOWN) }
        // Mix off (the default), or one language: the queue stays in the language of the song
        // you started (else the session's, when it's clearly one; else your main language).
        // Turning on English beside Hindi used to start mixing English into a Hindi queue.
        // Other apps' "up next" drifts across languages (a Hindi song led to Tamil hits), so a
        // song known to be in another language doesn't play, whoever suggests it.
        // The song you chose has no known language (a Gujarati song with an English-letter title):
        // read it from what plays after it, so its queue stays in its language and it gets learned.
        val rootLang = VibeStore.language(context, anchor ?: seed).ifBlank {
            if (anchor == null || offline) "" else runCatching {
                val ids = Fusion.fuse(ranked(context, anchor, SOURCE_TIMEOUT_MS)).take(15).map { it.id }
                QueuePicker.stationLanguage(RecoDb.get(context).songs(ids).values.map { VibeStore.language(context, it) })
            }.getOrNull().orEmpty()
        }
        val queueLang = com.music.aalap.data.preferences.RecoPrefs.queueLanguage(
            chosenMix, mixing, rootLang,
            Session(sessionSongs, profile.dayPartFeel).languages.entries.maxByOrNull { it.value }?.takeIf { it.value >= 0.6 }?.key.orEmpty(),
            youChose = anchor != null,
        )
        // A language Aalap hasn't learned yet (a Punjabi song with only Hindi picked): learn it now,
        // so its songs get their own moods, eras and genres instead of borrowing their neighbours'.
        if (queueLang.isNotBlank() && !offline) Engine.host.requestLanguage(context, queueLang)
        // That language is allowed for this queue only (your settings don't change).
        val mix = if (queueLang.isNotBlank() && chosenMix.isNotEmpty() && !com.music.aalap.data.preferences.RecoPrefs.languageAllowed(chosenMix, queueLang))
            chosenMix + (queueLang.lowercase() to 0.01) else chosenMix
        // More songs in that language and feel, fetched only when the suggestions run short.
        var sameLangRadio: kotlinx.coroutines.Deferred<Map<String, Double>>? = null
        if (queueLang.isNotBlank()) RecoTrace.log("  language: staying in $queueLang (mix languages is off)")
        RecoTrace.log("━━━━ UP NEXT after '${seed.title}' — ${seed.artists} ━━━━")
        RecoTrace.log("  session: ${sessionSongs.size} songs, feel ${Session(sessionSongs, profile.dayPartFeel).vibe}; " +
            "aim ${"%.0f".fmt(targets.familiar * 100)}% known songs" + (if (poolSongs.isNotEmpty()) ", ${"%.0f".fmt(targets.fromList * 100)}% from '${play.poolName}'" else ""))
        val rnd = Random.Default
        var cur = seed
        // The song this queue grows from (the one you chose, else the seed): every pick stays near
        // its energy, feel family and era, across every refill (it used to drift a little each time).
        val root = anchor ?: seed
        val rootLabels = VibeStore.labels(context, root)
        val rootVibe = VibeStore.vibe(context, root)
        var anchorPoint = Anchor(rootVibe.takeIf { it.energyKnown }, rootLabels.era, EngineGenres.genresOf(rootLabels.genres + rootVibe.styles, rootVibe),
            language = if (mixing) VibeStore.language(context, root) else "")
        RecoTrace.log("  anchor: '${root.title}' ${anchorPoint.vibe ?: "feel unknown"} era=${anchorPoint.era?.let { EngineGenres.ERAS[it] } ?: "?"} genres=${anchorPoint.genres}")
        // Mood stations, as the radio uses them: songs from people's playlists of one mood.
        // Drawn on when the suggestions after a song don't have enough that fit its pace, so the
        // queue stays in the mood instead of relaxing the rule. Each is saved for the day.
        val stations = HashMap<String, kotlinx.coroutines.Deferred<List<Song>>>()
        fun station(mood: String) = stations.getOrPut(mood) {
            scope.async {
                runCatching {
                    db.resolveAll(Engine.host.moodMix(context, mood).map(SongBridge::toCandidate))
                }.getOrDefault(emptyList())
            }
        }
        if (!offline) QueuePicker.stationMood(state.lastVibe?.takeIf { it.energyKnown }, com.music.aalap.data.recommendation.PlayContext.steer())?.let { station(it) }
        // Mix on: your other languages join from the first pick (their songs took ~2 s to arrive,
        // so the first picks were always in the seed's language). Waits at most 6 s; the song
        // you chose is already playing.
        if (langRadio != null) withTimeoutOrNull(6_000) { runCatching { langRadio.await() } }
        // The same song in two releases ("Dhadak Title Track" and "Dhadak - Title Track") played twice.
        val queued = mutableListOf(root.title to root.artists, seed.title to seed.artists)
        // The music model: the song you started, this moment, and where the session is heading.
        val model = runCatching { MusicModel.vectors(context) }.getOrDefault(emptyMap())
        val rootVec = model[root.id]
        val ctxVec = if (model.isEmpty()) null else runCatching { MusicModel.contextNow(context) }.getOrNull()
        val steerVec = if (model.isEmpty()) null else runCatching { MusicModel.sessionSteer(context, userId) }.getOrNull()
        // Songs the model puts nearest the one you started join the candidates (they still have to
        // pass every rule: language, genre, era, pace).
        val modelNear = if (rootVec == null) emptyList() else SongVec.nearest(rootVec, model, 40, setOf(root.id)).map { it.first }
        // How a song's artists relate to the one you started, and whether you've had enough of them today.
        val rootArtists = SongMatcher.artistKeys(root.artists)
        fun artistClose(keys: List<String>): Double = keys.maxOfOrNull { k ->
            // The same artist is welcome back, but a little under a close one: the queue shouldn't become one artist's.
            if (k in rootArtists) 0.8 else rootArtists.maxOfOrNull { profile.links.closeness(it, k) } ?: 0.0
        } ?: 0.0
        fun artistToday(keys: List<String>): Int = if (keys.any { it in rootArtists }) 0 else profile.artistToday[keys.firstOrNull()] ?: 0
        for (step in 0 until length) {
            RecoTrace.log("\n── Pick #${step + 1}: what comes after '${cur.title}'? ──")
            var ranked = if (offline) emptyMap() else ranked(context, cur, if (step == 0) SOURCE_TIMEOUT_MS else BACKGROUND_TIMEOUT_MS)
            if (ranked.isEmpty() && step == 0 && !offline) ranked = ranked(context, cur, FIRST_PICK_GRACE_MS)
            val fused = Fusion.fuse(ranked).take(CANDIDATE_POOL)
            val top = fused.firstOrNull()?.score?.takeIf { it > 0 } ?: 1.0
            val habits = db.transitionsFrom(userId, cur.id).associateBy { it.toId }

            // What plays after the session as a whole: the song you chose and the last two picks.
            val sessionSeeds = buildList {
                anchor?.let { add(it.id to 1.0) }
                sessionSongs.filter { it.weight > 0 && it.id != anchor?.id }.takeLast(2).forEach { add(it.id to 0.5) }
                if (isEmpty()) add(cur.id to 1.0)
            }
            val sessionRank = sessionRanks(context, sessionSeeds)

            // Candidates: what the world plays next, your habits, and (only if they fit)
            // the playlist you started from, your all-time favourites and today's trending songs.
            val langPool = (langRadio ?: sameLangRadio)?.takeIf { it.isCompleted && !it.isCancelled }?.let { runCatching { it.await() }.getOrNull() }.orEmpty()
            val globalOf = langPool + fused.associate { it.id to it.score / top }
            val sourcesOf = fused.associate { it.id to it.sources }
            val ytRankOf = fused.mapNotNull { f -> f.ranks[Source.YOUTUBE]?.let { f.id to it } }.toMap()
            val extraPool = poolSongs.filter { it.id !in excluded }.shuffled(rnd).take(30)
            val curVec = model[cur.id]
            val extraIds = favouriteIds + trending.shuffled(rnd).take(25) + rediscoverIds.shuffled(rnd).take(20) +
                modelNear + (if (curVec == null || cur.id == root.id) emptyList() else SongVec.nearest(curVec, model, 15, setOf(cur.id)).map { it.first })
            // What plays after the session as a whole stays in the running at every step, so one
            // off pick can't drag the queue somewhere else (all candidates would follow it).
            val sessionIds = sessionRank.entries.sortedByDescending { it.value }.take(30).map { it.key }
            val songs = HashMap(db.songs(globalOf.keys + habits.keys + extraIds + sessionIds))
            extraPool.forEach { songs[it.id] = it }
            offlineSongs.forEach { songs[it.id] = it }
            val vibes = VibeStore.vibes(context, songs.values)
            val session = Session(sessionSongs, profile.dayPartFeel)
            var otherLanguage = 0
            var features = songs.values.mapNotNull { s ->
                if (s.id in excluded || SongBridge.appId(s) in excludeAppIds || feedback.blocked(s)) return@mapNotNull null
                if (offline && s.id !in offlineIds) return@mapNotNull null
                if (queued.any { (t, a) -> QueuePicker.sameTune(t, a, s.title, s.artists) }) return@mapNotNull null
                // Clips, intros and teasers (under 1½ minutes) aren't songs to queue.
                if (s.info.durationSec in 1..89) return@mapNotNull null
                val v = vibes[s.id] ?: Vibe.UNKNOWN
                val global = globalOf[s.id] ?: 0.0
                val habit = habits[s.id]?.let { TasteProfile.habit(it.count, it.lastAt, now) } ?: 0.0
                val fromList = s.id in poolIds
                val lang = VibeStore.language(context, s)
                // Songs nobody suggested after this one only join if they fit the session (feel and language).
                // (Offline every download is in the running: fit and pace still rank them.)
                if (!offline && global == 0.0 && habit == 0.0 && (sessionRank[s.id] ?: 0.0) < 0.3 &&
                    // …unless the music model says it's the same kind of song as the one you started.
                    SongVec.cos(rootVec, model[s.id]) < 0.45 &&
                    (session.vibeScore(v) < (if (fromList) 0.5 else 0.62) || session.languageScore(lang) < 0.5)) return@mapNotNull null
                // Your languages are a hard rule: an Off language, or a language nobody knows, never
                // plays, however strongly it's suggested (both used to slip through).
                if (mix.isNotEmpty() && !com.music.aalap.data.preferences.RecoPrefs.languageAllowed(mix, lang)) { otherLanguage++; return@mapNotNull null }
                // Automatic language (none chosen yet): nothing in another language, whoever suggests it.
                if (queueLang.isNotBlank() && lang.isNotBlank() && !LanguageGuess.same(lang, queueLang) && !(offline && offlineSongs.size < 30)) { otherLanguage++; return@mapNotNull null }
                val labels = VibeStore.labels(context, s)
                val genres = EngineGenres.genresOf(labels.genres + v.styles, v)
                val artists = SongMatcher.artistKeys(s.artists)
                Features(
                    song = s, global = global, session = sessionRank[s.id] ?: 0.0, vibe = v,
                    language = lang, taste = profile.taste(s.info, s.id, v, lang, labels.era, genres), habit = habit,
                    trend = s.id in trending, familiar = s.id in profile.heard, liked = s.id in profile.liked,
                    fromList = fromList, sources = sourcesOf[s.id].orEmpty(), ytRank = ytRankOf[s.id],
                    rediscover = s.id in profile.rediscover,
                    // A surprise: new to you, by an artist you don't usually play, and it fits.
                    surprise = !profile.isNew && s.id !in profile.heard && s.id !in profile.liked &&
                        SongMatcher.artistKeys(s.artists).firstOrNull() !in profile.usualArtists && session.vibeScore(v) >= 0.65,
                    feedback = feedback.factor(s, v),
                    era = labels.era, genres = genres,
                    artistClose = artistClose(artists), artistToday = artistToday(artists),
                )
            }
            // The current song's feel unknown: read it from what plays after it, so the pace rule
            // has something to hold to (with nothing known, anything used to pass).
            val steerNow = com.music.aalap.data.recommendation.PlayContext.steer()
            if (state.lastVibe?.energyKnown != true) {
                QueuePicker.stationFeel(features.filter { it.global > 0 }.sortedByDescending { it.global }.map { it.vibe to it.global })?.let {
                    RecoTrace.log("  '${cur.title}' feel unknown; from what plays after it: $it")
                    state = state.copy(lastVibe = it)
                    if (anchorPoint.vibe == null && cur.id == root.id) anchorPoint = anchorPoint.copy(vibe = it)
                }
            }
            // The song you started from has no era / genre label yet: read them from what's suggested after it.
            if (cur.id == root.id) {
                val top = features.filter { it.global > 0 }.sortedByDescending { it.global }.take(12)
                if (anchorPoint.era == null) QueuePicker.stationEra(top.mapNotNull { it.era })?.let {
                    anchorPoint = anchorPoint.copy(era = it); Log.d(TAG, "anchor era from suggestions: ${EngineGenres.ERAS[it]}")
                }
                if (anchorPoint.genres.none { it in EngineGenres.STRONG_GENRES }) QueuePicker.stationGenres(top.map { it.genres }).takeIf { it.isNotEmpty() }?.let {
                    anchorPoint = anchorPoint.copy(genres = anchorPoint.genres + it); Log.d(TAG, "anchor genres from suggestions: $it")
                }
            }
            // Songs the trained library confirms fit (same era, same family of feel, your languages):
            // always in the running, so a queue never has to settle for a song nobody can vouch for.
            if (!offline && (anchorPoint.era != null || anchorPoint.vibe?.known == true)) {
                val have = features.mapTo(HashSet()) { it.song.id }
                val eraTag = anchorPoint.era?.let { listOf(EngineGenres.ERAS[it]) }.orEmpty()
                val feels = anchorPoint.vibe?.takeIf { it.known }?.dominant?.let { d ->
                    if (d in setOf(Feel.ENERGETIC, Feel.PARTY)) listOf("ENERGETIC", "PARTY", "HAPPY")
                    else if (d == Feel.HAPPY) listOf("HAPPY", "PARTY", "ROMANTIC")
                    else listOf("ROMANTIC", "SAD", "CHILL", d.name)
                }.orEmpty()
                // A strong genre (rap, devotional, ghazal, sufi) must be shared too: after a rap song the
                // pool held any party song of any era (90s dance numbers after Mere Gully Mein).
                val strongTag = anchorPoint.genres.firstOrNull { it in EngineGenres.STRONG_GENRES }?.let { listOf("G_" + it.uppercase()) }.orEmpty()
                val pool = runCatching { db.songsWithTags(eraTag + strongTag, feels, 60) }.getOrDefault(emptyList())
                    .filter { it.id !in have && it.id !in excluded && SongBridge.appId(it) !in excludeAppIds && !feedback.blocked(it) && it.info.durationSec !in 1..89 &&
                        queued.none { (t, a) -> QueuePicker.sameTune(t, a, it.title, it.artists) } }
                val pv = VibeStore.vibes(context, pool)
                val confirmedPool = pool.mapNotNull { s ->
                    val lang = VibeStore.language(context, s)
                    if (mix.isNotEmpty() && !com.music.aalap.data.preferences.RecoPrefs.languageAllowed(mix, lang)) return@mapNotNull null
                    // The queue's own language too: this pool skipped it, so after a Punjabi song the
                    // (Hindi-trained) library filled the queue with Hindi romantic songs.
                    if (queueLang.isNotBlank() && !LanguageGuess.same(lang, queueLang)) return@mapNotNull null
                    val v = pv[s.id] ?: return@mapNotNull null
                    val labels = VibeStore.labels(context, s)
                    val genres = EngineGenres.genresOf(labels.genres + v.styles, v)
                    val artists = SongMatcher.artistKeys(s.artists)
                    Features(
                        song = s, global = 0.25, session = 0.0, vibe = v, language = lang,
                        taste = profile.taste(s.info, s.id, v, lang, labels.era, genres), habit = 0.0,
                        familiar = s.id in profile.heard, liked = s.id in profile.liked,
                        feedback = feedback.factor(s, v),
                        era = labels.era, genres = genres,
                        artistClose = artistClose(artists), artistToday = artistToday(artists),
                    )
                }
                if (confirmedPool.isNotEmpty()) features = features + confirmedPool
            }
            // Too few fit the pace (or you steered calmer / livelier): add the mood station's songs.
            val fits = QueuePicker.strictFits(features, state.lastVibe, session.vibe)
            val mood = if (offline) null else QueuePicker.stationMood(state.lastVibe?.takeIf { it.energyKnown }, steerNow)
            if (mood != null && (fits < QueueEngineLimits.FIT_ENOUGH || steerNow == Steer.CALMER || steerNow == Steer.ENERGY)) {
                val waitMs = if (step == 0) 6_000L else 3_000L
                val fromStation = withTimeoutOrNull(waitMs) { station(mood).await() }.orEmpty()
                val have = features.mapTo(HashSet()) { it.song.id }
                val moodVibe = Vibe(Vibe.forMoodName(mood), 0.4)
                val added = fromStation.asSequence().filter { it.id !in have && it.id !in excluded && SongBridge.appId(it) !in excludeAppIds && !feedback.blocked(it) && it.info.durationSec !in 1..89 &&
                    queued.none { (t, a) -> QueuePicker.sameTune(t, a, it.title, it.artists) } }
                    .mapNotNull { s ->
                        val lang = VibeStore.language(context, s)
                        if (mix.isNotEmpty() && !com.music.aalap.data.preferences.RecoPrefs.languageAllowed(mix, lang)) return@mapNotNull null
                        if (queueLang.isNotBlank() && lang.isNotBlank() && !LanguageGuess.same(lang, queueLang)) return@mapNotNull null
                        // On a mood playlist: that's its feel, unless the sound itself was measured.
                        val v = VibeStore.vibe(context, s).let { known -> if (known.energyKnown) known else moodVibe.withAudio(null, known.bpm) }
                        val labels = VibeStore.labels(context, s)
                        val genres = EngineGenres.genresOf(labels.genres + v.styles, v)
                        val artists = SongMatcher.artistKeys(s.artists)
                        Features(
                            song = s, global = 0.3, session = 0.0, vibe = v, language = lang,
                            taste = profile.taste(s.info, s.id, v, lang, labels.era, genres), habit = 0.0,
                            familiar = s.id in profile.heard, liked = s.id in profile.liked,
                            feedback = feedback.factor(s, v),
                            era = labels.era, genres = genres,
                            artistClose = artistClose(artists), artistToday = artistToday(artists),
                        )
                    }.take(40).toList()
                if (added.isNotEmpty()) {
                    features = features + added
                    RecoTrace.log("  only $fits fit the pace: added ${added.size} songs from the $mood station")
                }
            }
            if (!offline && queueLang.isNotBlank() && sameLangRadio == null &&
                features.count { it.language.isNotBlank() && LanguageGuess.same(it.language, queueLang) } < 8) {
                sameLangRadio = scope.async { languageRadio(context, mapOf(queueLang to 1.0), state.lastVibe ?: Vibe.UNKNOWN) }
            }
            if (RecoTrace.on) {
                RecoTrace.log("  ${fused.size} songs the world plays next, ${habits.size} habits, ${features.size} candidates in all" +
                    if (otherLanguage > 0) ", $otherLanguage in other languages left out" else "")
                features.map { QueuePicker.score(it, session, profile.isNew, state, targets) }.sortedByDescending { it.final }.take(8).forEachIndexed { i, sc ->
                    RecoTrace.log("    ${i + 1}. ${sc.song.title} — ${sc.song.artists.substringBefore(",")}  " +
                        "world %.2f  session %.2f  fit %.2f  taste %.2f  habit %.2f%s → %.3f".fmt(
                            sc.global, sc.session, sc.fit, sc.taste, sc.habit, if (sc.trend > 0) "  trending" else "", sc.final) +
                        "  ${sc.vibe}  ${sc.tags.joinToString(" ")}")
                }
            }
            // Strong songs held back only because nobody knows their era or feel yet: work those out
            // in the background (from what plays next to them), so they can be picked next time.
            if (!offline && (anchorPoint.era != null || anchorPoint.vibe != null)) {
                Labeler.learn(context, features.filter { (anchorPoint.era != null && it.era == null) || !it.vibe.known }
                    .sortedByDescending { it.global + it.session }.take(4).map { it.song })
            }
            // Every candidate's music-model signals and key flow (one key lookup per step).
            run {
                val keys = runCatching { db.keys(features.map { it.song.id } + cur.id) }.getOrDefault(emptyMap())
                val curKey = keys[cur.id]
                features = features.map { f ->
                    val v = model[f.song.id]
                    f.copy(
                        modelRoot = SongVec.cos(rootVec, v), modelCur = SongVec.cos(curVec, v),
                        modelCtx = SongVec.cos(ctxVec, v), modelSteer = SongVec.cos(steerVec, v),
                        harmony = Harmony.flow(curKey, keys[f.song.id]),
                    )
                }
            }
            val picked = QueuePicker.pick(features, session, profile.isNew, state, targets, cur.artists, excluded, rnd,
                com.music.aalap.data.recommendation.PlayContext.steer(), anchorPoint)
            val pick = picked?.let {
                val f = features.first { f -> f.song.id == it.song.id }
                state = state.after(f)
                QueueItem(it, when {
                    f.fromList && f.global == 0.0 -> "your list"
                    it.global == 0.0 && it.session > 0 -> "session"
                    it.global == 0.0 && it.habit > 0 -> "habit"
                    it.global == 0.0 && f.trend -> "trending"
                    it.global == 0.0 -> "your favourites"
                    else -> "fusion"
                })
            } ?: (if (anchorPoint.vibe == null && anchorPoint.era == null) fallback(context, userId, cur, excluded, excludeAppIds, rnd) else null)
            if (pick == null) {
                Log.w(TAG, "no next song after '${cur.title}'")
                return
            }
            RecoTrace.log("  ✔ PICKED #${step + 1}: '${pick.scored.song.title}' — ${pick.scored.song.artists.substringBefore(",")}  " +
                "(via ${pick.via}, score %.3f, ".fmt(pick.scored.final) + "${pick.scored.vibe})")
            Log.d(TAG, "#${step + 1} '${pick.scored.song.title}' lang=${VibeStore.language(context, pick.scored.song)} " +
                "steer=${com.music.aalap.data.recommendation.PlayContext.steer()} ${pick.scored.vibe} era=${VibeStore.labels(context, pick.scored.song).era}")
            Log.d(TAG, "#${step + 1} '${pick.scored.song.title}' via ${pick.via} " +
                "(world %.2f session %.2f fit %.2f taste %.2f habit %.2f → %.3f, ".fmt(
                    pick.scored.global, pick.scored.session, pick.scored.fit, pick.scored.taste, pick.scored.habit, pick.scored.final) + "${pick.scored.vibe})")
            onPick(pick)
            excluded += pick.scored.song.id
            queued += pick.scored.song.title to pick.scored.song.artists
            val pv = pick.scored.vibe.takeIf { it.known } ?: VibeStore.vibe(context, pick.scored.song)
            sessionSongs += SessionSong(pick.scored.song.id, pick.scored.song.artists, pv, VibeStore.language(context, pick.scored.song), 0.25)
            cur = pick.scored.song
            if (!offline) prefetch(context, cur) // next seed's sources load while this song is queued
        }
    }

    /** No source answered: your own transitions after the seed, then the artist's top tracks. */
    /**
     * Songs in each language of your mix (up to three) that fit [feel]: what plays after
     * a top search hit for "<feel> <language> songs". Canonical id → score (0..0.6), a
     * bit under what the seed's own sources score so the session still leads.
     */
    private suspend fun languageRadio(context: Any?, mix: Map<String, Double>, feel: Vibe): Map<String, Double> = coroutineScope {
        val db = RecoDb.get(context)
        val mood = feel.takeIf { it.known }?.dominant?.label.orEmpty()
        mix.filterValues { it > 0 }.keys.take(3).map { lang ->
            async {
                runCatching {
                    withTimeoutOrNull(8_000) {
                        val hit = Engine.host.searchCandidate(context, "$mood $lang songs".trim()) ?: return@withTimeoutOrNull emptyMap()
                        val start = db.resolve(hit)
                        val fused = Fusion.fuse(ranked(context, start, BACKGROUND_TIMEOUT_MS)).take(30)
                        val top = fused.firstOrNull()?.score?.takeIf { it > 0 } ?: 1.0
                        fused.associate { it.id to 0.6 * it.score / top } + (start.id to 0.5)
                    }
                }.getOrNull().orEmpty()
            }
        }.awaitAll().fold(HashMap<String, Double>()) { acc, m -> m.forEach { (k, v) -> acc[k] = maxOf(acc[k] ?: 0.0, v) }; acc }
    }

    private suspend fun fallback(
        context: Any?,
        userId: String,
        seed: Song,
        excluded: Set<String>,
        excludeAppIds: Set<Int>,
        rnd: Random,
    ): QueueItem? {
        val db = RecoDb.get(context)
        val habits = db.transitionsFrom(userId, seed.id)
        val habitSongs = db.songs(habits.map { it.toId })
        val fromHabits = Personalizer.score(context, userId, seed, habits.mapNotNull { t -> habitSongs[t.toId]?.let { it to 0.0 } })
            .filter { SongBridge.appId(it.song) !in excludeAppIds }
        Diversifier.pick(fromHabits, seed.artists, excluded, rnd)?.let { return QueueItem(it, "habit") }

        val top = runCatching { Engine.host.artistTop(context, seed.artists.substringBefore(",").trim()) }
            .getOrDefault(emptyList())
        if (top.isEmpty()) return null
        val songs = db.resolveAll(top)
        val n = songs.size.toDouble()
        val scored = Personalizer.score(context, userId, seed, songs.mapIndexed { i, s -> s to (1.0 - i / n) })
            .filter { SongBridge.appId(it.song) !in excludeAppIds }
        return Diversifier.pick(scored, "", excluded, rnd)?.let { QueueItem(it, "artist-top") }
    }

    // ── recording what the listener does ───────────────────────────────────

    /**
     * A song started playing: log it (skips, habits), refresh the taste and warm its
     * "next" lists. If the song before it was one the engine queued and you skipped it,
     * [onSkippedAuto] gets the upcoming queued songs that are too much like it (same
     * artist, or the same feel and tempo), so the queue can drop them and rethink.
     */
    fun onPlay(
        context: Any?,
        song: SongsModel,
        at: Long = nowMs(),
        upcoming: List<SongsModel> = emptyList(),
        onSkippedAuto: ((Set<Int>) -> Unit)? = null,
    ) {
        if (song.title.isBlank()) return
        scope.launch {
            runCatching {
                ensureImported(context)
                val db = RecoDb.get(context)
                val userId = RecoDb.userId(context)
                val s = db.resolve(SongBridge.toCandidate(song))
                db.recordPlay(userId, s.id, at)
                // Where and when you listened, for the music model's context words.
                runCatching { db.putPlayCtx(userId, at, Engine.host.contextTokens(context).joinToString(" ")) }
                Personalizer.invalidate()
                prefetch(context, s)
                val prev = db.plays(userId, limit = 2).getOrNull(1)
                // How the engine's last pick went (for "How well Aalap knows you").
                if (prev != null) db.song(prev.songId)?.let { ps ->
                    val appId = SongBridge.appId(ps)
                    if (com.music.aalap.data.recommendation.PlayContext.isAuto(appId)) {
                        val liked = Engine.host.isLiked(context, appId)
                        Engine.host.pickResult(context, prev.skipped, prev.listenedMs, liked)
                    }
                }
                if (prev != null && prev.skipped && onSkippedAuto != null) {
                    val skipped = db.song(prev.songId) ?: return@runCatching
                    if (!com.music.aalap.data.recommendation.PlayContext.isAuto(SongBridge.appId(skipped))) return@runCatching
                    val drop = tooLike(context, skipped, upcoming.filter { com.music.aalap.data.recommendation.PlayContext.isAuto(it.id) })
                    if (drop.isNotEmpty()) {
                        Log.d(TAG, "skipped '${skipped.title}': dropping ${drop.size} similar queued songs")
                        onSkippedAuto(drop)
                    }
                }
            }.onFailure { Log.w(TAG, "onPlay failed: $it") }
        }
    }

    /** Of [upcoming], the songs too much like [skipped] (same main artist, or same feel and tempo); at most 3. */
    fun tooLike(context: Any?, skipped: Song, upcoming: List<SongsModel>): Set<Int> {
        if (upcoming.isEmpty()) return emptySet()
        val db = RecoDb.get(context)
        val sv = VibeStore.vibe(context, skipped)
        val artist = SongMatcher.artistKeys(skipped.artists).firstOrNull()
        val songs = upcoming.map { it to db.resolve(SongBridge.toCandidate(it)) }
        val vibes = VibeStore.vibes(context, songs.map { it.second })
        return songs.filter { (_, s) ->
            val v = vibes[s.id] ?: Vibe.UNKNOWN
            SongMatcher.artistKeys(s.artists).firstOrNull() == artist ||
                (sv.known && v.known && v.similarity(sv) >= 0.85 && kotlin.math.abs(v.energy - sv.energy) <= 0.12)
        }.take(3).mapTo(HashSet()) { it.first.id }
    }

    /** Liked songs from the library, so the taste knows them even before they're played. */
    fun rememberLiked(context: Any?, songs: List<SongsModel>) {
        if (songs.isEmpty()) return
        scope.launch {
            runCatching {
                val db = RecoDb.get(context)
                db.addLiked(RecoDb.userId(context), db.resolveAll(songs.map(SongBridge::toCandidate)).map { it.id })
                Personalizer.invalidate()
            }
        }
    }

    @kotlin.concurrent.Volatile private var imported = false
    private val importLock = Lock()

    /** One-time import of the plays logged before 2.5 into play_history and transitions. */
    fun ensureImported(context: Any?) = importLock.withLock { ensureImportedLocked(context) }

    private fun ensureImportedLocked(context: Any?) {
        if (imported) return
        // Plays logged before an email was set belong to this phone's one listener.
        RecoDb.userId(context).takeIf { it != "local" }?.let { me ->
            runCatching { RecoDb.get(context).adoptUser("local", me) }
            Personalizer.invalidate()
        }
        val prefs = Kv.named("reco_engine")
        if (!prefs.getBoolean("history_imported", false)) {
            runCatching {
                val history = Engine.host.oldHistory(context)
                RecoDb.get(context).importHistory(RecoDb.userId(context), history.map { e ->
                    Candidate(
                        title = e.title, artists = e.artists, durationSec = e.durationSec,
                        album = e.album, cover = e.cover, spotifyId = e.spotifyId,
                    ) to e.at
                })
                Log.d(TAG, "imported ${history.size} plays")
                prefs.putBoolean("history_imported", true)
                imported = true
            }.onFailure { Log.w(TAG, "history import failed (retries next time): $it") }
            // Lists stay two weeks (they also say what each song sounds like); fetching still refreshes after 24 h.
            runCatching { RecoDb.get(context).pruneCache(14 * CACHE_TTL_MS) }
        } else {
            imported = true
        }
    }

    // ── Home surfaces built on the same pipeline ───────────────────────────

    /**
     * Fresh picks: new-to-you songs. Seeds are 3 of your all-time favourites and 2 of
     * this week's finished plays (sampled, so they rotate); each seed's fused global
     * list is personalised, anything you've already played or liked is dropped, and
     * the seeds are interleaved with at most two songs per artist.
     */
    suspend fun freshPicks(context: Any?, salt: Long, limit: Int = 25): List<SongsModel> = coroutineScope {
        ensureImported(context)
        val userId = RecoDb.userId(context)
        val db = RecoDb.get(context)
        val profile = Personalizer.profile(context, userId)
        val rnd = Random(salt)
        val plays = db.plays(userId, limit = 3000)
        val heard = plays.mapTo(HashSet()) { it.songId } + profile.liked
        val weekAgo = nowMs() - 7 * 86_400_000L
        val favourites = profile.songAffinity.entries.sortedByDescending { it.value }.take(30)
        val recent = plays.filter { !it.skipped && it.playedAt >= weekAgo }.map { it.songId }.distinct().take(25)

        val seedIds = LinkedHashSet<String>()
        repeat(3) { Diversifier.sampleWeighted(favourites.filter { it.key !in seedIds }, rnd) { it.value }?.let { seedIds += it.key } }
        recent.filter { it !in seedIds }.shuffled(rnd).take(2).forEach { seedIds += it }
        val seedSongs = db.songs(seedIds).values.distinctBy { SongMatcher.artistKeys(it.artists).firstOrNull() }
        if (seedSongs.isEmpty()) return@coroutineScope emptyList()

        val perSeed = seedSongs.map { seed ->
            async {
                scoredAfter(context, userId, seed, timeoutMs = 6_000)
                    .filter { it.song.id !in heard && it.song.id !in profile.recentSkips }
                    .take(30)
                    // Strong songs usually first, but a different order on every refresh.
                    .let { list -> val pool = list.toMutableList(); buildList { while (pool.isNotEmpty()) add(Diversifier.sampleWeighted(pool, rnd) { it.final }!!.also { pool.remove(it) }) } }
            }
        }.awaitAll()

        val perArtist = HashMap<String, Int>()
        val seen = HashSet<String>()
        val mixed = ArrayList<Scored>()
        var i = 0
        while (perSeed.any { i < it.size } && mixed.size < limit) {
            perSeed.forEach { list ->
                val s = list.getOrNull(i) ?: return@forEach
                val artist = SongMatcher.artistKeys(s.song.artists).firstOrNull().orEmpty()
                if (s.song.id in seen || (perArtist[artist] ?: 0) >= 2) return@forEach
                seen += s.song.id
                perArtist[artist] = (perArtist[artist] ?: 0) + 1
                mixed += s
            }
            i++
        }
        Feedback.keep(context, LanguageFilter.keep(context, Diversifier.spreadArtists(mixed.take(limit)) { it.song.artists }.map { SongBridge.toSongsModel(it.song) }))
    }

    /**
     * Orders a list (a mood mix, a chart…) for this listener: the list's own order
     * still counts, then taste; [familiar] (0..1) pulls up songs you already play.
     */
    fun rerank(context: Any?, input: List<SongsModel>, familiar: Float): List<SongsModel> {
        // Every station and mix goes through here: only your languages stay, and nothing you blocked.
        val songs = Feedback.keep(context, LanguageFilter.keep(context, input))
        if (songs.isEmpty()) return songs
        val userId = RecoDb.userId(context)
        val profile = Personalizer.profile(context, userId)
        val db = RecoDb.get(context)
        val n = songs.size.toDouble()
        // "More / less like this" moves a song within a station too (it only steered the queue).
        val feedback = Feedback.snapshot(context, userId)
        return songs.mapIndexed { i, s ->
            val row = db.songBySpotifyId(s.spotifyTrackId)
            val id = row?.id
            val c = SongBridge.toCandidate(s)
            val taste = profile.taste(c, id, songLanguage = row?.let { VibeStore.language(context, it) } ?: c.language)
            val known = if (id != null && profile.songAffinity.containsKey(id)) 1.0 else 0.0
            val said = if (row == null || feedback.isEmpty) 0.0 else feedback.factor(row, Vibe.UNKNOWN) - 1.0
            s to ((1.0 - i / n) + taste * 1.2 + known * familiar * 0.5 + said * 0.6)
        }.sortedByDescending { it.second }.map { it.first }
            .let { list -> Diversifier.spreadArtists(list) { it.singer } }
    }
}

/** Songs played within this long don't come back by themselves. */
internal const val NO_REPEAT_MS = 4 * 86_400_000L

/** How many songs must fit the pace before the mood station isn't needed. */
internal object QueueEngineLimits { const val FIT_ENOUGH = 6 }
