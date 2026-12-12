package com.music.aalap.core

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs

/** A YouTube audio link the player can open (the User-Agent must be [YouTubeStream.USER_AGENT]). */
data class YouTubeAudio(val url: String, val itag: Int, val bitrate: Int, val durationMs: Long)

/** One YouTube Music search hit. */
data class YouTubeHit(val videoId: String, val title: String, val artists: String, val seconds: Int, val subtitle: String = "")

/**
 * YouTube audio on the iPhone. The IOS app client (version 20.10.4: newer ones now answer with
 * only YouTube's own streaming format and no links) returns direct m4a links, but they stop after
 * the first megabyte unless the link carries a PO token (`&pot=`) bound to the visitor session;
 * [PoTokenMinter] makes that token on the phone. Probed 2026-12-12: without the token, bytes after
 * 1 MiB get 403.
 */
object YouTubeStream {
    /**
     * Off until YouTube accepts the token: today links minted here still stop after 1 MiB (403 after),
     * so using them would play ~30 s and stall. See docs/IOS_PORT.md.
     */
    var enabled = false

    /** Set at start-up by the app (the iPhone runs BotGuard in a hidden WKWebView). */
    var minter: PoTokenMinter? = null
    private val http by lazy { HttpClient() }
    private val json = Json { ignoreUnknownKeys = true }
    private var visitorData: String? = null
    const val USER_AGENT = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
    private const val WEB_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/141.0.0.0 Safari/537.36"
    private const val WEB_REMIX = """"clientName":"WEB_REMIX","clientVersion":"1.20260707.12.00","hl":"en","gl":"US""""

    private suspend fun visitor(): String {
        visitorData?.let { return it }
        val r = http.post("https://music.youtube.com/youtubei/v1/browse?prettyPrint=false") {
            header("Content-Type", "application/json"); header("Origin", "https://music.youtube.com"); header("User-Agent", WEB_UA)
            setBody("""{"context":{"client":{$WEB_REMIX}},"browseId":"FEmusic_home"}""")
        }.bodyAsText()
        return json.parseToJsonElement(r).jsonObject["responseContext"]!!.jsonObject["visitorData"]!!.jsonPrimitive.content
            .also { visitorData = it }
    }

    /** What went wrong the last time, for the app's "not available" message and for debugging. */
    var lastError: String? = null

    /** What the stream token is tied to: the visitor session ("visitor") or the video ("video"). */
    var potBinding = "video"

    /** The best m4a audio link for [videoId] (with the PO token added when [minter] is set), or null. */
    suspend fun audioUrl(videoId: String): YouTubeAudio? = try {
        val vd = visitor()
        val body = """{"context":{"client":{"clientName":"IOS","clientVersion":"20.10.4","deviceMake":"Apple","deviceModel":"iPhone16,2","osName":"iPhone","osVersion":"18.3.2.22D82","hl":"en","gl":"US","visitorData":"$vd"}},"videoId":"$videoId","contentCheckOk":true,"racyCheckOk":true}"""
        val text = http.post("https://www.youtube.com/youtubei/v1/player?prettyPrint=false") {
            header("Content-Type", "application/json"); header("User-Agent", USER_AGENT)
            header("X-YouTube-Client-Name", "5"); header("X-YouTube-Client-Version", "20.10.4"); header("X-Goog-Visitor-Id", vd)
            setBody(body)
        }.bodyAsText()
        val a = pickAudio(json.parseToJsonElement(text).jsonObject)
        if (a == null) { lastError = "YouTube gave no audio link"; null } else {
            val pot = minter?.let { m -> try { m.mint(if (potBinding == "video") videoId else vd) } catch (e: Exception) { lastError = "token: ${e.message}"; null } }
            if (pot != null) a.copy(url = a.url + "&pot=" + pot) else a
        }
    } catch (e: Exception) { lastError = e.message; null }

    /** The song's audio on YouTube: found by search, then checked against [durationMs] (within 5 s). */
    suspend fun resolve(title: String, artist: String, durationMs: Long): YouTubeAudio? {
        val hits = search(title, artist)
        val picks = LinkedHashSet<YouTubeHit>()
        bestHit(hits, title, artist, durationMs)?.let(picks::add)
        for (c in picks) {
            val a = audioUrl(c.videoId) ?: continue
            if (durationMs <= 0 || a.durationMs <= 0 || abs(a.durationMs - durationMs) <= 5_000) return a
        }
        return null
    }

    private suspend fun search(title: String, artist: String): List<YouTubeHit> = try {
        val q = json.encodeToString(kotlinx.serialization.serializer<String>(), "$title $artist")
        val text = http.post("https://music.youtube.com/youtubei/v1/search?prettyPrint=false") {
            header("Content-Type", "application/json"); header("Origin", "https://music.youtube.com"); header("User-Agent", WEB_UA)
            setBody("""{"context":{"client":{$WEB_REMIX}},"query":$q,"params":"EgWKAQIIAWoKEAkQBRAKEAMQBA=="}""")
        }.bodyAsText()
        parseHits(json.parseToJsonElement(text))
    } catch (e: Exception) { lastError = e.message; emptyList() }

    /** The highest-bitrate m4a (AAC) format: what AVPlayer plays natively. */
    internal fun pickAudio(player: JsonObject): YouTubeAudio? {
        if (player["playabilityStatus"]?.jsonObject?.get("status")?.jsonPrimitive?.contentOrNull != "OK") return null
        val all = player["streamingData"]?.jsonObject?.get("adaptiveFormats") as? JsonArray ?: return null
        return all.map { it.jsonObject }
            .filter { (it["mimeType"]?.jsonPrimitive?.contentOrNull ?: "").startsWith("audio/mp4") && it["url"] != null }
            .maxByOrNull { it["bitrate"]?.jsonPrimitive?.intOrNull ?: 0 }
            ?.let {
                YouTubeAudio(
                    url = it["url"]!!.jsonPrimitive.content, itag = it["itag"]!!.jsonPrimitive.int,
                    bitrate = it["bitrate"]?.jsonPrimitive?.intOrNull ?: 0,
                    durationMs = it["approxDurationMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                )
            }
    }

    /** Every song row of a YouTube Music search answer. */
    internal fun parseHits(root: JsonElement): List<YouTubeHit> {
        val out = ArrayList<YouTubeHit>()
        fun walk(e: JsonElement) {
            when (e) {
                is JsonObject -> {
                    e["musicResponsiveListItemRenderer"]?.jsonObject?.let { hit(it)?.let(out::add) }
                    e.values.forEach(::walk)
                }
                is JsonArray -> e.forEach(::walk)
                else -> {}
            }
        }
        walk(root)
        return out
    }

    private fun hit(r: JsonObject): YouTubeHit? {
        val id = r["playlistItemData"]?.jsonObject?.get("videoId")?.jsonPrimitive?.contentOrNull ?: return null
        val cols = r["flexColumns"] as? JsonArray ?: return null
        val texts = cols.map { c ->
            (c.jsonObject["musicResponsiveListItemFlexColumnRenderer"]?.jsonObject?.get("text")?.jsonObject?.get("runs") as? JsonArray)
                ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull ?: "" } ?: ""
        }
        if (texts.size < 2) return null
        val parts = texts[1].split(" • ")
        val secs = parts.lastOrNull()?.split(":")?.mapNotNull { it.trim().toIntOrNull() }
            ?.takeIf { it.size in 2..3 }?.fold(0) { a, n -> a * 60 + n } ?: 0
        return YouTubeHit(id, texts[0], parts.firstOrNull() ?: "", secs, texts[1])
    }

    /**
     * The row that's the same song: the artist is named, and the length is within 5 s when both are
     * known (a different edit or a live version nearly always differs). Title match breaks ties.
     */
    internal fun bestHit(hits: List<YouTubeHit>, title: String, artist: String, durationMs: Long): YouTubeHit? {
        fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        val t = norm(title); val a = norm(artist.split(",", "&").first())
        return hits.map { h ->
            var score = 0
            if (norm(h.title) == t) score += 3 else if (t in norm(h.title) || norm(h.title) in t) score += 1
            if (a.isNotEmpty() && a in norm(h.artists)) score += 3
            if (durationMs > 0 && h.seconds > 0) { if (abs(h.seconds - durationMs / 1000) <= 5) score += 3 else score -= 4 }
            h to score
        }.filter { it.second >= 5 }.maxByOrNull { it.second }?.first
    }
}
