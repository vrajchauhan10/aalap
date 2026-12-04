package com.music.aalap.data.recommendation.engine

import android.content.Context
import android.util.Log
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
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var training = false
    @Volatile private var vectors: Map<String, FloatArray>? = null

    /** How many songs the model knows and when it was trained (Settings). */
    data class Stats(val songs: Int, val trainedAt: Long, val sentences: Int)

    private fun prefs(c: Context) = c.getSharedPreferences("music_model", Context.MODE_PRIVATE)

    fun stats(c: Context): Stats = prefs(c).let { Stats(it.getInt("songs", 0), it.getLong("at", 0L), it.getInt("sentences", 0)) }

    /** The vectors, loaded once (a few MB) and dropped when retrained. IO thread. */
    fun vectors(c: Context): Map<String, FloatArray> =
        vectors ?: runCatching { RecoDb.get(c).vecs() }.getOrDefault(emptyMap()).also { vectors = it }

    fun vec(c: Context, id: String): FloatArray? = vectors(c)[id]

    /**
     * Trains when due: [force], or a day since the last time with 30+ new plays, or never trained
     * and there's something to learn from. Background; returns at once.
     */
    fun maybeTrain(context: Context, force: Boolean = false) {
        val c = context.applicationContext
        if (training) return
        val p = prefs(c)
        val plays = runCatching { RecoDb.get(c).playCount(RecoDb.userId(c)) }.getOrDefault(0)
        val due = force || p.getLong("at", 0L) == 0L ||
            (System.currentTimeMillis() - p.getLong("at", 0L) > 86_400_000L && plays - p.getInt("plays", 0) >= 30)
        if (!due) return
        training = true
        scope.launch {
            try { train(c, plays) } catch (e: Throwable) { Log.w(TAG, "training failed: $e") } finally { training = false }
        }
    }

    private fun train(c: Context, plays: Int) {
        val t0 = System.currentTimeMillis()
        val db = RecoDb.get(c)
        val userId = RecoDb.userId(c)
        val playlists = db.seqs()
        // Your sessions: plays less than 30 minutes apart, skips left out, with their context words.
        // Each counts three times: your own listening matters more than strangers' playlists.
        val ctx = db.playCtx(userId, System.currentTimeMillis() - 180 * 86_400_000L)
        val sessions = sessions(db.plays(userId, sinceMs = System.currentTimeMillis() - 180 * 86_400_000L, limit = 20_000), ctx)
        val sentences = playlists + sessions + sessions + sessions
        if (sentences.size < 5) { Log.d(TAG, "too little to learn from yet"); return }
        val model = SongVec.train(sentences)
        if (model.isEmpty()) return
        db.putVecs(model)
        vectors = null
        prefs(c).edit().putLong("at", System.currentTimeMillis()).putInt("songs", model.keys.count { !it.startsWith(SongVec.CTX) })
            .putInt("sentences", playlists.size + sessions.size).putInt("plays", plays).apply()
        Log.d(TAG, "trained on ${playlists.size} playlists + ${sessions.size} sessions: ${model.size} words in ${System.currentTimeMillis() - t0} ms")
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
    fun sessionSteer(c: Context, userId: String): FloatArray? = runCatching {
        val all = vectors(c)
        if (all.isEmpty()) return null
        val recent = RecoDb.get(c).plays(userId, sinceMs = System.currentTimeMillis() - 3 * 3_600_000L, limit = 40)
            .drop(1) // the one playing now isn't finished or skipped yet
        SongVec.steer(recent.filter { !it.skipped }.mapNotNull { all[it.songId] }.take(10),
            recent.filter { it.skipped }.mapNotNull { all[it.songId] }.take(10))
    }.getOrNull()

    /** The point of "now" on the map (the context words of this moment), or null. */
    fun contextNow(c: Context): FloatArray? {
        val all = vectors(c)
        return SongVec.mean(ContextNow.tokens(c).mapNotNull { all[it] })
    }

    /** The [k] songs the model puts nearest [id]. */
    fun nearest(c: Context, id: String, k: Int): List<String> {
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

    fun tokens(c: Context): List<String> {
        val now = java.time.LocalDateTime.now()
        val weekend = now.dayOfWeek == java.time.DayOfWeek.SATURDAY || now.dayOfWeek == java.time.DayOfWeek.SUNDAY
        return tokens(now.hour, weekend, output(c))
    }

    private fun output(c: Context): String? = runCatching {
        val am = c.getSystemService(android.media.AudioManager::class.java) ?: return null
        val types = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
        when {
            types.any { it == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET } -> "bt"
            types.any { it == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET || it == android.media.AudioDeviceInfo.TYPE_USB_HEADSET } -> "wired"
            else -> "speaker"
        }
    }.getOrNull()
}
