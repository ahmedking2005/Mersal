package com.ahmed.mersal.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.ahmed.mersal.core.Sanitize
import com.ahmed.mersal.net.ReceiveSink
import java.io.File

/**
 * Android implementation of [ReceiveSink].
 * Staging: app-private "staging" dir (.part files live here, keyed by relative path).
 * Publish order: user-chosen SAF folder -> MediaStore Download/Mersal (API 29+) ->
 * app-private "received" folder (API 26-28 fallback, no storage permission anywhere).
 */
class Publisher(private val context: Context, private val safTreeUri: () -> Uri?) : ReceiveSink {

    private val stagingRoot: File = File(context.filesDir, "staging").apply { mkdirs() }
    private val receivedRoot: File = File(context.filesDir, "received").apply { mkdirs() }

    override fun partFile(relPath: String): File {
        val safe = Sanitize.relativePath(relPath) ?: Sanitize.fileName(relPath)
        val target = Sanitize.resolveUnder(stagingRoot, safe + ".part")
            ?: File(stagingRoot, Sanitize.fileName(relPath) + ".part")
        target.parentFile?.mkdirs()
        return target
    }

    override fun publish(relPath: String, completed: File): String {
        val safe = Sanitize.relativePath(relPath) ?: Sanitize.fileName(relPath)
        // 1) SAF folder chosen by the user
        val tree = safTreeUri()
        if (tree != null) {
            try {
                val dest = createInTree(tree, safe)
                if (dest != null) {
                    context.contentResolver.openOutputStream(dest)?.buffered()?.use { out ->
                        completed.inputStream().buffered().use { it.copyTo(out) }
                    }
                    completed.delete()
                    return "SAF: $safe"
                }
            } catch (e: Exception) {
                // fall through to MediaStore
            }
        }
        // 2) MediaStore Downloads (no permission needed on API 29+)
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                val name = safe.substringAfterLast('/')
                val sub = safe.substringBeforeLast('/', "")
                val relative = if (sub.isEmpty()) "Download/Mersal" else "Download/Mersal/$sub"
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, Sanitize.mimeFor(name))
                    put(MediaStore.Downloads.RELATIVE_PATH, relative)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.buffered()?.use { out ->
                        completed.inputStream().buffered().use { it.copyTo(out) }
                    }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    completed.delete()
                    return "$relative/$name"
                }
            } catch (e: Exception) {
                // fall through to app folder
            }
        }
        // 3) App-private received folder (always works, API 26-28 path)
        val dest = Sanitize.resolveUnder(receivedRoot, safe) ?: File(receivedRoot, Sanitize.fileName(safe))
        dest.parentFile?.mkdirs()
        completed.inputStream().buffered().use { input ->
            dest.outputStream().buffered().use { input.copyTo(it) }
        }
        completed.delete()
        return dest.absolutePath
    }

    /** Creates (or reuses) the folder chain + file inside a SAF tree; returns the file URI. */
    private fun createInTree(treeUri: Uri, relPath: String): Uri? {
        val resolver = context.contentResolver
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        var parentDocId = treeDocId
        val segments = relPath.split('/')
        // folders
        for (seg in segments.dropLast(1)) {
            parentDocId = findOrCreateDoc(parentDocId, seg, DocumentsContract.Document.MIME_TYPE_DIR) ?: return null
        }
        val fileDocId = findOrCreateDoc(parentDocId, segments.last(), Sanitize.mimeFor(segments.last())) ?: return null
        return DocumentsContract.buildDocumentUriUsingTree(treeUri, fileDocId)
    }

    private fun findOrCreateDoc(parentDocId: String, name: String, mime: String): String? {
        val resolver = context.contentResolver
        val treeUri = safTreeUri() ?: return null
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        resolver.query(
            childrenUri,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null, null, null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                if (cursor.getString(1) == name) return cursor.getString(0)
            }
        }
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        val created = DocumentsContract.createDocument(resolver, parentUri, mime, name) ?: return null
        return DocumentsContract.getDocumentId(created)
    }
}
