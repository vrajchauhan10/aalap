package com.metrolist.spotify

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.engine.darwin.DarwinClientEngineConfig
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CCHmac
import platform.CoreCrypto.CC_SHA1_DIGEST_LENGTH
import platform.CoreCrypto.kCCHmacAlgSHA1
import platform.Foundation.NSDate
import platform.Foundation.NSTimeZone
import platform.Foundation.localTimeZone
import platform.Foundation.timeIntervalSince1970

internal actual fun currentTimeMillis(): Long = (NSDate().timeIntervalSince1970 * 1000).toLong()

internal actual fun defaultTimeZoneId(): String = NSTimeZone.localTimeZone.name

@OptIn(ExperimentalForeignApi::class)
internal actual fun hmacSha1(key: ByteArray, data: ByteArray): ByteArray {
    val out = ByteArray(CC_SHA1_DIGEST_LENGTH)
    // usePinned needs a non-empty array to take an address of; pad empties with one byte
    // and pass the real length (0) so the result is unchanged.
    val k = if (key.isEmpty()) ByteArray(1) else key
    val d = if (data.isEmpty()) ByteArray(1) else data
    k.usePinned { kp ->
        d.usePinned { dp ->
            out.usePinned { op ->
                CCHmac(kCCHmacAlgSHA1, kp.addressOf(0), key.size.toULong(), dp.addressOf(0), data.size.toULong(), op.addressOf(0))
            }
        }
    }
    return out
}

@Suppress("UNCHECKED_CAST")
internal actual fun platformHttpClient(
    connectTimeoutMs: Long?,
    readTimeoutMs: Long?,
    writeTimeoutMs: Long?,
    block: HttpClientConfig<*>.() -> Unit,
): HttpClient = HttpClient(Darwin) {
    engine {
        configureSession {
            // NSURLSession has one idle timeout per request; use the longest one given.
            listOfNotNull(connectTimeoutMs, readTimeoutMs, writeTimeoutMs).maxOrNull()?.let {
                setTimeoutIntervalForRequest(it / 1000.0)
            }
        }
    }
    (block as HttpClientConfig<DarwinClientEngineConfig>.() -> Unit)(this)
}

private val getClient by lazy { HttpClient(Darwin) { expectSuccess = false } }

// NSURLSession is already asynchronous, so no background dispatcher is needed here.
internal actual suspend fun platformHttpGet(url: String, headers: Map<String, String>, timeoutMs: Int): String {
    val resp = getClient.get(url) { headers.forEach { (k, v) -> header(k, v) } }
    val body = resp.bodyAsText()
    val code = resp.status.value
    if (code !in 200..299) throw Spotify.SpotifyException(code, "HTTP $code: $body")
    return body
}
