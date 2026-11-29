package com.ahmed.mersal.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.ahmed.mersal.UriSource
import com.ahmed.mersal.core.Sanitize
import com.ahmed.mersal.net.OutgoingSource

/**
 * Enumerates a SAF folder (ACTION_OPEN_DOCUMENT_TREE) into outgoing sources,
 * preserving relative paths — framework DocumentsContract only, no AndroidX.
 */
object TreeWalker {

    fun walk(context: Context, treeUri: Uri): List<OutgoingSource> {
        val out = ArrayList<OutgoingSource>()
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        walkInto(context, treeUri, treeDocId, "", out, 0)
        return out
    }

    private fun walkInto(
        context: Context, treeUri: Uri, parentDocId: String,
        prefix: String, out: ArrayList<OutgoingSource>, depth: Int
    ) {
        if (depth > 12 || out.size > 2000) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )
        try {
            context.contentResolver.query(childrenUri, cols, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val docId = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2)
                    val size = if (cursor.isNull(3)) -1 else cursor.getLong(3)
                    val rel = if (prefix.isEmpty()) name else "$prefix/$name"
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        walkInto(context, treeUri, docId, rel, out, depth + 1)
                    } else {
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                        out.add(UriSource(context, docUri, Sanitize.relativePath(rel) ?: Sanitize.fileName(rel), size))
                    }
                }
            }
        } catch (e: Exception) {
            // unreadable branch — skip it, keep the rest of the folder
        }
    }
}
