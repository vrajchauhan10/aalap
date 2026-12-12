package com.music.aalap

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreCrypto.CCCrypt
import platform.CoreCrypto.kCCAlgorithmAES
import platform.CoreCrypto.kCCAlgorithmDES
import platform.CoreCrypto.kCCDecrypt
import platform.CoreCrypto.kCCOptionECBMode
import platform.CoreCrypto.kCCOptionPKCS7Padding
import platform.CoreCrypto.kCCSuccess
import platform.Foundation.NSDate
import platform.Foundation.NSTimeZone
import platform.Foundation.localTimeZone
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.NSLock
import platform.Foundation.timeIntervalSince1970
import platform.posix.size_tVar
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

@OptIn(ExperimentalForeignApi::class)
actual fun desEcbDecrypt(key: ByteArray, data: ByteArray): ByteArray {
    if (data.isEmpty()) return ByteArray(0)
    val out = ByteArray(data.size + 8)
    memScoped {
        val moved = alloc<size_tVar>()
        val status = key.usePinned { k ->
            data.usePinned { d ->
                out.usePinned { o ->
                    CCCrypt(
                        kCCDecrypt, kCCAlgorithmDES, kCCOptionPKCS7Padding or kCCOptionECBMode,
                        k.addressOf(0), key.size.toULong(), null,
                        d.addressOf(0), data.size.toULong(),
                        o.addressOf(0), out.size.toULong(), moved.ptr,
                    )
                }
            }
        }
        check(status == kCCSuccess) { "DES decrypt failed: $status" }
        return out.copyOf(moved.value.toInt())
    }
}

@OptIn(ExperimentalForeignApi::class)
actual fun aesCbcDecrypt(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
    if (data.isEmpty()) return ByteArray(0)
    val out = ByteArray(data.size + 16)
    memScoped {
        val moved = alloc<size_tVar>()
        val status = key.usePinned { k ->
            iv.usePinned { v ->
                data.usePinned { d ->
                    out.usePinned { o ->
                        CCCrypt(
                            kCCDecrypt, kCCAlgorithmAES, kCCOptionPKCS7Padding,
                            k.addressOf(0), key.size.toULong(), v.addressOf(0),
                            d.addressOf(0), data.size.toULong(),
                            o.addressOf(0), out.size.toULong(), moved.ptr,
                        )
                    }
                }
            }
        }
        check(status == kCCSuccess) { "AES decrypt failed: $status" }
        return out.copyOf(moved.value.toInt())
    }
}

actual fun nowMs(): Long = (NSDate().timeIntervalSince1970 * 1000).toLong()

actual class Lock actual constructor() {
    private val l = platform.Foundation.NSRecursiveLock()
    actual fun <T> withLock(block: () -> T): T { l.lock(); try { return block() } finally { l.unlock() } }
}

actual fun platformLog(level: Char, tag: String, msg: String) { println("$level/$tag: $msg") }
actual fun localUtcOffsetMs(ts: Long): Long =
    NSTimeZone.localTimeZone.secondsFromGMTForDate(NSDate.dateWithTimeIntervalSince1970(ts / 1000.0)) * 1000L
