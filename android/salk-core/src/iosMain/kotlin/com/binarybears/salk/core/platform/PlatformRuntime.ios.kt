package com.binarybears.salk.core.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.Foundation.NSDate
import platform.Foundation.NSUUID
import platform.Foundation.timeIntervalSince1970
import platform.posix.uint8_tVar

actual fun currentTimeEpochMs(): Long =
    (NSDate().timeIntervalSince1970 * 1000.0).toLong()

actual fun randomUuidString(): String =
    NSUUID().UUIDString.lowercase()

@OptIn(ExperimentalForeignApi::class)
actual fun sha256HexDigest(data: ByteArray): String {
    val digest = ByteArray(CC_SHA256_DIGEST_LENGTH)
    digest.usePinned { digestPinned ->
        val outPtr = digestPinned.addressOf(0).reinterpret<uint8_tVar>()
        if (data.isEmpty()) {
            CC_SHA256(null, 0u, outPtr)
        } else {
            data.usePinned { dataPinned ->
                CC_SHA256(dataPinned.addressOf(0), data.size.toUInt(), outPtr)
            }
        }
    }
    val hexChars = "0123456789abcdef"
    val sb = StringBuilder(digest.size * 2)
    for (b in digest) {
        val v = b.toInt() and 0xFF
        sb.append(hexChars[v ushr 4])
        sb.append(hexChars[v and 0x0F])
    }
    return sb.toString()
}
