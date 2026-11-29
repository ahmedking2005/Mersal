package com.ahmed.mersal.web

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder

/** One parsed HTTP request. Body is a bounded stream over the socket — read it fully or not at all. */
class HttpRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val body: InputStream,
    val contentLength: Long
) {
    fun readBodyBytes(maxBytes: Int = 1024 * 1024): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = body.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw IllegalStateException("Body too large")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    fun readBodyText(maxBytes: Int = 1024 * 1024): String = String(readBodyBytes(maxBytes), Charsets.UTF_8)
}

class HttpResponse(private val out: BufferedOutputStream) {
    var status: Int = 200
    var contentType: String = "text/plain; charset=utf-8"
    val headers = LinkedHashMap<String, String>()

    fun sendBytes(bytes: ByteArray) {
        writeHead(bytes.size.toLong())
        out.write(bytes)
        out.flush()
    }

    fun sendText(text: String) = sendBytes(text.toByteArray(Charsets.UTF_8))

    fun sendStream(input: InputStream, length: Long) {
        writeHead(length)
        val buf = ByteArray(64 * 1024)
        var remaining = length
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
            remaining -= n
        }
        out.flush()
    }

    /** Streaming response without a declared length (connection-close delimited). */
    fun sendStreamCloseDelimited(input: InputStream) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n")
        sb.append("Content-Type: ").append(contentType).append("\r\n")
        for ((k, v) in headers) sb.append(k).append(": ").append(v).append("\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.UTF_8))
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
        }
        out.flush()
    }

    private fun writeHead(length: Long) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n")
        sb.append("Content-Type: ").append(contentType).append("\r\n")
        sb.append("Content-Length: ").append(length).append("\r\n")
        for ((k, v) in headers) sb.append(k).append(": ").append(v).append("\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.UTF_8))
    }

    companion object {
        fun reason(status: Int): String = when (status) {
            200 -> "OK"; 204 -> "No Content"; 400 -> "Bad Request"; 401 -> "Unauthorized"
            403 -> "Forbidden"; 404 -> "Not Found"; 409 -> "Conflict"; 500 -> "Internal Server Error"
            else -> "Status"
        }
    }
}

/** Stream that yields at most [limit] bytes. */
class BoundedInputStream(private val src: InputStream, private var limit: Long) : InputStream() {
    override fun read(): Int {
        if (limit <= 0) return -1
        val b = src.read()
        if (b >= 0) limit--
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (limit <= 0) return -1
        val n = src.read(b, off, minOf(len.toLong(), limit).toInt())
        if (n > 0) limit -= n
        return n
    }
}

/** Decodes HTTP chunked transfer encoding. */
class ChunkedInputStream(private val src: BufferedInputStream) : InputStream() {
    private var chunkRemaining = 0L
    private var finished = false

    override fun read(): Int {
        val one = ByteArray(1)
        val n = read(one, 0, 1)
        return if (n < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (finished) return -1
        if (chunkRemaining == 0L) {
            val sizeLine = readLine() ?: run { finished = true; return -1 }
            val size = sizeLine.trim().split(';')[0].toLongOrNull(16) ?: throw IllegalStateException("Bad chunk size")
            if (size == 0L) {
                // trailers until blank line
                while (true) { val l = readLine(); if (l.isNullOrEmpty()) break }
                finished = true
                return -1
            }
            chunkRemaining = size
        }
        val n = src.read(b, off, minOf(len.toLong(), chunkRemaining).toInt())
        if (n < 0) throw EOFException("EOF in chunked body")
        chunkRemaining -= n
        if (chunkRemaining == 0L) {
            // consume trailing CRLF
            readLine()
        }
        return n
    }

    private fun readLine(): String? {
        val sb = StringBuilder()
        while (true) {
            val c = src.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
        }
    }
}

/** Tiny HTTP server: one thread per connection, HTTP/1.1 close-delimited responses. */
class MiniHttpServer(
    private val port: Int,
    private val handler: (HttpRequest, HttpResponse) -> Unit
) {
    @Volatile private var running = false
    private var serverSocket: ServerSocket? = null

    fun start() {
        if (running) return
        running = true
        Thread({
            try {
                val ss = ServerSocket(port)
                serverSocket = ss
                while (running) {
                    val client = ss.accept()
                    Thread({ handle(client) }, "mersal-http-$port").apply { isDaemon = true; start() }
                }
            } catch (e: Exception) {
                // closed on stop
            }
        }, "mersal-http-listen-$port").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        try { serverSocket?.close() } catch (e: Exception) {}
        serverSocket = null
    }

    private fun handle(socket: Socket) {
        try {
            socket.soTimeout = 300_000
            val input = BufferedInputStream(socket.getInputStream(), 64 * 1024)
            val request = parseRequest(input) ?: return
            val response = HttpResponse(BufferedOutputStream(socket.getOutputStream(), 64 * 1024))
            try {
                handler(request, response)
            } catch (e: Exception) {
                try { response.status = 500; response.sendText("error") } catch (ignored: Exception) {}
            }
        } catch (e: Exception) {
            // malformed request / client went away
        } finally {
            try { socket.close() } catch (e: Exception) {}
        }
    }

    companion object {
        fun parseRequest(input: BufferedInputStream): HttpRequest? {
            val requestLine = readHeaderLine(input) ?: return null
            if (requestLine.isBlank()) return null
            val parts = requestLine.split(' ')
            if (parts.size < 2) return null
            val method = parts[0].uppercase()
            val target = parts[1]
            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = readHeaderLine(input) ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
            val pathPart = target.substringBefore('?')
            val queryPart = target.substringAfter('?', "")
            val query = LinkedHashMap<String, String>()
            if (queryPart.isNotEmpty()) {
                for (pair in queryPart.split('&')) {
                    if (pair.isEmpty()) continue
                    val k = URLDecoder.decode(pair.substringBefore('='), "UTF-8")
                    val v = URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
                    query[k] = v
                }
            }
            val path = try { URLDecoder.decode(pathPart, "UTF-8") } catch (e: Exception) { pathPart }
            val contentLength = headers["content-length"]?.toLongOrNull() ?: 0L
            val body: InputStream = when {
                headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true ->
                    ChunkedInputStream(input)
                contentLength > 0 -> BoundedInputStream(input, contentLength)
                else -> BoundedInputStream(input, 0)
            }
            return HttpRequest(method, path, query, headers, body, contentLength)
        }

        private fun readHeaderLine(input: BufferedInputStream): String? {
            val sb = StringBuilder()
            var any = false
            while (true) {
                val c = input.read()
                if (c < 0) return if (any) sb.toString() else null
                any = true
                if (c == '\n'.code) return sb.toString().trimEnd('\r')
                sb.append(c.toChar())
                if (sb.length > 16 * 1024) throw IllegalStateException("Header too long")
            }
        }
    }
}
