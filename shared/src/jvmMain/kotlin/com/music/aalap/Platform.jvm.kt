package com.music.aalap

actual fun normalizeNfd(s: String): String = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)

// Same ConcurrentHashMap as before the move to shared code.
actual class StringCache<V : Any> actual constructor() {
    private val map = java.util.concurrent.ConcurrentHashMap<String, V>()
    actual fun get(key: String): V? = map[key]
    actual fun put(key: String, value: V) { map[key] = value }
    actual val size: Int get() = map.size
    actual fun clear() = map.clear()
}

actual fun desEcbDecrypt(key: ByteArray, data: ByteArray): ByteArray =
    javax.crypto.Cipher.getInstance("DES/ECB/PKCS5Padding").run {
        init(javax.crypto.Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "DES"))
        doFinal(data)
    }

actual fun aesCbcDecrypt(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray =
    javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding").run {
        init(javax.crypto.Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.IvParameterSpec(iv))
        doFinal(data)
    }

actual fun nowMs(): Long = System.currentTimeMillis()

actual class Lock actual constructor() {
    private val l = java.util.concurrent.locks.ReentrantLock()
    actual fun <T> withLock(block: () -> T): T { l.lock(); try { return block() } finally { l.unlock() } }
}

// Plain stdout on the JVM; the Android app overrides the sink with android.util.Log (see Log.sink).
actual fun platformLog(level: Char, tag: String, msg: String) { println("$level/$tag: $msg") }
actual fun localUtcOffsetMs(ts: Long): Long = java.util.TimeZone.getDefault().getOffset(ts).toLong()
