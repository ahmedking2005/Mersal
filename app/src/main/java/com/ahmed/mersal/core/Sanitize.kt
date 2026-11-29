package com.ahmed.mersal.core

import java.io.File

/**
 * Path safety for everything that arrives over the network.
 * A peer-supplied relative path must never escape the receive root:
 * no absolute paths, no drive letters, no ".." segments, no backslash tricks,
 * no NUL/control characters, no empty/dot segments.
 */
object Sanitize {

    /** Returns a safe single file name (never empty, never a path). */
    fun fileName(raw: String?): String {
        var name = (raw ?: "").replace('\\', '/').substringAfterLast('/').trim()
        name = name.replace(Regex("[\\u0000-\\u001F\\u007F]"), "")
        if (name.isBlank() || name == "." || name == "..") return "file"
        if (name.length > 200) name = name.substring(0, 200)
        return name
    }

    /**
     * Validates a peer-supplied relative path. Returns the normalized relative path
     * (segments joined with '/'), or null when the path is unsafe.
     */
    fun relativePath(raw: String?): String? {
        if (raw == null) return null
        var p = raw.trim().replace('\\', '/')
        if (p.isEmpty()) return null
        if (p.startsWith("/") || p.startsWith("~")) return null
        if (p.length >= 2 && p[1] == ':') return null // Windows drive
        if (p.contains('\u0000')) return null
        val segments = p.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return null
        for (seg in segments) {
            if (seg == ".." || seg == ".") return null
            if (seg.contains('\u0000')) return null
        }
        return segments.joinToString("/")
    }

    /** Resolves [relativePath] under [root]; returns null if the result escapes root. */
    fun resolveUnder(root: File, relativePath: String): File? {
        val rel = relativePath(relativePath) ?: return null
        val target = File(root, rel.replace('/', File.separatorChar))
        val rootCanon = root.canonicalPath
        val targetCanon = target.canonicalPath
        if (targetCanon != rootCanon && !targetCanon.startsWith(rootCanon + File.separator)) return null
        return target
    }

    /** Extension-based MIME guess for sharesheet/MediaStore use. */
    fun mimeFor(name: String): String {
        return when (name.substringAfterLast('.', "").lowercase()) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "mp4" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "pdf" -> "application/pdf"
            "zip" -> "application/zip"
            "apk" -> "application/vnd.android.package-archive"
            "txt" -> "text/plain"
            "json" -> "application/json"
            "doc", "docx" -> "application/msword"
            else -> "application/octet-stream"
        }
    }

    fun formatSize(bytes: Long): String {
        if (bytes < 0) return "?"
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var v = bytes.toDouble()
        var i = 0
        while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
        return if (i == 0) "${bytes} B" else String.format("%.1f %s", v, units[i])
    }
}
