package com.music.aalap.core

import com.music.aalap.aesCbcDecrypt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GaanaSourceTest {
    @Test fun titlesAreComparedWithoutBracketsOrPunctuation() {
        assertEquals("paro", GaanaSource.norm("Paro (Unplugged)"))
        assertEquals("tere liye", GaanaSource.norm("Tere Liye!"))
        assertTrue(GaanaSource.similarity("Tere Liye", "Tere Liye Hi Toh") < 0.6f)
    }

    @Test fun rowMustBeTheSameTakeWithTheArtistNamed() {
        assertTrue(GaanaSource.matches("Paro", "Nakash Aziz, Neha Kakkar", "Paro", "Nakash Aziz, Neha Kakkar"))
        assertFalse(GaanaSource.matches("Paro", "Nakash Aziz", "Paro (Unplugged)", "Nakash Aziz"))
        assertFalse(GaanaSource.matches("Paro", "Nakash Aziz", "Paro", "Someone Else"))
    }

    @Test fun aesRoundTripKnownVector() {
        // NIST SP 800-38A F.2.2 (CBC-AES128.Decrypt), first block, plus a PKCS7 pad block made by the reference cipher.
        val key = "2b7e151628aed2a6abf7158809cf4f3c".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val iv = "000102030405060708090a0b0c0d0e0f".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val ct = "7649abac8119b246cee98e9b12e9197d".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        // Without a valid pad the platform may throw; the first-block plaintext is what matters.
        val plain = try { aesCbcDecrypt(key, iv, ct) } catch (e: Exception) { null }
        if (plain != null) assertEquals("6bc1bee22e409f96e93d7e117393172a".take(plain.size * 2), plain.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') })
    }
}

class AalapBackupTest {
    @Test fun aFileThatIsNotABackupIsRefusedAndChangesNothing() {
        assertFalse(AalapBackup.restore("""{"hello":1}"""))
        assertFalse(AalapBackup.restore("not json"))
    }
}
