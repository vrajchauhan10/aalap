package com.music.aalap.data.recommendation.engine

import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Aalap's music model: a small neural embedding (skip-gram with negative sampling, the
 * "word2vec" method) that places every song as a point on a map, so that songs people put
 * together sit close. It learns from "sentences": the playlists the [Trainer] reads (what
 * thousands of listeners grouped as one mood or style) and your own listening sessions (counted
 * more). Context words ("ctx:night", "ctx:bt"…) in your sessions are learned the same way, so
 * the model also knows where your mornings, nights or car rides sit on the map.
 *
 * Pure Kotlin (no Android), deterministic for a seed, unit-tested. A few seconds on a phone
 * for tens of thousands of songs; the result is small (24 numbers a song).
 */
object SongVec {
    const val DIM = 24

    data class Params(
        val dim: Int = DIM,
        val window: Int = 4,
        val negatives: Int = 5,
        val epochs: Int = 4,
        val learningRate: Float = 0.025f,
        val minCount: Int = 2,
        val maxVocab: Int = 25_000,
        val seed: Long = 7L,
    )

    /**
     * Trains on [sentences] (each a list of song ids / context words, in listening order) and
     * returns each word's vector, normalised to length 1. Words seen fewer than minCount times
     * are left out.
     */
    fun train(sentences: List<List<String>>, p: Params = Params()): Map<String, FloatArray> {
        val counts = HashMap<String, Int>()
        sentences.forEach { s -> s.forEach { counts[it] = (counts[it] ?: 0) + 1 } }
        val vocab = counts.entries.filter { it.value >= p.minCount }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(p.maxVocab).map { it.key }
        if (vocab.size < 3) return emptyMap()
        val index = HashMap<String, Int>(vocab.size * 2).apply { vocab.forEachIndexed { i, w -> put(w, i) } }
        val v = vocab.size; val d = p.dim
        val rnd = kotlin.random.Random(p.seed)
        val wIn = FloatArray(v * d) { (rnd.nextFloat() - 0.5f) / d }
        val wOut = FloatArray(v * d)
        // Negative samples drawn by frequency^0.75 (common songs are drawn more, not too much).
        val table = IntArray(minOf(1_000_000, v * 50))
        run {
            val pw = DoubleArray(v) { (counts[vocab[it]] ?: 1).toDouble().pow(0.75) }
            val total = pw.sum(); var i = 0; var cum = pw[0] / total
            for (a in table.indices) {
                table[a] = i
                if (a.toDouble() / table.size > cum && i < v - 1) { i++; cum += pw[i] / total }
            }
        }
        val ids = sentences.map { s -> s.mapNotNull { index[it] } }.filter { it.size >= 2 }
        val totalSteps = (p.epochs * ids.sumOf { it.size }).coerceAtLeast(1)
        var done = 0
        val grad = FloatArray(d)
        repeat(p.epochs) {
            for (s in ids) {
                for (pos in s.indices) {
                    val lr = maxOf(p.learningRate * 0.0001f, p.learningRate * (1f - done.toFloat() / totalSteps))
                    done++
                    val center = s[pos]
                    val win = 1 + rnd.nextInt(p.window)
                    for (o in maxOf(0, pos - win)..minOf(s.size - 1, pos + win)) {
                        if (o == pos) continue
                        val ctx = s[o]
                        grad.fill(0f)
                        for (n in 0..p.negatives) {
                            val target: Int; val label: Float
                            if (n == 0) { target = center; label = 1f } else {
                                target = table[rnd.nextInt(table.size)]
                                if (target == center) continue
                                label = 0f
                            }
                            var dot = 0f
                            val ci = ctx * d; val ti = target * d
                            for (k in 0 until d) dot += wIn[ci + k] * wOut[ti + k]
                            val g = (label - sigmoid(dot)) * lr
                            for (k in 0 until d) { grad[k] += g * wOut[ti + k]; wOut[ti + k] += g * wIn[ci + k] }
                        }
                        val ci = ctx * d
                        for (k in 0 until d) wIn[ci + k] += grad[k]
                    }
                }
            }
        }
        // Every vector shares a common direction (all songs are "music"): take it away so what's left
        // is what sets each song apart (otherwise all songs look alike, 0.95+).
        val avg = FloatArray(d)
        for (i in 0 until v) for (k in 0 until d) avg[k] += wIn[i * d + k] / v
        return vocab.indices.associate { i -> vocab[i] to normalise(FloatArray(d) { wIn[i * d + it] - avg[it] }) }
    }

    private fun sigmoid(x: Float): Float = when {
        x > 6f -> 1f
        x < -6f -> 0f
        else -> (1.0 / (1.0 + exp(-x.toDouble()))).toFloat()
    }

    fun normalise(v: FloatArray): FloatArray {
        var n = 0.0; for (x in v) n += x * x
        val len = sqrt(n).toFloat()
        return if (len <= 0f) v else FloatArray(v.size) { v[it] / len }
    }

    /** Cosine similarity (-1..1) of two vectors of length 1. */
    fun cos(a: FloatArray?, b: FloatArray?): Double {
        if (a == null || b == null || a.size != b.size) return 0.0
        var s = 0.0; for (i in a.indices) s += a[i] * b[i]
        return s
    }

    /** The average direction of [vs] (length 1), or null with none. */
    fun mean(vs: List<FloatArray>): FloatArray? {
        if (vs.isEmpty()) return null
        val out = FloatArray(vs[0].size)
        vs.forEach { v -> for (i in out.indices) out[i] += v[i] }
        return normalise(out)
    }

    /**
     * Your session's direction: towards the songs you finished, away from the ones you skipped
     * (a skip counts a bit more: it's a clear "not now"). Null with neither.
     */
    fun steer(finished: List<FloatArray>, skipped: List<FloatArray>): FloatArray? {
        val f = mean(finished); val s = mean(skipped)
        if (f == null && s == null) return null
        val d = (f ?: s)!!.size
        val out = FloatArray(d) { (f?.get(it) ?: 0f) - 1.2f * (s?.get(it) ?: 0f) }
        return normalise(out)
    }

    /** The [k] words nearest [v] among [all] (by cosine), excluding [exclude]. */
    fun nearest(v: FloatArray, all: Map<String, FloatArray>, k: Int, exclude: Set<String> = emptySet()): List<Pair<String, Double>> {
        // The k best so far, kept sorted weakest-first (k is small; a heap isn't needed).
        val top = ArrayList<Pair<String, Double>>(k + 1)
        for ((id, w) in all) {
            if (id in exclude || id.startsWith(CTX)) continue
            val c = cos(v, w)
            if (top.size < k || c > top[0].second) {
                if (top.size >= k) top.removeAt(0)
                var i = 0
                while (i < top.size && top[i].second < c) i++
                top.add(i, id to c)
            }
        }
        return top.reversed()
    }

    const val CTX = "ctx:"

    /** Vectors as bytes (to store) and back. */
    fun toBytes(v: FloatArray): ByteArray = floatsToBytes(v)
    fun fromBytes(b: ByteArray): FloatArray = bytesToFloats(b)
}
