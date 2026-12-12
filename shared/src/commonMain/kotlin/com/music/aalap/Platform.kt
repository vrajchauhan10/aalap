package com.music.aalap

// The few phone-specific things the shared logic needs (Android: jvmMain, iOS: iosMain).

/** Unicode NFD: splits accented letters into letter + mark ("é" → "e" + "́"). */
expect fun normalizeNfd(s: String): String

/** A string-keyed cache safe to use from several threads at once. */
expect class StringCache<V : Any>() {
    fun get(key: String): V?
    fun put(key: String, value: V)
    val size: Int
    fun clear()
}

/** DES/ECB/PKCS5 decryption (JioSaavn's fixed public key for its media links). */
expect fun desEcbDecrypt(key: ByteArray, data: ByteArray): ByteArray

/** AES-128-CBC with PKCS7 padding (Gaana's link encryption). */
expect fun aesCbcDecrypt(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray

/** Milliseconds since 1970, from the phone's clock. */
expect fun nowMs(): Long

/** A re-entrant lock (the same thread may take it again). */
expect class Lock() {
    fun <T> withLock(block: () -> T): T
}

/** Writes one line to the phone's log (Android Logcat / iOS console). [level]: 'd' debug, 'w' warning. */
expect fun platformLog(level: Char, tag: String, msg: String)

/** How far the phone's local time is from UTC at [ts] (ms), for "morning / evening" listening habits. */
expect fun localUtcOffsetMs(ts: Long): Long
