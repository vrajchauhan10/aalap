package com.music.aalap.core

import com.music.aalap.aesCbcDecrypt
import com.music.aalap.data.recommendation.engine.SongVersion
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.math.abs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Gaana as the last audio fallback (same rules as Android's `GaanaSource`): another large Indian
 * catalogue, streamed as HLS, which AVPlayer and ExoPlayer both play. Matched by title, artist
 * and length (±8 s); the link comes back AES-encrypted.
 */
object GaanaSource {
    private const val API = "https://gaana.com/apiv2"
    private const val KEY = "gy1t#b@jl(b\$wtme"
    private const val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    // A time limit, as JioSaavn's: Gaana is the last source, and a hung call held the song up.
    private val http by lazy {
        HttpClient { install(io.ktor.client.plugins.HttpTimeout) { connectTimeoutMillis = 5_000; requestTimeoutMillis = 10_000 } }
    }
    private val json = Json { ignoreUnknownKeys = true }

    /** Letters and digits only, brackets removed: "Paro (Unplugged)" → "paro". */
    internal fun norm(s: String): String {
        val sb = StringBuilder(); var depth = 0
        for (c in s.lowercase()) when {
            c == '(' || c == '[' -> depth++
            (c == ')' || c == ']') && depth > 0 -> depth--
            depth > 0 -> {}
            c.isLetterOrDigit() -> sb.append(c)
            else -> sb.append(' ')
        }
        return sb.toString().split(' ').filter { it.isNotBlank() }.joinToString(" ")
    }

    /** Shared words over the longer title: "Tere Liye" isn't "Tere Liye Hi Toh". */
    internal fun similarity(a: String, b: String): Float {
        val ta = norm(a).split(' ').filter { it.isNotBlank() }.toSet()
        val tb = norm(b).split(' ').filter { it.isNotBlank() }.toSet()
        if (ta.isEmpty() || tb.isEmpty()) return 0f
        return ta.intersect(tb).size.toFloat() / maxOf(ta.size, tb.size)
    }

    /** Whether a search row is the song asked for (title, same take, first artist named). */
    internal fun matches(wantTitle: String, wantArtist: String, rowTitle: String, rowArtists: String): Boolean {
        val firstArtist = norm(wantArtist.substringBefore(","))
        return similarity(wantTitle, rowTitle) >= 0.6f && SongVersion.same(wantTitle, rowTitle) &&
            (firstArtist.isBlank() || norm(rowArtists).contains(firstArtist))
    }

    /** The HLS link for the song, or null when Gaana doesn't have it. */
    suspend fun resolve(title: String, artist: String, durationSec: Int): String? = try {
        val query = "${norm(title)} ${artist.substringBefore(",").trim()}"
        val hits = search(query)
        var found: String? = null
        for (c in hits.filter { matches(title, artist, it.str("ti"), it.str("sti")) }.take(3)) {
            val detail = songDetail(c.str("seo")) ?: continue
            val dur = detail.str("duration").toIntOrNull() ?: 0
            if (durationSec > 0 && dur > 0 && abs(dur - durationSec) > 8) continue
            val urls = detail["urls"] as? JsonObject ?: continue
            val enc = listOf("high", "medium", "auto").firstNotNullOfOrNull { q ->
                (urls[q] as? JsonObject)?.str("message")?.ifBlank { null }
            } ?: continue
            val url = try { decrypt(enc) } catch (e: Exception) { null }
            if (url != null && url.startsWith("http")) { found = url; break }
        }
        found
    } catch (e: Exception) { null }

    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.contentOrNull.orEmpty()

    private suspend fun post(params: List<Pair<String, String>>): JsonObject {
        val text = http.post(API) {
            header("User-Agent", UA)
            params.forEach { (k, v) -> parameter(k, v) }
            // Gaana rejects POSTs that have no body length.
            setBody("")
        }.bodyAsText()
        return json.parseToJsonElement(text).jsonObject
    }

    private suspend fun search(query: String): List<JsonObject> {
        val groups = post(listOf("country" to "IN", "page" to "0", "secType" to "track", "type" to "search", "keyword" to query))["gr"] as? JsonArray
            ?: return emptyList()
        return groups.flatMap { g -> (g.jsonObject["gd"] as? JsonArray).orEmpty().map { it.jsonObject } }.filter { it.str("ty") == "Track" }
    }

    private suspend fun songDetail(seo: String): JsonObject? =
        (post(listOf("seokey" to seo, "type" to "songDetail"))["tracks"] as? JsonArray)?.firstOrNull()?.jsonObject

    /** Message = [offset digit][…][16-char IV at offset][base64 ciphertext]; AES-128-CBC. */
    @OptIn(ExperimentalEncodingApi::class)
    internal fun decrypt(message: String): String {
        val offset = message[0].digitToInt()
        val iv = message.substring(offset, offset + 16).encodeToByteArray()
        var data = message.substring(offset + 16)
        data += "=".repeat((4 - data.length % 4) % 4)
        return aesCbcDecrypt(KEY.encodeToByteArray(), iv, Base64.Mime.decode(data)).decodeToString().trim()
    }
}
