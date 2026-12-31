package com.music.aalap.core

import io.ktor.client.HttpClient
import kotlin.coroutines.cancellation.CancellationException
import io.ktor.client.request.get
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
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CC_SHA1
import platform.CoreCrypto.CC_SHA1_DIGEST_LENGTH

/** A YouTube audio link the player can open (the User-Agent must be [YouTubeStream.USER_AGENT]). */
data class YouTubeAudio(val url: String, val itag: Int, val bitrate: Int, val durationMs: Long, val sizeBytes: Long = 0)

/** One YouTube Music search hit. */
data class YouTubeHit(val videoId: String, val title: String, val artists: String, val seconds: Int, val subtitle: String = "")

/** One song of YouTube Music's "Up next" list. [type] is e.g. MUSIC_VIDEO_TYPE_ATV (official audio) or _UGC (a user upload). */
data class YouTubeNext(val videoId: String, val title: String, val artists: String, val seconds: Int, val thumbnail: String, val type: String)

/**
 * YouTube audio on the iPhone, through YouTube's Apple Vision Pro player ("VISIONOS"): it answers
 * with plain m4a links that download in full with no proof-of-origin token and no scrambled
 * JavaScript to run. Probed 2026-12-23 on three songs (Tum Hi Ho, Kesariya, a 3.4 MB one): every
 * part of each file came back (206), with the iPhone player's own User-Agent too. The iPhone-app
 * player used before (IOS 20.10.4) stopped every song after its first megabyte (403), and the
 * web players need a token and their JavaScript run.
 */
object YouTubeStream {
    /** On: YouTube is the second source, after a quick JioSaavn match, as on Android. */
    var enabled = true

    /** Kept for the token experiments (docs/IOS_PORT.md); the Vision Pro player doesn't need one. */
    var minter: PoTokenMinter? = null
    // A time limit on every call: without one a stuck connection waited up to iOS's own 60 s
    // (and longer on a bad network), with the song showing "loading" all that time.
    private val http by lazy {
        HttpClient { install(io.ktor.client.plugins.HttpTimeout) { connectTimeoutMillis = 6_000; requestTimeoutMillis = 12_000 } }
    }
    private val json = Json { ignoreUnknownKeys = true }
    @kotlin.concurrent.Volatile private var visitorData: String? = null
    const val USER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"
    private const val WEB_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/141.0.0.0 Safari/537.36"
    private const val WEB_REMIX = """"clientName":"WEB_REMIX","clientVersion":"1.20260707.12.00","hl":"en","gl":"US""""
    private const val VISIONOS = """"clientName":"VISIONOS","clientVersion":"1.02","deviceMake":"Apple","deviceModel":"RealityDevice17,1","osName":"visionOS","osVersion":"26.5.23O471","hl":"en","gl":"IN""""

    private suspend fun visitor(): String {
        visitorData?.let { return it }
        val r = http.post("https://music.youtube.com/youtubei/v1/browse?prettyPrint=false") {
            header("Content-Type", "application/json"); header("Origin", "https://music.youtube.com"); header("User-Agent", WEB_UA)
            setBody("""{"context":{"client":{$WEB_REMIX}},"browseId":"FEmusic_home"}""")
        }.bodyAsText()
        return json.parseToJsonElement(r).jsonObject["responseContext"]!!.jsonObject["visitorData"]!!.jsonPrimitive.content
            .also { visitorData = it }
    }

    /**
     * Your YouTube Music sign-in (its cookies), from the app's sign-in page. With it, YouTube
     * Music's "Up next" radio is your own (what you play there shapes it), as on Android.
     * Audio never needs it.
     */
    var cookie: String = ""
    val signedIn: Boolean get() = sapisid() != null

    private fun sapisid(): String? = cookie.split(';').map { it.trim() }
        .firstOrNull { it.startsWith("SAPISID=") || it.startsWith("__Secure-3PAPISID=") }?.substringAfter('=')?.ifBlank { null }

    /**
     * Google's proof that a request comes from the signed-in page: SHA-1 of "time SAPISID origin".
     * The same header YouTube Music's own website sends (and Android's InnerTube client).
     */
    @OptIn(ExperimentalForeignApi::class)
    internal fun authHeader(sapisid: String, origin: String, nowSeconds: Long): String {
        val input = "$nowSeconds $sapisid $origin".encodeToByteArray()
        val out = UByteArray(CC_SHA1_DIGEST_LENGTH)
        input.usePinned { i -> out.usePinned { o -> CC_SHA1(if (input.isEmpty()) null else i.addressOf(0), input.size.toUInt(), o.addressOf(0)) } }
        return "SAPISIDHASH ${nowSeconds}_" + out.joinToString("") { it.toString(16).padStart(2, '0') }
    }

    /** What went wrong the last time, for the app's "not available" message and for debugging. */
    var lastError: String? = null

    /**
     * The video a song should play, when YouTube Music itself suggested it (the engine's picks):
     * that exact recording instead of a new search, as on Android (`SongPlayer.rememberVideoId`).
     * Keyed by the song's play link; bounded so it can't grow forever.
     */
    private val knownVideos = LinkedHashMap<String, String>()
    // Finding a song's audio and picking the next songs now run side by side (the song you tap no
    // longer waits behind the picking), and both use this list: one at a time here.
    private val knownLock = platform.Foundation.NSLock()
    private inline fun <T> known(block: () -> T): T { knownLock.lock(); try { return block() } finally { knownLock.unlock() } }
    fun rememberVideo(query: String, videoId: String) {
        if (query.isBlank() || videoId.isBlank()) return
        known {
            knownVideos.remove(query); knownVideos[query] = videoId
            while (knownVideos.size > 500) knownVideos.remove(knownVideos.keys.first())
        }
    }
    fun knownVideo(query: String): String? = known { knownVideos[query] }

    /** The best m4a audio link for [videoId], or null. */
    /**
     * A link that plays the whole song. YouTube hands out some links (about 2 in 5, measured on
     * 31 Dec 2026, at random) that give only the song's first 64 KB and refuse the rest (HTTP 403):
     * the iPhone's player then failed every time ("unknown error", the song skipped or stuck).
     * So each link is checked with a 2-byte read from the middle first, and a refused one is swapped
     * for a fresh one (new visitor session), up to three tries. Android checks its links the same way.
     */
    suspend fun audioUrl(videoId: String): YouTubeAudio? {
        repeat(3) { attempt ->
            val a = audioUrlOnce(videoId) ?: return null
            if (playsThrough(a)) return a
            lastError = "YouTube refused the full song (try ${attempt + 1})"
            visitorData = null
        }
        return null
    }

    private suspend fun playsThrough(a: YouTubeAudio): Boolean = try {
        val from = if (a.sizeBytes > 200_000) a.sizeBytes / 2 else 70_000
        kotlinx.coroutines.withTimeoutOrNull(3_000) {
            http.get(a.url) { header("Range", "bytes=$from-${from + 1}"); header("User-Agent", USER_AGENT) }.status.value
        }.let { it == null || it in 200..299 } // no answer in time: let the player try
    } catch (e: CancellationException) { throw e } catch (e: Exception) { true }

    private suspend fun audioUrlOnce(videoId: String): YouTubeAudio? = try {
        val vd = visitor()
        val body = """{"context":{"client":{$VISIONOS,"userAgent":"$USER_AGENT","visitorData":"$vd"}},"videoId":"$videoId","playbackContext":{"contentPlaybackContext":{"html5Preference":"HTML5_PREF_WANTS"}},"contentCheckOk":true,"racyCheckOk":true}"""
        val text = http.post("https://www.youtube.com/youtubei/v1/player?prettyPrint=false") {
            header("Content-Type", "application/json"); header("User-Agent", USER_AGENT); header("Origin", "https://www.youtube.com")
            header("X-YouTube-Client-Name", "101"); header("X-YouTube-Client-Version", "1.02"); header("X-Goog-Visitor-Id", vd)
            setBody(body)
        }.bodyAsText()
        pickAudio(json.parseToJsonElement(text).jsonObject).also {
            // A fresh visitor session next time, in case this one was turned away.
            if (it == null) { lastError = "YouTube gave no audio link"; visitorData = null }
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

    /** The YouTube Music video that is this song (same checks as [resolve]), or null. */
    suspend fun videoIdFor(title: String, artist: String, durationMs: Long): String? =
        bestHit(search(title, artist), title, artist, durationMs)?.videoId

    /**
     * YouTube Music's "Up next" radio for [videoId] (the RDAMVM mix): what its listeners play after
     * the song. Android's engine leans on this list first; the iPhone now asks it too. Read the same
     * way as Android's `YouTube.upNext`. Throws on a network error (the engine counts that source out).
     */
    suspend fun upNext(videoId: String): List<YouTubeNext> {
        val sid = sapisid()
        if (sid != null) {
            // Signed in: your own radio. If Google turns the sign-in down, the everyone-radio below still plays.
            runCatching { nextRequest(videoId, sid) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        return nextRequest(videoId, null)
    }

    private suspend fun nextRequest(videoId: String, sid: String?): List<YouTubeNext> {
        val text = http.post("https://music.youtube.com/youtubei/v1/next?prettyPrint=false") {
            header("Content-Type", "application/json"); header("Origin", "https://music.youtube.com"); header("User-Agent", WEB_UA)
            if (sid != null) {
                header("Cookie", cookie)
                header("Authorization", authHeader(sid, "https://music.youtube.com", com.music.aalap.nowMs() / 1000))
                header("X-Origin", "https://music.youtube.com")
            }
            setBody("""{"context":{"client":{$WEB_REMIX}},"videoId":"$videoId","playlistId":"RDAMVM$videoId"}""")
        }.bodyAsText()
        return parseUpNext(json.parseToJsonElement(text)).filter { it.videoId != videoId }
    }

    internal fun parseUpNext(root: JsonElement): List<YouTubeNext> {
        fun JsonElement?.obj() = this as? JsonObject
        fun JsonElement?.arr() = this as? JsonArray
        fun JsonElement?.str() = (this as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
        fun runsText(e: JsonElement?) = e.obj()?.get("runs").arr()?.joinToString("") { it.obj()?.get("text").str().orEmpty() }.orEmpty()
        val panel = root.obj()?.get("contents").obj()
            ?.get("singleColumnMusicWatchNextResultsRenderer").obj()
            ?.get("tabbedRenderer").obj()
            ?.get("watchNextTabbedResultsRenderer").obj()
            ?.get("tabs").arr()?.firstOrNull().obj()
            ?.get("tabRenderer").obj()?.get("content").obj()
            ?.get("musicQueueRenderer").obj()?.get("content").obj()
            ?.get("playlistPanelRenderer").obj()
            ?.get("contents").arr().orEmpty()
        return panel.mapNotNull { item ->
            val r = item.obj()?.get("playlistPanelVideoRenderer").obj() ?: return@mapNotNull null
            val id = r["videoId"].str() ?: return@mapNotNull null
            // Byline is "Artist • Album • Year" (or "Artist & Artist • …"): keep the artists.
            val byline = r["longBylineText"].obj()?.get("runs").arr().orEmpty().mapNotNull { it.obj()?.get("text").str() }
            val artists = byline.joinToString("").substringBefore(" • ").replace(" & ", ", ")
            val length = runsText(r["lengthText"]).split(":").mapNotNull { it.trim().toIntOrNull() }.fold(0) { acc, n -> acc * 60 + n }
            val thumb = r["thumbnail"].obj()?.get("thumbnails").arr()?.lastOrNull().obj()?.get("url").str().orEmpty()
            val type = r["navigationEndpoint"].obj()?.get("watchEndpoint").obj()
                ?.get("watchEndpointMusicSupportedConfigs").obj()?.get("watchEndpointMusicConfig").obj()
                ?.get("musicVideoType").str().orEmpty()
            YouTubeNext(id, runsText(r["title"]), artists, length, thumb, type)
        }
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
                    sizeBytes = it["contentLength"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L,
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
