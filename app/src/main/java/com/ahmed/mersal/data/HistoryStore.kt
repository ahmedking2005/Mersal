package com.ahmed.mersal.data

import com.ahmed.mersal.core.MiniJson
import com.ahmed.mersal.core.arr
import com.ahmed.mersal.core.long
import com.ahmed.mersal.core.obj
import com.ahmed.mersal.core.str
import java.io.File

/** One finished (or failed) transfer, persisted as JSON — no Room, no database. */
data class HistoryEntry(
    val id: String,
    val direction: String,      // "send" | "receive"
    val peerName: String,
    val fileName: String,
    val size: Long,
    val timestamp: Long,
    val status: String,         // "completed" | "failed" | "cancelled" | "rejected"
    val protocol: String,       // "mersal" | "localsend" | "web"
    val savedPath: String = ""  // display path/URI of a received file, when known
) {
    fun toJson(): Map<String, Any?> = linkedMapOf(
        "id" to id, "direction" to direction, "peerName" to peerName,
        "fileName" to fileName, "size" to size, "timestamp" to timestamp,
        "status" to status, "protocol" to protocol, "savedPath" to savedPath
    )

    companion object {
        fun fromJson(m: Map<String, Any?>): HistoryEntry? {
            val id = m.str("id") ?: return null
            return HistoryEntry(
                id = id,
                direction = m.str("direction") ?: "receive",
                peerName = m.str("peerName") ?: "",
                fileName = m.str("fileName") ?: "",
                size = m.long("size"),
                timestamp = m.long("timestamp"),
                status = m.str("status") ?: "completed",
                protocol = m.str("protocol") ?: "mersal",
                savedPath = m.str("savedPath") ?: ""
            )
        }
    }
}

/** Thread-safe JSON-file store (newest first, capped). Pure JVM — unit-testable. */
class HistoryStore(private val file: File, private val cap: Int = 500) {
    private val lock = Any()
    private val entries = ArrayList<HistoryEntry>()

    init { load() }

    private fun load() {
        synchronized(lock) {
            entries.clear()
            if (!file.exists()) return
            try {
                val root = MiniJson.parseObject(file.readText(Charsets.UTF_8))
                for (item in root.arr("entries")) {
                    val m = item as? Map<*, *> ?: continue
                    @Suppress("UNCHECKED_CAST")
                    HistoryEntry.fromJson(m as Map<String, Any?>)?.let { entries.add(it) }
                }
            } catch (e: Exception) {
                entries.clear() // corrupt store must never crash the app
            }
        }
    }

    fun add(entry: HistoryEntry) {
        synchronized(lock) {
            entries.add(0, entry)
            while (entries.size > cap) entries.removeAt(entries.lastIndex)
            persist()
        }
    }

    fun list(): List<HistoryEntry> = synchronized(lock) { ArrayList(entries) }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            persist()
        }
    }

    private fun persist() {
        try {
            file.parentFile?.mkdirs()
            val root = linkedMapOf<String, Any?>("entries" to entries.map { it.toJson() })
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(MiniJson.stringify(root), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(MiniJson.stringify(root), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (e: Exception) {
            // History is best-effort; transfers themselves never depend on it.
        }
    }
}
