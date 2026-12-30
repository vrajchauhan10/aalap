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

actual fun nowMs(): Long = System.currentTimeMillis()

actual class Lock actual constructor() {
    private val l = java.util.concurrent.locks.ReentrantLock()
    actual fun <T> withLock(block: () -> T): T { l.lock(); try { return block() } finally { l.unlock() } }
}

// Plain stdout on the JVM; the Android app overrides the sink with android.util.Log (see Log.sink).
actual fun platformLog(level: Char, tag: String, msg: String) { println("$level/$tag: $msg") }
actual fun localUtcOffsetMs(ts: Long): Long = java.util.TimeZone.getDefault().getOffset(ts).toLong()
