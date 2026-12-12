package com.music.aalap.core

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.encodeURLParameter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.abs

data class AalapLyricLine(val startMs: Long, val text: String)

/** [synced] lyrics have a start time per line (they scroll with the song). */
data class AalapLyrics(val synced: Boolean, val lines: List<AalapLyricLine>, val source: String)

data class AalapArtistPage(
    val id: String,
    val name: String,
    val imageUrl: String,
    val monthlyListeners: Long,
    val biography: String,
    val topTracks: List<AalapTrack>,
    val releases: List<AalapCollection>,
    val related: List<AalapCollection>,
)

/** A newer iOS build on GitHub: [ipaUrl] is what SideStore installs. */
data class AalapUpdate(val version: String, val notes: String, val ipaUrl: String, val pageUrl: String)

/** Small HTTP + JSON helpers for the non-Spotify services (LRCLIB, GitHub). */
internal object Web {
    val json = Json { ignoreUnknownKeys = true; isLenient = true }
    val http by lazy {
        HttpClient {
            install(HttpTimeout) { connectTimeoutMillis = 6_000; requestTimeoutMillis = 10_000 }
            expectSuccess = false
        }
    }

    suspend fun getJson(url: String, ua: String): kotlinx.serialization.json.JsonElement? {
        val r = http.get(url) { header("User-Agent", ua); header("Accept", "application/json") }
        if (r.status.value !in 200..299) return null
        return json.parseToJsonElement(r.bodyAsText())
    }

    fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    fun JsonObject.d(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull
    fun JsonObject.b(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull
}

/** LRCLIB (free, no key): the lyrics fallback Android uses when Spotify has none. */
internal object Lrclib {
    private const val BASE = "https://lrclib.net/api"
    private const val UA = "Aalap (iOS music app)"
    private val featTag = Regex("""\s*[(\[][^)\]]*(feat\.?|ft\.?|with )[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    private val bracketTag = Regex("""\s*[(\[][^)\]]*(remaster|remastered|live|version|edit|mono|stereo|deluxe|bonus)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    private val lrcLine = Regex("""^\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?](.*)$""")

    fun cleanTitle(title: String) = title.substringBefore(" - ").replace(featTag, "").replace(bracketTag, "").trim()

    /** "[01:23.45] words" lines → timed lines (several stamps on one line are rare; first wins). */
    fun parseLrc(lrc: String): List<AalapLyricLine> = lrc.lines().mapNotNull { raw ->
        val m = lrcLine.find(raw.trim()) ?: return@mapNotNull null
        val (mm, ss, frac, text) = m.destructured
        val ms = when (frac.length) { 0 -> 0; 1 -> frac.toInt() * 100; 2 -> frac.toInt() * 10; else -> frac.take(3).toInt() }
        AalapLyricLine(mm.toLong() * 60_000 + ss.toLong() * 1000 + ms, text.trim())
    }

    private fun from(o: JsonObject): AalapLyrics? = with(Web) {
        o.s("syncedLyrics")?.takeIf { it.isNotBlank() }?.let { parseLrc(it) }?.takeIf { it.isNotEmpty() }
            ?.let { return AalapLyrics(true, it, "LRCLIB") }
        o.s("plainLyrics")?.takeIf { it.isNotBlank() }
            ?.let { AalapLyrics(false, it.lines().map { l -> AalapLyricLine(0, l) }, "LRCLIB") }
    }

    suspend fun find(title: String, artist: String, album: String, durationSec: Int): AalapLyrics? = with(Web) {
        val t = cleanTitle(title)
        val a = artist.substringBefore(",").trim()
        val exact = "$BASE/get?track_name=${t.encodeURLParameter()}&artist_name=${a.encodeURLParameter()}" +
            "&album_name=${album.encodeURLParameter()}" + (if (durationSec > 0) "&duration=$durationSec" else "")
        (runCatching { getJson(exact, UA) }.getOrNull() as? JsonObject)?.let { from(it) }?.let { return it }
        val hits = runCatching { getJson("$BASE/search?track_name=${t.encodeURLParameter()}&artist_name=${a.encodeURLParameter()}", UA) }
            .getOrNull() as? JsonArray ?: return null
        hits.mapNotNull { it as? JsonObject }
            .filter { durationSec <= 0 || abs((it.d("duration") ?: 0.0) - durationSec) <= 4 }
            .sortedByDescending { !it.s("syncedLyrics").isNullOrBlank() }
            .firstNotNullOfOrNull { from(it) }
    }
}
