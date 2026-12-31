package com.music.aalap.core

import com.music.aalap.Kv
import com.music.aalap.data.entity.SongsModel
import com.music.aalap.data.recommendation.engine.Diversifier
import com.music.aalap.data.recommendation.engine.Feedback
import com.music.aalap.data.recommendation.engine.LanguageFilter
import com.music.aalap.data.recommendation.engine.MixClean
import com.music.aalap.data.recommendation.engine.Personalizer
import com.music.aalap.data.recommendation.engine.QueueEngine
import com.music.aalap.data.recommendation.engine.RecoDb
import com.music.aalap.data.recommendation.engine.SongBridge
import com.music.aalap.nowMs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import kotlin.random.Random

/** One song in today's 30, with why it's there ("Trending", "Top hit", "Your taste", "Liked"). */
data class AalapTodaySong(val track: AalapTrack, val reason: String, val matches: Boolean)

/**
 * Aaj ka Aalap on the iPhone: the same recipe as Android's `HomeMixes.todayPlaylist`. 30 songs, new
 * every day: about 8 trending now, 7 of today's top hits, 9 new songs for your taste and 6 of your
 * likes, each group picked closest to your taste, interleaved so no artist repeats, only your
 * languages and nothing you blocked. Built once a day (a full list is kept until tomorrow).
 */
object AalapToday {
    private const val TOP50_INDIA = "37i9dQZEVXbLZ52XmnySJg"
    private const val TOP50_GLOBAL = "37i9dQZEVXbMDoHDwVN2tF"
    private const val VIRAL50_INDIA = "37i9dQZF1DXbVhgADFy3im" // Spotify's "Trending Now India"
    private val store get() = Kv.named("aalap_today")
    private val json = Json { ignoreUnknownKeys = true }

    /** Today's date on this phone, e.g. "2026-12-24": the list changes when it does. */
    fun today(): String = NSDateFormatter().apply { dateFormat = "yyyy-MM-dd" }.stringFromDate(NSDate())

    /** Today's list if it was already built today, else empty (instant, for the Home card). */
    /** The last list kept, from any day: Home shows it at once while today's is made (it showed
     *  nothing until the new list was ready, a minute or more after days away). */
    fun cached(): List<AalapTodaySong> = read("today")

    /** When today's list was built (ms since 1970), 0 if not yet. */
    fun updatedAt(): Long = if (store.getString("stamp") == today()) store.getLong("at") else 0L

    suspend fun playlist(force: Boolean = false): List<AalapTodaySong> = try {
        build(force)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        cached()
    }

    private suspend fun build(force: Boolean): List<AalapTodaySong> = coroutineScope {
        val stamp = today()
        if (!force) cached().takeIf { it.size >= 25 }?.let { list ->
            return@coroutineScope Feedback.keepBy(null, list) { AalapCore.modelOf(it.track) }
        }
        QueueEngine.ensureImported(null)
        val rnd = Random(stamp.hashCode().toLong())
        val trendingJob = async { chart(VIRAL50_INDIA) }
        val topJob = async { (chart(TOP50_INDIA) + chart(TOP50_GLOBAL).take(20)).distinctBy { it.id } }
        val tasteJob = async { runCatching { QueueEngine.freshPicks(null, salt = stamp.hashCode().toLong() + 7, limit = 20) }.getOrDefault(emptyList()).map(::trackOf) }
        val liked = likes()

        val trending = pick(trendingJob.await(), 8, 18, rnd)
        val top = pick(topJob.await().filter { t -> trending.none { it.id == t.id } }, 7, 16, rnd)
        val taste = tasteJob.await().take(9)
        // Likes: weighted to recent ones, a few older gems.
        val likes = liked.take(30).shuffled(rnd).take(4) + liked.drop(30).shuffled(rnd).take(2)

        val groups = listOf(taste.map { it to "Your taste" }, trending.map { it to "Trending" }, likes.map { it to "Liked" }, top.map { it to "Top hit" })
        val mixed = ArrayList<Pair<AalapTrack, String>>()
        for (i in 0 until 10) groups.forEach { g -> g.getOrNull(i)?.let(mixed::add) }
        // "Kesariya" and "Kesariya (From …)" are one song; a remix or lofi take of it isn't the song.
        val sameSong: (Pair<AalapTrack, String>) -> String = { MixClean.songKey(it.first.title, it.first.artists) }
        val unique = mixed.filterNot { MixClean.altered(it.first.title, it.first.album) }.distinctBy(sameSong).toMutableList()
        // Short of 30: top up from the rest of each pool, so the list is a full 30 when songs exist.
        if (unique.size < 30) {
            val seen = unique.mapTo(HashSet(), sameSong)
            val spare = tasteJob.await().drop(9).map { it to "Your taste" } + trendingJob.await().map { it to "Trending" } +
                topJob.await().map { it to "Top hit" } + liked.shuffled(rnd).map { it to "Liked" }
            for (s in spare) {
                if (unique.size >= 30) break
                if (seen.add(sameSong(s))) unique += s
            }
        }
        val model: (Pair<AalapTrack, String>) -> SongsModel = { AalapCore.modelOf(it.first) }
        val ordered = Diversifier.spreadArtists(LanguageFilter.keepBy(null, Feedback.keepBy(null, unique, model), model)) { it.first.artists }.take(30)
        // Mark songs that fit your taste closely, whatever brought them in.
        val profile = Personalizer.profile(null)
        val db = RecoDb.get(null)
        val result = ordered.map { (t, why) ->
            val score = runCatching {
                profile.taste(SongBridge.toCandidate(AalapCore.modelOf(t)), db.songBySpotifyId(AalapCore.spotifyIdOf(t.id))?.id)
            }.getOrDefault(0.0)
            AalapTodaySong(t, why, why == "Your taste" || why == "Liked" || score >= 0.3)
        }
        // Only a full list is kept for the day; a short one (charts didn't load) is rebuilt next time.
        if (result.size >= 25 && trending.isNotEmpty() && top.isNotEmpty()) {
            write("today", result)
            store.putString("stamp", stamp); store.putLong("at", nowMs())
        }
        result
    }

    /** The [n] of [pool] best for your taste, shuffled by the day so the list changes daily. */
    private fun pick(list: List<AalapTrack>, n: Int, pool: Int, rnd: Random): List<AalapTrack> {
        val byId = list.associateBy { AalapCore.appIdOf(it.id) }
        return QueueEngine.rerank(null, list.map(AalapCore::modelOf), familiar = 0.3f)
            .mapNotNull { byId[it.id] }.take(pool).shuffled(rnd).take(n)
    }

    /** Your likes in Aalap, then your Spotify likes (signed in), newest first, as on Android. */
    private suspend fun likes(): List<AalapTrack> {
        val own = AalapLibrary.likes()
        val spotify = if (AalapCore.isLoggedIn()) AalapCore.open(AalapCollection("liked", "liked", "Liked Songs", "", "")) else emptyList()
        return (own + spotify).distinctBy { it.id }
    }

    /** A chart's songs, cached for the day (empty results aren't kept). */
    private suspend fun chart(id: String): List<AalapTrack> {
        val key = "chart.$id"
        if (store.getString("$key.stamp") == today()) read(key).map { it.track }.takeIf { it.isNotEmpty() }?.let { return it }
        val songs = AalapCore.open(AalapCollection(id, "playlist", "", "", "")).take(50)
        if (songs.isNotEmpty()) {
            write(key, songs.map { AalapTodaySong(it, "", false) })
            store.putString("$key.stamp", today())
        }
        return songs
    }

    private fun trackOf(s: SongsModel) =
        AalapTrack(AalapCore.trackIdOf(s.spotifyTrackId, s.id), s.title, s.singer, s.album, s.coverUri, s.durationMs.toLong(), s.explicit)

    private fun write(key: String, list: List<AalapTodaySong>) = store.putString(key, buildJsonArray {
        list.forEach { t -> add(buildJsonObject { put("song", AalapLibrary.songJson(t.track)); put("why", t.reason); put("match", t.matches) }) }
    }.toString())

    private fun read(key: String): List<AalapTodaySong> = runCatching {
        (json.parseToJsonElement(store.getString(key) ?: "[]") as JsonArray).mapNotNull { e ->
            val o = e.jsonObject
            AalapLibrary.track(o["song"]!!.jsonObject)?.let { t ->
                AalapTodaySong(t, o["why"]?.jsonPrimitive?.content.orEmpty(), o["match"]?.jsonPrimitive?.boolean ?: false)
            }
        }
    }.getOrDefault(emptyList())
}
