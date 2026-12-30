package com.music.aalap.data.recommendation.engine

import kotlin.math.sqrt

/**
 * Which artists belong together for this listener: singers who share songs (duets, features,
 * composer and singer), and artists you listen to one after the other. Being popular isn't being
 * close: two artists you play a lot will meet by chance, so a link counts by how much of the
 * smaller artist's listening it explains. Pure, unit-tested.
 */
class ArtistLinks private constructor(private val near: Map<String, Map<String, Double>>) {

    /** 0..1: how close two artists (keys from [SongMatcher.artistKeys]) are; 1 for the same artist. */
    fun closeness(a: String, b: String): Double = when {
        a.isBlank() || b.isBlank() -> 0.0
        a == b -> 1.0
        else -> maxOf(near[a]?.get(b) ?: 0.0, near[b]?.get(a) ?: 0.0)
    }

    /** The artists closest to [a], closest first. */
    fun around(a: String): Map<String, Double> = near[a].orEmpty()

    companion object {
        val NONE = ArtistLinks(emptyMap())
        private const val SHARED_SONG = 1.0
        private const val HEARD_TOGETHER = 0.5
        /** Kept per artist, so a long history can't grow this without end. */
        private const val MAX_NEAR = 12
        private const val MIN_CLOSE = 0.15

        /**
         * [credits]: the artists of each song you know (one entry per song).
         * [inARow]: the main artists of songs you finished one after the other.
         */
        fun build(credits: Collection<List<String>>, inARow: Collection<Pair<String, String>>): ArtistLinks {
            val links = HashMap<String, HashMap<String, Double>>()
            fun link(a: String, b: String, w: Double) {
                if (a == b || a.isBlank() || b.isBlank()) return
                links.getOrPut(a) { HashMap() }.let { it[b] = (it[b] ?: 0.0) + w }
                links.getOrPut(b) { HashMap() }.let { it[a] = (it[a] ?: 0.0) + w }
            }
            // At most the first 5 names: a compilation crediting twenty singers says nothing about any two.
            credits.forEach { c ->
                val names = c.take(5)
                for (i in names.indices) for (j in i + 1 until names.size) link(names[i], names[j], SHARED_SONG)
            }
            inARow.forEach { (a, b) -> link(a, b, HEARD_TOGETHER) }
            val total = links.mapValues { it.value.values.sum() }
            return ArtistLinks(links.mapValues { (a, to) ->
                to.mapValues { (b, w) ->
                    val sure = w / (w + 2.0)                                           // one meeting is weak, four are strong
                    val share = w / minOf(total.getValue(a), total.getValue(b))        // …of the smaller artist's links
                    sqrt(sure * share)
                }.entries.filter { it.value >= MIN_CLOSE }.sortedByDescending { it.value }.take(MAX_NEAR).associate { it.key to it.value }
            }.filterValues { it.isNotEmpty() })
        }
    }
}

/** What you finish and skip, added up per language, era or genre. Pure, unit-tested. */
object Affinity {
    /** One play: [weight] is how much it says now (older plays fade), [heard] the share you listened to. */
    data class Heard(val skipped: Boolean, val heard: Double, val weight: Double)

    /** A skip takes off half of what a full listen adds: skipping Tamil songs lowers Tamil. */
    private const val SKIP = 0.5

    /** 0..1 per key (1 = your favourite). Keys you mostly skip are left out. */
    fun <K> of(plays: Collection<Pair<K, Heard>>): Map<K, Double> {
        val sum = HashMap<K, Double>()
        for ((k, p) in plays) {
            val w = if (p.skipped) -SKIP * p.weight else p.weight * (0.35 + 0.65 * p.heard.coerceIn(0.0, 1.0))
            sum[k] = (sum[k] ?: 0.0) + w
        }
        val top = sum.values.maxOrNull()?.takeIf { it > 0 } ?: return emptyMap()
        return sum.filterValues { it > 0 }.mapValues { it.value / top }
    }

    /**
     * How often an artist is skipped (0..1), pulled toward "not skipped" while there's little to go
     * on: two skips out of three used to count as firmly as twenty out of thirty.
     */
    fun skipRate(skips: Double, plays: Double): Double = if (plays <= 0) 0.0 else (skips / (plays + 2.0)).coerceIn(0.0, 1.0)

    /** The same artist all day tires, even a favourite: from the 6th play in half a day. */
    fun tired(playsToday: Int): Double = when { playsToday >= 12 -> 0.7; playsToday >= 6 -> 0.85; else -> 1.0 }
}
