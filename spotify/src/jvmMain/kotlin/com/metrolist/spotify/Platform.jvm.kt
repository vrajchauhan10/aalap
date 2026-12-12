package com.metrolist.spotify

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.engine.okhttp.OkHttpConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal actual fun currentTimeMillis(): Long = System.currentTimeMillis()

internal actual fun defaultTimeZoneId(): String = java.util.TimeZone.getDefault().id

internal actual fun hmacSha1(key: ByteArray, data: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA1").run {
        init(SecretKeySpec(key, "HmacSHA1"))
        doFinal(data)
    }

@Suppress("UNCHECKED_CAST")
internal actual fun platformHttpClient(
    connectTimeoutMs: Long?,
    readTimeoutMs: Long?,
    writeTimeoutMs: Long?,
    block: HttpClientConfig<*>.() -> Unit,
): HttpClient = HttpClient(OkHttp) {
    engine {
        config {
            retryOnConnectionFailure(true)
            connectTimeoutMs?.let { connectTimeout(it, TimeUnit.MILLISECONDS) }
            readTimeoutMs?.let { readTimeout(it, TimeUnit.MILLISECONDS) }
            writeTimeoutMs?.let { writeTimeout(it, TimeUnit.MILLISECONDS) }
        }
    }
    (block as HttpClientConfig<OkHttpConfig>.() -> Unit)(this)
}

// Kept on HttpURLConnection, as before the move to shared code: the token call runs
// before any Ktor client exists, and this adds no start-up cost on Android.
internal actual suspend fun platformHttpGet(url: String, headers: Map<String, String>, timeoutMs: Int): String =
    withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = true
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            for ((key, value) in headers) connection.setRequestProperty(key, value)
            val responseCode = connection.responseCode
            if (responseCode !in 200..299) {
                val errorBody = connection.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                throw Spotify.SpotifyException(responseCode, "HTTP $responseCode: $errorBody")
            }
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
