package com.music.aalap.data.recommendation.engine

import com.music.aalap.Kv
import com.music.aalap.Log
import com.music.aalap.localUtcOffsetMs
import com.music.aalap.nowMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Aalap's music model on the phone ([SongVec]): trained on the playlists the [Trainer] reads
 * and on your own listening sessions (with where and when you listened), then used to score
 * the next song:
 *  - how close it sits to the song you started and to the one before (the model's sense of
 *    "same kind of song", learned from thousands of listeners' playlists),
 *  - how well it suits now (night, weekend, headphones or car…: the context words learned from
 *    your sessions),
 *  - where this session is heading: towards songs you finished, away from ones you skipped.
 * Plus the key (from [com.music.aalap.audio.KeyDetector]), so songs flow in key ([Harmony]).
 *
 * Training runs in the background (a few seconds), after each Trainer round and otherwise once a
 * day when you've listened to enough new songs; never while a queue is being built. Nothing
 * leaves the phone.
 */
object MusicModel {
    private const val TAG = "MusicModel"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @kotlin.concurrent.Volatile private var training = false
    @kotlin.concurrent.Volatile private var vectors: Map<String, FloatArray>? = null

    /** How many songs the model knows and when it was trained (Settings). */
    data class Stats(val songs: Int, val trainedAt: Long, val sentences: Int)

    private fun prefs(@Suppress("UNUSED_PARAMETER") c: Any?) = Kv.named("music_model")

    fun stats(c: Any?): Stats = prefs(c).let { Stats(it.getLong("songs", 0L).toInt(), it.getLong("at", 0L), it.getLong("sentences", 0L).toInt()) }

    /** The vectors, loaded once (a few MB) and dropped when retrained. IO thread. */
    fun vectors(c: Any?): Map<String, FloatArray> =
        vectors ?: runCatching { RecoDb.get(c).vecs() }.getOrDefault(emptyMap()).also { vectors = it }

    fun vec(c: Any?, id: String): FloatArray? = vectors(c)[id]

    /**
     * Trains when due: [force], or a day since the last time with 30+ new plays, or never trained
     * and there's something to learn from. Background; returns at once.
     */
    fun maybeTrain(context: Any?, force: Boolean = false) {
        val c = context
        if (training) return
        val p = prefs(c)
        val plays = runCatching { RecoDb.get(c).playCount(RecoDb.userId(c)) }.getOrDefault(0)
        val due = force || p.getLong("at", 0L) == 0L ||
            (nowMs() - p.getLong("at", 0L) > 86_400_000L && plays - p.getLong("plays", 0L) >= 30)
        if (!due) return
        training = true
        scope.launch {
            try { train(c, plays) } catch (e: Throwable) { Log.w(TAG, "training failed: $e") } finally { training = false }
        }
    }

    private fun train(c: Any?, plays: Int) {
        val t0 = nowMs()
        val db = RecoDb.get(c)
        val userId = RecoDb.userId(c)
        val playlists = db.seqs()
        // Your sessions: plays less than 30 minutes apart, skips left out, with their context words.
        // Each counts three times: your own listening matters more than strangers' playlists.
        val ctx = db.playCtx(userId, nowMs() - 180 * 86_400_000L)
        val sessions = sessions(db.plays(userId, sinceMs = nowMs() - 180 * 86_400_000L, limit = 20_000), ctx)
        val sentences = playlists + sessions + sessions + sessions
        if (sentences.size < 5) { Log.d(TAG, "too little to learn from yet"); return }
        val model = SongVec.train(sentences)
        if (model.isEmpty()) return
        db.putVecs(model)
        vectors = null
        prefs(c).apply {
            putLong("at", nowMs()); putLong("songs", model.keys.count { !it.startsWith(SongVec.CTX) }.toLong())
            putLong("sentences", (playlists.size + sessions.size).toLong()); putLong("plays", plays.toLong())
        }
        Log.d(TAG, "trained on ${playlists.size} playlists + ${sessions.size} sessions: ${model.size} words in ${nowMs() - t0} ms")
    }

    /** Plays (newest first) grouped into sessions, each with its context words first. Pure, unit-tested. */
    fun sessions(plays: List<RecoDb.Play>, ctx: Map<Long, String>): List<List<String>> {
        val out = ArrayList<List<String>>()
        var cur = ArrayList<String>(); var words = ""; var last = Long.MAX_VALUE
        for (p in plays.sortedBy { it.playedAt }) {
            if (last != Long.MAX_VALUE && p.playedAt - last > 30 * 60_000L) {
                if (cur.size >= 2) out += words.split(' ').filter { it.isNotBlank() } + cur
                cur = ArrayList(); words = ""
            }
            last = p.playedAt
            if (p.skipped) continue
            if (words.isBlank()) words = ctx[p.playedAt].orEmpty()
            cur += p.songId
        }
        if (cur.size >= 2) out += words.split(' ').filter { it.isNotBlank() } + cur
        return out
    }

    /** Where this session is heading (finished vs skipped, last 3 hours), or null. IO thread. */
    fun sessionSteer(c: Any?, userId: String): FloatArray? = runCatching {
        val all = vectors(c)
        if (all.isEmpty()) return null
        val recent = RecoDb.get(c).plays(userId, sinceMs = nowMs() - 3 * 3_600_000L, limit = 40)
            .drop(1) // the one playing now isn't finished or skipped yet
        SongVec.steer(recent.filter { !it.skipped }.mapNotNull { all[it.songId] }.take(10),
            recent.filter { it.skipped }.mapNotNull { all[it.songId] }.take(10))
    }.getOrNull()

    /** The point of "now" on the map (the context words of this moment), or null. */
    fun contextNow(c: Any?): FloatArray? {
        val all = vectors(c)
        return SongVec.mean(ContextNow.tokens(c).mapNotNull { all[it] })
    }

    /** The [k] songs the model puts nearest [id]. */
    fun nearest(c: Any?, id: String, k: Int): List<String> {
        val all = vectors(c)
        val v = all[id] ?: return emptyList()
        return SongVec.nearest(v, all, k, setOf(id)).map { it.first }
    }
}

/** The context of now, as model words: time of day, weekday or weekend, and how you're listening. */
object ContextNow {
    /** Pure, unit-tested. [output]: "bt", "wired" or "speaker" (null when unknown). */
    fun tokens(hour: Int, weekend: Boolean, output: String?): List<String> = listOfNotNull(
        SongVec.CTX + when (hour) {
            in 5..8 -> "early"
            in 9..11 -> "morning"
            in 12..16 -> "afternoon"
            in 17..20 -> "evening"
            in 21..23, 0 -> "night"
            else -> "late"
        },
        SongVec.CTX + if (weekend) "weekend" else "weekday",
        output?.let { SongVec.CTX + it },
    )

    fun tokens(c: Any?): List<String> {
        val ts = nowMs()
        val local = ts + localUtcOffsetMs(ts)
        val hour = ((local / 3_600_000L).mod(24L)).toInt()
        // 1 Jan 1970 was a Thursday: day 0 = Thu, so Saturday = 2 and Sunday = 3 (mod 7).
        val day = (local / 86_400_000L).mod(7L).toInt()
        return tokens(hour, day == 2 || day == 3, Engine.host.audioOutput(c))
    }
}
