package com.ahmed.mersal.net

import com.ahmed.mersal.core.HashUtil
import com.ahmed.mersal.core.MiniJson
import com.ahmed.mersal.core.Protocol
import com.ahmed.mersal.core.Resume
import com.ahmed.mersal.core.Sanitize
import com.ahmed.mersal.core.TransferState
import com.ahmed.mersal.core.TransferTask
import com.ahmed.mersal.core.arr
import com.ahmed.mersal.core.long
import com.ahmed.mersal.core.obj
import com.ahmed.mersal.core.str
import com.ahmed.mersal.data.HistoryEntry
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID

/** One file the user wants to send. Implemented over SAF URIs, plain files, or APKs. */
interface OutgoingSource {
    val relPath: String
    val size: Long
    fun open(): InputStream
    fun sha256(): String {
        return open().buffered().use { HashUtil.sha256Hex(it) }
    }
}

class FileSource(val file: File, override val relPath: String) : OutgoingSource {
    override val size: Long get() = file.length()
    override fun open(): InputStream = file.inputStream()
}

/** Where received files land. The Android layer implements MediaStore/SAF publishing. */
interface ReceiveSink {
    /** Staging file (the ".part") for an incoming relative path. */
    fun partFile(relPath: String): File
    /** Moves a completed staging file to its final home; returns a display path/URI. */
    fun publish(relPath: String, completed: File): String
}

object TransferClient {

    /**
     * Sends [items] to a Mersal receiver. Blocking — call from a worker thread.
     * [task] is updated live; history entries are emitted per file at the end.
     */
    fun send(
        host: String,
        port: Int,
        code: String,
        deviceName: String,
        items: List<OutgoingSource>,
        task: TransferTask,
        onHistory: (HistoryEntry) -> Unit
    ) {
        var socket: Socket? = null
        try {
            task.moveTo(TransferState.CONNECTING)
            socket = Socket()
            socket.connect(InetSocketAddress(host, port), 10_000)
            socket.soTimeout = 120_000
            val ch = Protocol.Channel(socket.getInputStream(), socket.getOutputStream())

            ch.send(Protocol.msg("hello", "name" to deviceName, "code" to code, "version" to 1))
            val hello = ch.receive() ?: throw IllegalStateException("no_response")
            if (hello.str("type") != "hello_ok") {
                throw IllegalStateException("rejected: " + (hello.str("message") ?: "bad_code"))
            }
            val peerName = hello.str("name") ?: host

            // Prepare headers (hash pass) — needed for the offer and final verification.
            val headers = items.mapIndexed { idx, src ->
                Protocol.FileHeader("f$idx", Sanitize.relativePath(src.relPath) ?: Sanitize.fileName(src.relPath), src.size, src.sha256())
            }
            task.moveTo(TransferState.WAITING_ACCEPT)
            ch.send(
                Protocol.msg(
                    "offer", "session" to task.id,
                    "files" to headers.map { it.toJson() }
                )
            )
            val answer = ch.receive() ?: throw IllegalStateException("no_response")
            when (answer.str("type")) {
                "reject" -> { task.moveTo(TransferState.REJECTED); return }
                "accept" -> Unit
                else -> throw IllegalStateException("unexpected: " + answer.str("type"))
            }
            task.moveTo(TransferState.TRANSFERRING)

            var doneBase = 0L
            for ((idx, src) in items.withIndex()) {
                if (task.cancelRequested) { try { ch.send(Protocol.msg("cancel")) } catch (e: Exception) {}; task.moveTo(TransferState.CANCELLED); return }
                val header = headers[idx]
                task.currentFile = header.path
                ch.send(Protocol.msg("file_query", "id" to header.id))
                val offMsg = ch.receive() ?: throw IllegalStateException("no_response")
                if (offMsg.str("type") == "cancel") { task.moveTo(TransferState.CANCELLED); return }
                val offset = Resume.resumeOffset(header.size, offMsg.long("offset"))
                val length = header.size - offset
                task.doneBytes = doneBase + offset
                ch.send(Protocol.msg("file_start", "id" to header.id, "offset" to offset, "length" to length))
                src.open().buffered().use { input ->
                    ch.writeFrom(input, offset, length) { n -> task.doneBytes += n }
                }
                doneBase += header.size
                task.doneBytes = doneBase
            }

            task.moveTo(TransferState.VERIFYING)
            ch.send(Protocol.msg("finish"))
            val result = ch.receive()
            val results = result?.arr("files") ?: emptyList()
            var allOk = result?.str("type") == "result"
            val statusById = HashMap<String, String>()
            for (r in results) {
                val m = r as? Map<*, *> ?: continue
                @Suppress("UNCHECKED_CAST")
                val mm = m as Map<String, Any?>
                val id = mm.str("id") ?: continue
                val st = mm.str("status") ?: "failed"
                statusById[id] = st
                if (st != "ok") allOk = false
            }
            for (header in headers) {
                onHistory(
                    HistoryEntry(
                        id = UUID.randomUUID().toString(), direction = "send", peerName = peerName,
                        fileName = header.path, size = header.size, timestamp = System.currentTimeMillis(),
                        status = if (statusById[header.id] == "ok") "completed" else "failed",
                        protocol = "mersal"
                    )
                )
            }
            if (allOk) task.moveTo(TransferState.COMPLETED)
            else { task.error = "verify_failed"; task.moveTo(TransferState.FAILED) }
        } catch (e: Exception) {
            if (task.cancelRequested) task.moveTo(TransferState.CANCELLED)
            else if (!task.state.isTerminal()) { task.error = e.message ?: e.javaClass.simpleName; task.moveTo(TransferState.FAILED) }
        } finally {
            try { socket?.close() } catch (e: Exception) {}
        }
    }
}

class TransferServer(
    private val deviceName: () -> String,
    private val expectedCode: () -> String,
    private val approve: (peerName: String, files: List<Protocol.FileHeader>) -> Boolean,
    private val sink: ReceiveSink,
    private val onTask: (TransferTask) -> Unit,
    private val onHistory: (HistoryEntry) -> Unit
) {
    @Volatile private var running = false
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null

    fun start() {
        if (running) return
        running = true
        acceptThread = Thread({
            try {
                val ss = ServerSocket(Protocol.PORT)
                serverSocket = ss
                while (running) {
                    val client = ss.accept()
                    Thread({ handle(client) }, "mersal-recv").apply { isDaemon = true; start() }
                }
            } catch (e: Exception) {
                // closed on stop
            }
        }, "mersal-server").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        try { serverSocket?.close() } catch (e: Exception) {}
        serverSocket = null
    }

    private fun handle(socket: Socket) {
        var task: TransferTask? = null
        try {
            socket.soTimeout = 300_000
            val ch = Protocol.Channel(socket.getInputStream(), socket.getOutputStream())
            val hello = ch.receive() ?: return
            if (hello.str("type") != "hello") return
            val peerName = hello.str("name") ?: socket.inetAddress?.hostAddress ?: "?"
            if (hello.str("code") != expectedCode()) {
                ch.send(Protocol.msg("error", "message" to "bad_code"))
                return
            }
            ch.send(Protocol.msg("hello_ok", "name" to deviceName()))

            val offer = ch.receive() ?: return
            if (offer.str("type") != "offer") return
            val headers = ArrayList<Protocol.FileHeader>()
            for (item in offer.arr("files")) {
                val m = item as? Map<*, *> ?: continue
                @Suppress("UNCHECKED_CAST")
                Protocol.FileHeader.fromJson(m as Map<String, Any?>)?.let { headers.add(it) }
            }
            if (headers.isEmpty()) { ch.send(Protocol.msg("reject")); return }

            val t = TransferTask(
                id = offer.str("session") ?: UUID.randomUUID().toString(),
                direction = TransferTask.Direction.RECEIVE,
                peerName = peerName,
                peerAddress = socket.inetAddress?.hostAddress ?: "",
                fileNames = headers.map { it.path },
                totalBytes = headers.sumOf { it.size }
            )
            task = t
            onTask(t)
            t.moveTo(TransferState.WAITING_ACCEPT)
            if (!approve(peerName, headers)) {
                ch.send(Protocol.msg("reject"))
                t.moveTo(TransferState.REJECTED)
                return
            }
            ch.send(Protocol.msg("accept"))
            t.moveTo(TransferState.TRANSFERRING)

            val partFiles = HashMap<String, File>()
            var loop = true
            while (loop) {
                // Receive-side cancel (UI cancel / Stop-all): checked between
                // files; the in-file check lives in the file_start progress hook.
                if (t.cancelRequested) { t.moveTo(TransferState.CANCELLED); loop = false; break }
                val m = ch.receive() ?: throw IllegalStateException("eof")
                when (m.str("type")) {
                    "cancel" -> { t.moveTo(TransferState.CANCELLED); loop = false }
                    "file_query" -> {
                        val id = m.str("id") ?: continue
                        val header = headers.firstOrNull { it.id == id } ?: continue
                        val part = sink.partFile(header.path)
                        partFiles[id] = part
                        val offset = Resume.resumeOffset(header.size, if (part.exists()) part.length() else 0L)
                        ch.send(Protocol.msg("file_offset", "id" to id, "offset" to offset))
                    }
                    "file_start" -> {
                        val id = m.str("id") ?: continue
                        val header = headers.firstOrNull { it.id == id } ?: continue
                        val offset = m.long("offset")
                        val length = m.long("length")
                        val part = partFiles[id] ?: sink.partFile(header.path).also { partFiles[id] = it }
                        part.parentFile?.mkdirs()
                        RandomAccessFile(part, "rw").use { raf ->
                            raf.setLength(offset)
                            raf.seek(offset)
                            val out = object : java.io.OutputStream() {
                                override fun write(b: Int) { raf.write(b) }
                                override fun write(b: ByteArray, off: Int, len: Int) { raf.write(b, off, len) }
                            }
                            ch.readExactly(length, out) { n ->
                                t.doneBytes += n
                                // Mid-file receive cancel: abort the stream now.
                                // The partial .part stays on disk for later resume;
                                // the catch below turns this into CANCELLED.
                                if (t.cancelRequested) throw IllegalStateException("cancelled")
                            }
                        }
                    }
                    "finish" -> {
                        t.moveTo(TransferState.VERIFYING)
                        val results = ArrayList<Map<String, Any?>>()
                        var allOk = true
                        for (header in headers) {
                            val part = partFiles[header.id] ?: sink.partFile(header.path)
                            var status = "ok"
                            if (!part.exists() || part.length() != header.size) status = "incomplete"
                            else if (header.sha256.isNotEmpty() && HashUtil.sha256Hex(part) != header.sha256) status = "hash_mismatch"
                            if (status == "ok") {
                                val saved = try { sink.publish(header.path, part) } catch (e: Exception) { "" }
                                onHistory(
                                    HistoryEntry(
                                        id = UUID.randomUUID().toString(), direction = "receive", peerName = peerName,
                                        fileName = header.path, size = header.size, timestamp = System.currentTimeMillis(),
                                        status = "completed", protocol = "mersal", savedPath = saved
                                    )
                                )
                            } else {
                                allOk = false
                                onHistory(
                                    HistoryEntry(
                                        id = UUID.randomUUID().toString(), direction = "receive", peerName = peerName,
                                        fileName = header.path, size = header.size, timestamp = System.currentTimeMillis(),
                                        status = "failed", protocol = "mersal"
                                    )
                                )
                            }
                            results.add(linkedMapOf("id" to header.id, "status" to status))
                        }
                        ch.send(Protocol.msg("result", "files" to results))
                        if (allOk) t.moveTo(TransferState.COMPLETED) else { t.error = "verify_failed"; t.moveTo(TransferState.FAILED) }
                        loop = false
                    }
                    else -> Unit // ignore unknown control messages
                }
            }
        } catch (e: Exception) {
            val t = task
            if (t != null && !t.state.isTerminal()) {
                if (t.cancelRequested) {
                    // Aborted by the local user (see the file_start progress hook):
                    // CANCELLED, not FAILED. The socket close in finally ends the
                    // sender's stream; its partial data remains our .part file.
                    t.moveTo(TransferState.CANCELLED)
                } else {
                    t.error = e.message ?: e.javaClass.simpleName
                    t.moveTo(TransferState.FAILED)
                }
            }
        } finally {
            try { socket.close() } catch (e: Exception) {}
        }
    }
}
