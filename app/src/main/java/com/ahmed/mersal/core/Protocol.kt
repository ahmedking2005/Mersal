package com.ahmed.mersal.core

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/**
 * Mersal wire protocol (v1), TCP port [PORT].
 *
 * Framing: control messages are single-line UTF-8 JSON objects terminated by '\n'
 * (max [MAX_LINE] bytes). File bytes travel raw on the same connection, framed by a
 * preceding {"type":"file_start",...,"length":N} control line — the receiver reads
 * exactly N bytes after that line, so control and data never interleave.
 *
 * Session flow (sender -> receiver):
 *   hello{code} -> hello_ok | error
 *   offer{files[]} -> accept | reject        (receiver asks its user)
 *   per file: file_query -> file_offset{offset}   (.part resume)
 *             file_start{offset,length} + raw bytes
 *   finish -> result{files:[{id,status}]}    (receiver verified SHA-256 per file)
 * Either side may send {"type":"cancel"} at any time.
 */
object Protocol {
    const val PORT = 53315
    const val DISCOVERY_PORT = 53316
    const val MAX_LINE = 64 * 1024
    const val CHUNK = 64 * 1024

    data class FileHeader(
        val id: String,
        val path: String,      // relative path, '/'-separated, already sanitized
        val size: Long,
        val sha256: String
    ) {
        fun toJson(): Map<String, Any?> = linkedMapOf(
            "id" to id, "path" to path, "size" to size, "sha256" to sha256
        )

        companion object {
            fun fromJson(m: Map<String, Any?>): FileHeader? {
                val id = m.str("id") ?: return null
                val path = Sanitize.relativePath(m.str("path")) ?: return null
                val size = m.long("size")
                if (size < 0) return null
                val sha = m.str("sha256") ?: ""
                return FileHeader(id, path, size, sha)
            }
        }
    }

    /** Encodes one control message as a wire frame (JSON + newline). */
    fun encode(msg: Map<String, Any?>): ByteArray =
        (MiniJson.stringify(msg) + "\n").toByteArray(Charsets.UTF_8)

    fun msg(type: String, vararg fields: Pair<String, Any?>): Map<String, Any?> {
        val m = LinkedHashMap<String, Any?>()
        m["type"] = type
        for ((k, v) in fields) m[k] = v
        return m
    }

    /** A line/data reader-writer over one socket stream pair. */
    class Channel(input: InputStream, output: OutputStream) {
        val input = BufferedInputStream(input, CHUNK)
        val output = BufferedOutputStream(output, CHUNK)

        fun send(msg: Map<String, Any?>) {
            output.write(encode(msg))
            output.flush()
        }

        /** Reads one control line; null on clean EOF before any byte. */
        fun receive(): Map<String, Any?>? {
            val line = readLine() ?: return null
            return MiniJson.parseObject(line)
        }

        fun readLine(): String? {
            val buf = java.io.ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b < 0) {
                    if (buf.size() == 0) return null
                    throw EOFException("EOF mid-line")
                }
                if (b == '\n'.code) break
                buf.write(b)
                if (buf.size() > MAX_LINE) throw IllegalStateException("Control line too long")
            }
            return buf.toString(Charsets.UTF_8.name()).trimEnd('\r')
        }

        /** Copies exactly [length] raw bytes from the wire into [sink]. */
        fun readExactly(length: Long, sink: OutputStream, onProgress: (Long) -> Unit = {}) {
            var remaining = length
            val buf = ByteArray(CHUNK)
            while (remaining > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (n < 0) throw EOFException("EOF mid-file ($remaining bytes missing)")
                sink.write(buf, 0, n)
                remaining -= n
                onProgress(n.toLong())
            }
        }

        /** Writes exactly [length] bytes from [source] (after skipping [skip]) to the wire. */
        fun writeFrom(source: InputStream, skip: Long, length: Long, onProgress: (Long) -> Unit = {}) {
            var toSkip = skip
            while (toSkip > 0) {
                val s = source.skip(toSkip)
                if (s <= 0) {
                    if (source.read() < 0) throw EOFException("Source shorter than resume offset")
                    toSkip -= 1
                } else toSkip -= s
            }
            var remaining = length
            val buf = ByteArray(CHUNK)
            while (remaining > 0) {
                val n = source.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (n < 0) throw EOFException("Source ended early ($remaining bytes missing)")
                output.write(buf, 0, n)
                remaining -= n
                onProgress(n.toLong())
            }
            output.flush()
        }
    }
}
