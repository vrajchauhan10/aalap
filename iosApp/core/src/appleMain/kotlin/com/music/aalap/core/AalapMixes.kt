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
        }.also { if (it.isNotEmpty()) save(it) }
    }

    // The last mixes made, kept between openings: Home shows them at once and swaps in new ones
    // when they're ready (they were only in memory, so every fresh start showed none for minutes).
    private val store get() = com.music.aalap.Kv.named("aalap_mixes")

    fun saved(): List<AalapMix> = runCatching {
        (kotlinx.serialization.json.Json.parseToJsonElement(store.getString("mixes") ?: "[]") as kotlinx.serialization.json.JsonArray).map { e ->
            val o = e as kotlinx.serialization.json.JsonObject
            fun s(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.content.orEmpty()
            AalapMix(s("id"), s("title"), s("subtitle"),
                (o["covers"] as kotlinx.serialization.json.JsonArray).map { (it as kotlinx.serialization.json.JsonPrimitive).content },
                (o["tracks"] as kotlinx.serialization.json.JsonArray).mapNotNull { AalapLibrary.track(it as kotlinx.serialization.json.JsonObject) })
        }
    }.getOrDefault(emptyList())

    private fun save(list: List<AalapMix>) = store.putString("mixes", kotlinx.serialization.json.buildJsonArray {
        list.forEach { x ->
            add(kotlinx.serialization.json.buildJsonObject {
                put("id", kotlinx.serialization.json.JsonPrimitive(x.id)); put("title", kotlinx.serialization.json.JsonPrimitive(x.title))
                put("subtitle", kotlinx.serialization.json.JsonPrimitive(x.subtitle))
                put("covers", kotlinx.serialization.json.JsonArray(x.covers.map { kotlinx.serialization.json.JsonPrimitive(it) }))
                put("tracks", kotlinx.serialization.json.JsonArray(x.tracks.map { AalapLibrary.songJson(it) }))
            })
        }
    }.toString())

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
