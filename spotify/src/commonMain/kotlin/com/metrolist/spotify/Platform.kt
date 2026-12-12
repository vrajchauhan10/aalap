package com.metrolist.spotify

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig

// The few things the shared Spotify client needs from the phone's own system.
// Android (jvmMain) keeps exactly what it used before; iOS (iosMain) uses Apple's.

/** Milliseconds since 1970, from the phone's clock. */
internal expect fun currentTimeMillis(): Long

/** The phone's time zone id, e.g. "Asia/Kolkata". */
internal expect fun defaultTimeZoneId(): String

/** HMAC-SHA1 of [data] with [key] (used for the sign-in one-time code). */
internal expect fun hmacSha1(key: ByteArray, data: ByteArray): ByteArray

/**
 * An HTTP client on the phone's native networking (OkHttp on Android, NSURLSession on
 * iOS). Null timeouts mean the engine's own defaults, which is what Android used before.
 */
internal expect fun platformHttpClient(
    connectTimeoutMs: Long? = null,
    readTimeoutMs: Long? = null,
    writeTimeoutMs: Long? = null,
    block: HttpClientConfig<*>.() -> Unit = {},
): HttpClient

/**
 * A plain GET returning the body, off the main thread. Throws [Spotify.SpotifyException]
 * for a non-2xx answer. Sends [headers] plus the given User-Agent and JSON Accept headers.
 */
internal expect suspend fun platformHttpGet(url: String, headers: Map<String, String>, timeoutMs: Int): String
