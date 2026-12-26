package com.binarybears.salk.core.downloads

import java.io.File
import java.security.MessageDigest

/** JVM file-streaming SHA-256 helpers extending multiplatform [Sha256Verifier]. */
fun Sha256Verifier.hexDigest(file: File, chunkSize: Int = 1_048_576): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(maxOf(4_096, chunkSize))
    file.inputStream().use { input ->
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
    }
    val bytes = digest.digest()
    val hexChars = "0123456789abcdef"
    val sb = StringBuilder(bytes.size * 2)
    for (b in bytes) {
        val v = b.toInt() and 0xFF
        sb.append(hexChars[v ushr 4])
        sb.append(hexChars[v and 0x0F])
    }
    return sb.toString()
}

fun Sha256Verifier.verify(file: File, expectedHex: String): Boolean {
    val normalized = expectedHex.trim().lowercase()
    if (!isValidSha256Hex(normalized)) return false
    return hexDigest(file) == normalized
}
