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
import platform.posix.size_tVar

// Only the iPhone app resolves audio links in Kotlin/Native; Android has its own sources in :app.

/** DES/ECB/PKCS5 decryption (JioSaavn's fixed public key for its media links). */
@OptIn(ExperimentalForeignApi::class)
fun desEcbDecrypt(key: ByteArray, data: ByteArray): ByteArray {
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

/** AES-128-CBC with PKCS7 padding (Gaana's link encryption). */
@OptIn(ExperimentalForeignApi::class)
fun aesCbcDecrypt(key: ByteArray, iv: ByteArray, data: ByteArray): ByteArray {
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
