package com.music.aalap

import kotlinx.cinterop.value
import platform.Foundation.NSDate
import platform.Foundation.NSTimeZone
import platform.Foundation.localTimeZone
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.NSLock
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.NSString
import platform.Foundation.decomposedStringWithCanonicalMapping

@Suppress("CAST_NEVER_SUCCEEDS")
actual fun normalizeNfd(s: String): String = (s as NSString).decomposedStringWithCanonicalMapping

// A plain map behind a lock: lookups are short, so contention is negligible.
actual class StringCache<V : Any> actual constructor() {
    private val lock = NSLock()
    private val map = HashMap<String, V>()
    private inline fun <T> locked(block: () -> T): T { lock.lock(); try { return block() } finally { lock.unlock() } }
    actual fun get(key: String): V? = locked { map[key] }
    actual fun put(key: String, value: V) { locked { map[key] = value } }
    actual val size: Int get() = locked { map.size }
    actual fun clear() { locked { map.clear() } }
}

actual fun nowMs(): Long = (NSDate().timeIntervalSince1970 * 1000).toLong()

actual class Lock actual constructor() {
    private val l = platform.Foundation.NSRecursiveLock()
    actual fun <T> withLock(block: () -> T): T { l.lock(); try { return block() } finally { l.unlock() } }
}

actual fun platformLog(level: Char, tag: String, msg: String) { println("$level/$tag: $msg") }
actual fun localUtcOffsetMs(ts: Long): Long =
    NSTimeZone.localTimeZone.secondsFromGMTForDate(NSDate.dateWithTimeIntervalSince1970(ts / 1000.0)) * 1000L
