package com.music.aalap.core

import com.music.aalap.data.recommendation.engine.SongVersion
import com.music.aalap.desEcbDecrypt
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.encodeURLParameter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.abs

/**
 * JioSaavn as the audio source on iOS: the same matching rules as Android's
 * `JioSaavnSource.resolve` (title, artist, version and length must agree), on Ktor instead
 * of HttpURLConnection/org.json/android.text.Html. Android still uses its own copy.
 */
object SaavnResolver {
    data class Match(val url: String, val kbps: Int, val title: String, val artists: String, val durationSec: Int)

    private const val SEARCH =
        "https://www.jiosaavn.com/api.php?__call=search.getResults&_format=json&_marker=0&api_version=4&ctx=web6dot0&n=10&p=1&q="
    private val DES_KEY = "38346591".encodeToByteArray()
    private const val UA = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val http by lazy {
        HttpClient {
            install(HttpTimeout) { connectTimeoutMillis = 5_000; requestTimeoutMillis = 8_000 }
            expectSuccess = false
        }
    }

    private val VERSION_WORDS = listOf(
        "remix", "lofi", "lo-fi", "slowed", "reverb", "cover", "karaoke", "instrumental",
        "unplugged", "mashup", "8d", "sped up", "reprise", "live",
        "vocals", "acapella", "a cappella", "a capella", "beats", "ringtone",
    )

    private val ENTITY = Regex("&(#\\d+|#x[0-9a-fA-F]+|amp|quot|apos|lt|gt|nbsp);")

    /** JioSaavn titles come HTML-escaped ("Tum Hi Ho &quot;Aashiqui 2&quot;"). */
    internal fun clean(s: String): String = s.replace(ENTITY) { m ->
        when (val e = m.groupValues[1]) {
            "amp" -> "&"; "quot" -> "\""; "apos" -> "'"; "lt" -> "<"; "gt" -> ">"; "nbsp" -> " "
            else -> (if (e.startsWith("#x")) e.drop(2).toIntOrNull(16) else e.drop(1).toIntOrNull())
                ?.let { cp -> if (cp in 0..0xFFFF) cp.toChar().toString() else m.value } ?: m.value
        }
    }

    private fun norm(s: String) = clean(s).lowercase()
        .replace(Regex("""\(.*?\)|\[.*?]"""), " ")
        .replace(Regex("""\bfrom\b.*$"""), " ")
        .replace(Regex("""[^\p{L}\p{Nd}\p{Nl}\p{No} ]"""), " ")
        .replace(Regex("""\s+"""), " ").trim()

    private fun tokens(s: String) = norm(s).split(' ').filter { it.isNotBlank() }.toSet()

    internal fun titleSimilarity(a: String, b: String): Float {
        val ta = tokens(a); val tb = tokens(b)
        if (ta.isEmpty() || tb.isEmpty()) return 0f
        val inter = ta.intersect(tb).size.toFloat()
        return inter / minOf(ta.size, tb.size) * 0.7f + inter / ta.union(tb).size * 0.3f
    }

    private fun artistMatch(wanted: String, have: String): Boolean {
        val w = wanted.split(",", "&").map { norm(it) }.filter { it.isNotBlank() }
        val h = norm(have)
        return w.any { h.contains(it) || (h.length > 3 && it.contains(h)) }
    }

    private fun versionWords(s: String) = VERSION_WORDS.filter { clean(s).lowercase().contains(it) }.toSet()

    private fun JsonElement?.obj() = this as? JsonObject
    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.names(k: String) = (this[k] as? JsonArray).orEmpty().mapNotNull { it.obj()?.str("name") }

    /** Finds [title] by [artist] on JioSaavn; [relaxed] is the looser last-resort match. */
    suspend fun resolve(title: String, artist: String, durationSec: Int, relaxed: Boolean = false, maxKbps: Int = 320): Match? {
        val query = "${norm(title)} ${artist.substringBefore(",").trim()}".trim()
        val results = runCatching { search(query) }.getOrNull() ?: return null
        val wantVersion = versionWords(title)
        val best = results.mapNotNull { r ->
            val mi = r["more_info"].obj() ?: return@mapNotNull null
            val rTitle = clean(r.str("title"))
            val artists = mi["artistMap"].obj()?.let { am -> (am.names("primary_artists") + am.names("featured_artists")).joinToString(", ") }.orEmpty()
            val dur = mi.str("duration").toIntOrNull() ?: 0
            val enc = mi.str("encrypted_media_url").ifBlank { return@mapNotNull null }
            val sim = titleSimilarity(title, rTitle)
            val artistOk = artist.isBlank() || artistMatch(artist, artists)
            val durDiff = if (durationSec > 0 && dur > 0) abs(durationSec - dur) else -1
            val versionOk = versionWords(rTitle) == wantVersion && SongVersion.same(title, rTitle)
            val accepted = if (!relaxed) {
                sim >= 0.6f && artistOk && versionOk && (durDiff in 0..8 || durDiff == -1)
            } else {
                sim >= 0.5f && versionOk && (artistOk || durDiff in 0..5) && (durDiff in 0..20 || durDiff == -1)
            }
            if (!accepted) return@mapNotNull null
            val score = sim * 2f + (if (artistOk) 1f else 0f) + (if (versionOk) 0.5f else 0f) +
                (if (durDiff in 0..3) 1f else if (durDiff in 4..8) 0.5f else 0f)
            Triple(score, mi, Triple(rTitle, artists, dur to enc))
        }.maxByOrNull { it.first } ?: return null

        val (rTitle, artists, durEnc) = best.third
        val (dur, enc) = durEnc
        val has320 = best.second.str("320kbps") == "true"
        val base = runCatching { decrypt(enc) }.getOrNull() ?: return null
        for (kbps in (if (has320) listOf(320, 160, 96) else listOf(160, 96)).filter { it <= maxKbps }.ifEmpty { listOf(96) }) {
            val url = base.replace(Regex("""_(96|160|320)\.mp4"""), "_$kbps.mp4")
            if (reachable(url)) return Match(url, kbps, rTitle, artists, dur)
        }
        return null
    }

    private fun artistNames(mi: JsonObject?): String = mi?.get("artistMap").obj()?.let { am ->
        (am.names("primary_artists") + am.names("featured_artists")).distinct().joinToString(", ") { clean(it) }
    }.orEmpty()

    private fun JsonObject.toCandidate(): com.music.aalap.data.recommendation.engine.Candidate {
        val mi = this["more_info"].obj()
        return com.music.aalap.data.recommendation.engine.Candidate(
            title = clean(str("title")),
            artists = artistNames(mi).ifBlank { clean(str("subtitle")).substringBefore(" - ") },
            durationSec = mi?.str("duration")?.toIntOrNull() ?: 0,
            album = clean(mi?.str("album").orEmpty()),
            cover = str("image").replace("150x150", "500x500"),
            saavnId = str("id"),
            language = str("language"),
            explicit = str("explicit_content") == "1",
        )
    }

    /** JioSaavn's listing of a song (id + language), with the same strict matching as playback. */
    suspend fun findSong(title: String, artist: String, durationSec: Int): com.music.aalap.data.recommendation.engine.Candidate? {
        val results = runCatching { search("${norm(title)} ${artist.substringBefore(",").trim()}".trim()) }.getOrNull() ?: return null
        val wantVersion = versionWords(title)
        return results.filter { r ->
            val mi = r["more_info"].obj() ?: return@filter false
            val dur = mi.str("duration").toIntOrNull() ?: 0
            val durDiff = if (durationSec > 0 && dur > 0) abs(durationSec - dur) else -1
            titleSimilarity(title, clean(r.str("title"))) >= 0.6f &&
                (artist.isBlank() || artistMatch(artist, artistNames(mi))) &&
                versionWords(clean(r.str("title"))) == wantVersion &&
                (durDiff in 0..8 || durDiff == -1)
        }.maxByOrNull { titleSimilarity(title, clean(it.str("title"))) }?.toCandidate()
    }

    /** JioSaavn's song radio after [songId]: what its listeners hear next, best first. */
    suspend fun radio(songId: String, count: Int = 25): List<com.music.aalap.data.recommendation.engine.Candidate> {
        val api = "https://www.jiosaavn.com/api.php?_format=json&_marker=0&api_version=4&ctx=android&__call="
        suspend fun get(url: String) = json.parseToJsonElement(http.get(url) {
            header("User-Agent", UA); header("Accept", "application/json")
        }.bodyAsText()).obj()
        val station = get("${api}webradio.createEntityStation&entity_type=queue&entity_id=" + "[\"$songId\"]".encodeURLParameter())
            ?.str("stationid").orEmpty().ifBlank { return emptyList() }
        val body = get("${api}webradio.getSong&k=$count&next=1&stationid=${station.encodeURLParameter()}") ?: return emptyList()
        return (0 until count).mapNotNull { i -> body[i.toString()].obj()?.get("song").obj()?.toCandidate() }
            .filter { it.saavnId != songId && it.title.isNotBlank() }
    }

    private suspend fun search(query: String): List<JsonObject> {
        val body = http.get(SEARCH + query.encodeURLParameter()) {
            header("User-Agent", UA); header("Accept", "application/json")
        }.bodyAsText()
        return (json.parseToJsonElement(body).obj()?.get("results") as? JsonArray).orEmpty().mapNotNull { it.obj() }
    }

    @OptIn(ExperimentalEncodingApi::class)
    internal fun decrypt(encrypted: String): String =
        desEcbDecrypt(DES_KEY, Base64.Mime.decode(encrypted)).decodeToString().trim()

    private suspend fun reachable(url: String): Boolean = runCatching {
        http.head(url) { header("User-Agent", UA) }.status.value in 200..299
    }.getOrDefault(false)
}
