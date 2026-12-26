package com.binarybears.salk.core.platform

import java.security.MessageDigest
import java.util.UUID

actual fun currentTimeEpochMs(): Long = System.currentTimeMillis()

actual fun randomUuidString(): String = UUID.randomUUID().toString()

actual fun sha256HexDigest(data: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(data)
    val hexChars = "0123456789abcdef"
    val sb = StringBuilder(digest.size * 2)
    for (b in digest) {
        val v = b.toInt() and 0xFF
        sb.append(hexChars[v ushr 4])
        sb.append(hexChars[v and 0x0F])
    }
    return sb.toString()
}
