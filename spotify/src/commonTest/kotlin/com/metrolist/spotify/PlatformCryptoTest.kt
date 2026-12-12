package com.metrolist.spotify

import kotlin.test.Test
import kotlin.test.assertEquals

// Checks each phone's HMAC-SHA1 (javax.crypto on Android, CommonCrypto on iOS)
// against RFC 2202, so sign-in codes match on both.
class PlatformCryptoTest {
    private fun hex(b: ByteArray) = b.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    @Test
    fun hmacSha1MatchesRfc2202() {
        assertEquals(
            "b617318655057264e28bc0b6fb378c8ef146be00",
            hex(hmacSha1(ByteArray(20) { 0x0b }, "Hi There".encodeToByteArray())),
        )
        assertEquals(
            "effcdf6ae5eb2fa2d27416d5f184df9c259a7c79",
            hex(hmacSha1("Jefe".encodeToByteArray(), "what do ya want for nothing?".encodeToByteArray())),
        )
    }

    @Test
    fun hashProviderUpdatesKnownOperationsOnly() {
        val before = SpotifyHashProvider.getHash("home")
        val r = SpotifyHashProvider.updateHashes(
            mapOf(
                "home" to SpotifyHashProvider.RemoteHashEntry("newhash", previousHash = before),
                "notAnOperation" to SpotifyHashProvider.RemoteHashEntry("x"),
            ),
            SpotifyHashProvider.HashSource.REMOTE,
        )
        assertEquals(1, r.updated)
        assertEquals("newhash", SpotifyHashProvider.getHash("home"))
        assertEquals(before, SpotifyHashProvider.getPreviousHash("home"))
        assertEquals(null, SpotifyHashProvider.getAll()["notAnOperation"])
    }
}
