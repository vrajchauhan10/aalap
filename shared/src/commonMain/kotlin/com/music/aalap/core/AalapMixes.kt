package com.music.aalap.core

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/** A "made for you" list: its songs, and a few covers for the card. */
data class AalapMix(val id: String, val title: String, val subtitle: String, val covers: List<String>, val tracks: List<AalapTrack>)

/**
 * Home mixes for the iPhone, built on the same engine as endless play (`smartNext`: your taste,
 * languages, session feel, skip memory) from what you played lately. The rules for picking seeds
 * and blending the answers are plain functions here, tested on all runtimes.
 */
object AalapMixes {
    /** [recent] is newest first. Returns "Your mix", "Because you played …" and "More like <artist>". */
    suspend fun build(recent: List<AalapTrack>, perMix: Int = 25): List<AalapMix> {
        val heard = recent.distinctBy { it.id }
        if (heard.isEmpty()) return emptyList()
        val exclude = heard.take(60).map { it.id }
        return coroutineScope {
            val yourSeeds = yourMixSeeds(heard)
            val your = async { yourSeeds.map { s -> async { AalapCore.smartNext(s, 14, exclude) } }.map { it.await() } }
            val because = async { AalapCore.smartNext(heard.first(), perMix, exclude) }
            val artists = topArtists(heard, 2).map { (name, seed) -> async { Triple(name, seed, AalapCore.smartNext(seed, perMix, exclude)) } }

            val out = ArrayList<AalapMix>()
            val blended = blend(your.await(), exclude.toSet(), perMix + 5)
            if (blended.size >= 8) out += mix("your", "Your mix", "Picked from what you've been playing", blended)
            val b = because.await().filter { it.id !in exclude }
            if (b.size >= 8) out += mix("because", "Because you played ${heard.first().title}", heard.first().artists, b)
            for (a in artists) {
                val (name, _, list) = a.await()
                val l = list.filter { it.id !in exclude }
                if (l.size >= 8) out += mix("artist:$name", "More like $name", "Songs in the same world", l)
            }
            out
        }
    }

    private fun mix(id: String, title: String, subtitle: String, tracks: List<AalapTrack>) =
        AalapMix(id, title, subtitle, tracks.map { it.imageUrl }.filter { it.isNotBlank() }.distinct().take(4), tracks)

    /** Up to three seeds spread over recent plays (latest, a few back, further back) so the mix isn't one moment. */
    internal fun yourMixSeeds(heard: List<AalapTrack>): List<AalapTrack> =
        listOf(0, 3, 8).mapNotNull { heard.getOrNull(it) }.distinctBy { it.id }.ifEmpty { listOf(heard.first()) }

    /** The artists played most in [heard], each with their most recent song as the seed. */
    internal fun topArtists(heard: List<AalapTrack>, n: Int): List<Pair<String, AalapTrack>> =
        heard.groupBy { it.artists.substringBefore(",").trim() }
            .filter { it.key.isNotBlank() && it.value.size >= 2 }
            .entries.sortedByDescending { it.value.size }
            .take(n).map { it.key to it.value.first() }

    /** Takes one song from each list in turn, skipping repeats and [exclude]d ids. */
    internal fun blend(lists: List<List<AalapTrack>>, exclude: Set<String>, cap: Int): List<AalapTrack> {
        val seen = HashSet(exclude); val out = ArrayList<AalapTrack>()
        var i = 0
        while (out.size < cap && lists.any { i < it.size }) {
            for (l in lists) {
                val t = l.getOrNull(i) ?: continue
                if (seen.add(t.id)) out += t
                if (out.size >= cap) break
            }
            i++
        }
        return out
    }
}
