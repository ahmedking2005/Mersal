package com.ahmed.mersal.core

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** SHA-256 helpers used for post-transfer integrity verification. */
object HashUtil {
    private const val BUFFER = 64 * 1024

    fun sha256Hex(bytes: ByteArray): String = digestHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    fun sha256Hex(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUFFER)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            md.update(buf, 0, n)
        }
        return digestHex(md.digest())
    }

    fun sha256Hex(file: File): String = file.inputStream().buffered().use { sha256Hex(it) }

    /** Hash of the first [length] bytes of [file] — used to validate a resumed .part. */
    fun sha256HexPrefix(file: File, length: Long): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            var remaining = length
            val buf = ByteArray(BUFFER)
            while (remaining > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (n < 0) break
                md.update(buf, 0, n)
                remaining -= n
            }
        }
        return digestHex(md.digest())
    }

    private fun digestHex(digest: ByteArray): String {
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) sb.append(String.format("%02x", b))
        return sb.toString()
    }
}
