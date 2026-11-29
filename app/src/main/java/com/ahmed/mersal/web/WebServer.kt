package com.ahmed.mersal.web

import com.ahmed.mersal.core.Sanitize
import java.io.File

/** One part of a multipart/form-data body. */
data class MultipartPart(
    val name: String,
    val fileName: String?,
    val contentType: String?,
    val bytes: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MultipartPart) return false
        return name == other.name && fileName == other.fileName &&
            contentType == other.contentType && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var r = name.hashCode()
        r = 31 * r + (fileName?.hashCode() ?: 0)
        r = 31 * r + bytes.contentHashCode()
        return r
    }
}

/**
 * Minimal multipart/form-data parser (RFC 7578 shape, as browsers produce it).
 * Pure byte logic — unit-tested. Bodies are held in memory; the web layer is for
 * everyday files, and the server caps request size (see WebShareServer.MAX_BODY).
 */
object MultipartParser {

    fun boundaryFrom(contentType: String?): String? {
        if (contentType == null) return null
        val idx = contentType.lowercase().indexOf("boundary=")
        if (idx < 0) return null
        var b = contentType.substring(idx + "boundary=".length).trim()
        if (b.startsWith("\"") && b.endsWith("\"") && b.length >= 2) b = b.substring(1, b.length - 1)
        return b.substringBefore(';').trim().ifEmpty { null }
    }

    fun parse(body: ByteArray, boundary: String): List<MultipartPart> {
        val delimiter = ("--" + boundary).toByteArray(Charsets.UTF_8)
        val parts = ArrayList<MultipartPart>()
        var pos = indexOf(body, delimiter, 0)
        if (pos < 0) return parts
        pos += delimiter.size
        while (true) {
            // After a delimiter: "--" ends the body, CRLF starts a part.
            if (matches(body, pos, "--".toByteArray())) break
            if (matches(body, pos, "\r\n".toByteArray())) pos += 2
            else if (pos < body.size && body[pos] == '\n'.code.toByte()) pos += 1

            val headerEnd = indexOf(body, "\r\n\r\n".toByteArray(), pos)
            if (headerEnd < 0) break
            val headerText = String(body, pos, headerEnd - pos, Charsets.UTF_8)
            val dataStart = headerEnd + 4
            // Part data runs until CRLF + delimiter.
            val endMarker = ("\r\n").toByteArray() + delimiter
            val dataEnd = indexOf(body, endMarker, dataStart)
            if (dataEnd < 0) break
            val data = body.copyOfRange(dataStart, dataEnd)

            var name = ""
            var fileName: String? = null
            var contentType: String? = null
            for (line in headerText.split("\r\n")) {
                val lower = line.lowercase()
                when {
                    lower.startsWith("content-disposition:") -> {
                        name = param(line, "name") ?: ""
                        fileName = param(line, "filename")
                    }
                    lower.startsWith("content-type:") -> contentType = line.substringAfter(':').trim()
                }
            }
            parts.add(MultipartPart(name, fileName, contentType, data))
            pos = dataEnd + endMarker.size
        }
        return parts
    }

    private fun param(headerLine: String, key: String): String? {
        val needle = "$key=\""
        val idx = headerLine.indexOf(needle)
        if (idx < 0) return null
        val start = idx + needle.length
        val end = headerLine.indexOf('"', start)
        if (end < 0) return null
        return headerLine.substring(start, end)
    }

    fun indexOf(haystack: ByteArray, needle: ByteArray, from: Int): Int {
        if (needle.isEmpty() || haystack.size < needle.size) return -1
        val last = haystack.size - needle.size
        var i = maxOf(from, 0)
        while (i <= last) {
            var j = 0
            while (j < needle.size && haystack[i + j] == needle[j]) j++
            if (j == needle.size) return i
            i++
        }
        return -1
    }

    private fun matches(haystack: ByteArray, pos: Int, needle: ByteArray): Boolean {
        if (pos < 0 || pos + needle.size > haystack.size) return false
        for (j in needle.indices) if (haystack[pos + j] != needle[j]) return false
        return true
    }
}

/**
 * No-app web layer (port 53318): a browser on the same network can upload files to
 * this phone and download the files the user explicitly put in the share folder.
 * Every route requires the session PIN (query ?pin= or cookie). Uploaded file names
 * are sanitized; downloads resolve strictly inside the share folder.
 */
class WebShareServer(
    private val shareDir: File,
    private val uploadDir: File,
    private val pin: () -> String,
    private val onUploaded: (fileName: String, size: Long) -> Unit
) {
    companion object {
        const val PORT = 53318
        const val MAX_BODY = 512L * 1024 * 1024
    }

    private val server = MiniHttpServer(PORT) { req, res -> handle(req, res) }
    fun start() = server.start()
    fun stop() = server.stop()

    private fun authorized(req: HttpRequest): Boolean {
        val expected = pin()
        if (expected.isEmpty()) return false
        if (req.query["pin"] == expected) return true
        val cookie = req.headers["cookie"] ?: return false
        return cookie.split(';').map { it.trim() }.any { it == "mersal_pin=$expected" }
    }

    private fun handle(req: HttpRequest, res: HttpResponse) {
        when {
            req.path == "/" && req.method == "GET" -> {
                res.contentType = "text/html; charset=utf-8"
                if (!authorized(req)) { res.sendText(pinPage()); return }
                res.headers["Set-Cookie"] = "mersal_pin=${pin()}; Path=/"
                res.sendText(mainPage())
            }
            req.path == "/upload" && req.method == "POST" -> {
                if (!authorized(req)) { res.status = 401; res.sendText("PIN required"); return }
                val boundary = MultipartParser.boundaryFrom(req.headers["content-type"])
                if (boundary == null) { res.status = 400; res.sendText("bad multipart"); return }
                val body = readAll(req, MAX_BODY)
                if (body == null) { res.status = 400; res.sendText("too large"); return }
                uploadDir.mkdirs()
                var saved = 0
                for (part in MultipartParser.parse(body, boundary)) {
                    val rawName = part.fileName ?: continue
                    if (rawName.isBlank()) continue
                    val safe = Sanitize.fileName(rawName)
                    val target = File(uploadDir, safe)
                    target.writeBytes(part.bytes)
                    onUploaded(safe, part.bytes.size.toLong())
                    saved++
                }
                res.contentType = "text/html; charset=utf-8"
                res.sendText(donePage(saved))
            }
            req.path.startsWith("/download/") && req.method == "GET" -> {
                if (!authorized(req)) { res.status = 401; res.sendText("PIN required"); return }
                val name = Sanitize.fileName(req.path.removePrefix("/download/"))
                val file = Sanitize.resolveUnder(shareDir, name)
                if (file == null || !file.isFile) { res.status = 404; res.sendText("not found"); return }
                res.contentType = Sanitize.mimeFor(name)
                res.headers["Content-Disposition"] = "attachment; filename=\"$name\""
                file.inputStream().buffered().use { res.sendStream(it, file.length()) }
            }
            else -> { res.status = 404; res.sendText("not found") }
        }
    }

    private fun readAll(req: HttpRequest, max: Long): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = req.body.read(buf)
            if (n < 0) break
            total += n
            if (total > max) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun pinPage(): String = """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Mersal</title></head>
<body style="font-family:sans-serif;background:#0b1020;color:#eef;text-align:center;padding:40px">
<h1>مِرسال · Mersal</h1><p>Enter the PIN shown on the phone / أدخل الرقم الظاهر على الهاتف</p>
<form method="get" action="/"><input name="pin" inputmode="numeric" style="font-size:22px;padding:10px;border-radius:12px;border:0">
<button style="font-size:20px;padding:10px 22px;border-radius:12px;border:0;background:#5E5CE6;color:#fff">OK</button></form>
</body></html>"""

    private fun mainPage(): String {
        val files = shareDir.listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()
        val items = files.joinToString("") { f ->
            "<li><a style=\"color:#9ecbff\" href=\"/download/${f.name}\">${f.name}</a> (${Sanitize.formatSize(f.length())})</li>"
        }
        return """<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Mersal</title></head>
<body style="font-family:sans-serif;background:#0b1020;color:#eef;padding:24px">
<h1>مِرسال · Mersal</h1>
<h3>⬆ Upload to phone / رفع إلى الهاتف</h3>
<form method="post" action="/upload" enctype="multipart/form-data">
<input type="file" name="file" multiple style="font-size:16px">
<button style="font-size:16px;padding:8px 18px;border-radius:12px;border:0;background:#5E5CE6;color:#fff">Send</button></form>
<h3>⬇ Download / تنزيل</h3><ul>$items</ul>
</body></html>"""
    }

    private fun donePage(count: Int): String = """<!doctype html><html><head><meta charset="utf-8"></head>
<body style="font-family:sans-serif;background:#0b1020;color:#eef;text-align:center;padding:40px">
<h2>✓ $count file(s) received</h2><p><a style="color:#9ecbff" href="/">Back / رجوع</a></p></body></html>"""
}
