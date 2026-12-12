package com.music.aalap.core

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * Runs JavaScript in a hidden web page that has `po_token.html` loaded (the iPhone's WKWebView;
 * Android uses its own WebView class). [run] executes [body] as an async function body and
 * returns what it `return`s as text; it throws when the script fails.
 */
interface PoTokenJs {
    suspend fun run(body: String): String
}

/**
 * YouTube's proof-of-origin token ("PO token"), the same steps Android's `PoTokenWebView` does:
 * ask Google for a BotGuard challenge, run it in the web page, send its answer back for an
 * integrity token, then mint short tokens bound to a visitor session or a video. Without them
 * YouTube cuts audio downloads off after the first megabyte. Network and parsing are here once;
 * only the web page is platform-specific. Steps and constants mirror Android's, with a
 * different identity string (the page is not Chrome on Android).
 */
class PoTokenMinter(private val js: PoTokenJs, private val http: HttpClient) {
    constructor(js: PoTokenJs) : this(js, HttpClient())

    private val lock = Mutex()
    private var expiresAtMs = 0L
    private var ready = false

    /** True when a minter exists and has more than the safety margin left. */
    val isReady: Boolean get() = ready && com.music.aalap.nowMs() < expiresAtMs

    /** Sets the page up (3 requests, a few seconds). Throws if Google or the page refuses. */
    suspend fun start() = lock.withLock { setUp() }

    /** A token for [identifier]: the visitor data for the session token, a video id for a player token. */
    suspend fun mint(identifier: String): String = lock.withLock {
        if (!isReady) setUp()
        val out = js.run("const t = await obtainPoToken(${stringToU8(identifier)}); return t.join(',');")
        u8ToBase64(out)
    }

    private suspend fun setUp() {
        ready = false
        val challenge = post("https://www.youtube.com/api/jnn/v1/Create", "[ \"$REQUEST_KEY\" ]")
        val data = parseChallengeData(challenge)
        val botguard = js.run(
            "const data = $data; const r = await runBotGuard(data); window.webPoSignalOutput = r.webPoSignalOutput; return r.botguardResponse;",
        )
        val it = post("https://www.youtube.com/api/jnn/v1/GenerateIT", "[ \"$REQUEST_KEY\", \"${botguard.replace("\"", "\\\"")}\" ]")
        val (u8, seconds) = parseIntegrityTokenData(it)
        js.run("await createPoTokenMinter(window.webPoSignalOutput, $u8); return 'ok';")
        // Ten minutes of margin, as on Android.
        expiresAtMs = com.music.aalap.nowMs() + (seconds - 600) * 1000
        ready = true
    }

    private suspend fun post(url: String, body: String): String {
        val r = http.post(url) {
            header("User-Agent", USER_AGENT)
            header("Accept", "application/json")
            header("Content-Type", "application/json+protobuf")
            header("x-goog-api-key", GOOGLE_API_KEY)
            header("x-user-agent", "grpc-web-javascript/0.1")
            setBody(body)
        }
        if (!r.status.isSuccess()) throw IllegalStateException("PO token: ${r.status.value} from ${url.substringAfterLast('/')}")
        return r.bodyAsText()
    }

    companion object {
        const val GOOGLE_API_KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw"
        const val REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.3"

        /** The challenge Google sends (maybe scrambled) as the object `runBotGuard` expects. */
        fun parseChallengeData(raw: String): String {
            val scrambled = Json.parseToJsonElement(raw).jsonArray
            val c = if (scrambled.size > 1 && scrambled[1].jsonPrimitive.isString) {
                Json.parseToJsonElement(descramble(scrambled[1].jsonPrimitive.content)).jsonArray
            } else scrambled[0].jsonArray
            fun firstString(e: kotlinx.serialization.json.JsonElement) =
                e.takeIf { it !is JsonNull }?.jsonArray?.find { it.jsonPrimitive.isString } ?: JsonNull
            return Json.encodeToString(JsonObject.serializer(), JsonObject(mapOf(
                "messageId" to JsonPrimitive(c[0].jsonPrimitive.content),
                "interpreterJavascript" to JsonObject(mapOf(
                    "privateDoNotAccessOrElseSafeScriptWrappedValue" to firstString(c[1]),
                    "privateDoNotAccessOrElseTrustedResourceUrlWrappedValue" to firstString(c[2]),
                )),
                "interpreterHash" to JsonPrimitive(c[3].jsonPrimitive.content),
                "program" to JsonPrimitive(c[4].jsonPrimitive.content),
                "globalName" to JsonPrimitive(c[5].jsonPrimitive.content),
                "clientExperimentsStateBlob" to JsonPrimitive(c[7].jsonPrimitive.content),
            )))
        }

        /** The integrity token as JavaScript `new Uint8Array([...])` text, and its lifetime in seconds. */
        fun parseIntegrityTokenData(raw: String): Pair<String, Long> {
            val a: JsonArray = Json.parseToJsonElement(raw).jsonArray
            return newUint8Array(decode(a[0].jsonPrimitive.content)) to a[1].jsonPrimitive.long
        }

        fun stringToU8(s: String): String = newUint8Array(s.encodeToByteArray())

        /** "97,98,99" (what `Uint8Array.toString()` gives) → YouTube's URL-safe base64. */
        @OptIn(ExperimentalEncodingApi::class)
        fun u8ToBase64(csv: String): String {
            val bytes = ByteArray(csv.split(",").size) { csv.split(",")[it].trim().toInt().toByte() }
            return Base64.encode(bytes).replace('+', '-').replace('/', '_')
        }

        private fun descramble(s: String): String =
            decode(s).map { (it + 97).toByte() }.toByteArray().decodeToString()

        @OptIn(ExperimentalEncodingApi::class)
        private fun decode(s: String): ByteArray =
            Base64.decode(s.replace('-', '+').replace('_', '/').replace('.', '='))

        private fun newUint8Array(b: ByteArray) = "new Uint8Array([" + b.joinToString(",") { (it.toInt() and 0xff).toString() } + "])"
    }
}
