package com.ahmed.mersal.localsend

import com.ahmed.mersal.core.MiniJson
import com.ahmed.mersal.core.Sanitize
import com.ahmed.mersal.core.TransferState
import com.ahmed.mersal.core.TransferTask
import com.ahmed.mersal.core.arr
import com.ahmed.mersal.core.bool
import com.ahmed.mersal.core.int
import com.ahmed.mersal.core.long
import com.ahmed.mersal.core.obj
import com.ahmed.mersal.core.str
import com.ahmed.mersal.data.HistoryEntry
import com.ahmed.mersal.net.OutgoingSource
import com.ahmed.mersal.net.ReceiveSink
import com.ahmed.mersal.web.HttpRequest
import com.ahmed.mersal.web.HttpResponse
import com.ahmed.mersal.web.MiniHttpServer
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * LocalSend protocol v2 — subset implementation (HTTP mode).
 *
 * Implemented endpoints (server): GET info, POST register, POST prepare-upload,
 * POST upload, POST cancel — under /api/localsend/v2/ on TCP port 53317.
 * Client: register + prepare-upload + upload + cancel against a LocalSend peer.
 * Announcements: UDP multicast 224.0.0.167:53317 (see LocalSendAnnouncer).
 *
 * Scope honesty: LocalSend's default mode is HTTPS with a self-signed cert whose
 * fingerprint is exchanged in announcements; full HTTPS interop needs cert pinning
 * against that fingerprint. This subset speaks plain HTTP, which real LocalSend
 * apps accept when the sender selects the HTTP target (announced protocol="http").
 * DTO/session logic below is unit-tested; on-device interop with a real LocalSend
 * install is Ahmed's verification step.
 */
object LocalSend {
    const val PORT = 53317
    const val MULTICAST_GROUP = "224.0.0.167"
    const val VERSION = "2.0"
    const val BASE = "/api/localsend/v2"
}

data class LsDeviceInfo(
    val alias: String,
    val version: String = LocalSend.VERSION,
    val deviceModel: String? = null,
    val deviceType: String = "mobile",
    val fingerprint: String,
    val port: Int = LocalSend.PORT,
    val protocol: String = "http",
    val download: Boolean = false
) {
    fun toJson(): Map<String, Any?> {
        val m = LinkedHashMap<String, Any?>()
        m["alias"] = alias
        m["version"] = version
        if (deviceModel != null) m["deviceModel"] = deviceModel
        m["deviceType"] = deviceType
        m["fingerprint"] = fingerprint
        m["port"] = port
        m["protocol"] = protocol
        m["download"] = download
        return m
    }

    companion object {
        fun fromJson(m: Map<String, Any?>): LsDeviceInfo? {
            val alias = m.str("alias") ?: return null
            val fp = m.str("fingerprint") ?: return null
            return LsDeviceInfo(
                alias = alias,
                version = m.str("version") ?: LocalSend.VERSION,
                deviceModel = m.str("deviceModel"),
                deviceType = m.str("deviceType") ?: "mobile",
                fingerprint = fp,
                port = m.int("port").takeIf { it > 0 } ?: LocalSend.PORT,
                protocol = m.str("protocol") ?: "https",
                download = m.bool("download")
            )
        }
    }
}

data class LsFileDto(
    val id: String,
    val fileName: String,
    val size: Long,
    val fileType: String,
    val sha256: String? = null,
    val preview: String? = null
) {
    fun toJson(): Map<String, Any?> {
        val m = LinkedHashMap<String, Any?>()
        m["id"] = id
        m["fileName"] = fileName
        m["size"] = size
        m["fileType"] = fileType
        if (sha256 != null) m["sha256"] = sha256
        if (preview != null) m["preview"] = preview
        return m
    }

    companion object {
        fun fromJson(m: Map<String, Any?>): LsFileDto? {
            val id = m.str("id") ?: return null
            val name = m.str("fileName") ?: return null
            return LsFileDto(
                id = id, fileName = name, size = m.long("size"),
                fileType = m.str("fileType") ?: "application/octet-stream",
                sha256 = m.str("sha256"), preview = m.str("preview")
            )
        }
    }
}

class LsSession(
    val id: String,
    val info: LsDeviceInfo,
    val files: Map<String, LsFileDto>,
    val tokens: Map<String, String>
) {
    val received = HashSet<String>()
    @Volatile var cancelled = false
}

/** Session registry — pure logic, unit-tested. */
class LocalSendSessions {
    private val sessions = LinkedHashMap<String, LsSession>()

    @Synchronized
    fun create(info: LsDeviceInfo, files: Map<String, LsFileDto>): LsSession {
        val id = UUID.randomUUID().toString()
        val tokens = files.keys.associateWith { UUID.randomUUID().toString() }
        val session = LsSession(id, info, files, tokens)
        sessions[id] = session
        return session
    }

    @Synchronized
    fun get(id: String?): LsSession? = if (id == null) null else sessions[id]

    @Synchronized
    fun tokenValid(sessionId: String?, fileId: String?, token: String?): Boolean {
        val s = get(sessionId) ?: return false
        if (s.cancelled) return false
        if (fileId == null || token == null) return false
        return s.tokens[fileId] == token
    }

    @Synchronized
    fun markReceived(sessionId: String, fileId: String) {
        sessions[sessionId]?.received?.add(fileId)
    }

    @Synchronized
    fun cancel(sessionId: String?) {
        val s = get(sessionId) ?: return
        s.cancelled = true
        sessions.remove(sessionId)
    }

    /** Builds the prepare-upload response body for [session]. */
    fun prepareResponseJson(session: LsSession): String {
        val filesJson = LinkedHashMap<String, Any?>()
        for ((fileId, token) in session.tokens) filesJson[fileId] = token
        return MiniJson.stringify(linkedMapOf<String, Any?>("sessionId" to session.id, "files" to filesJson))
    }

    /** Parses a prepare-upload request body into (info, files) or null. */
    fun parsePrepareRequest(body: String): Pair<LsDeviceInfo, Map<String, LsFileDto>>? {
        val root = try { MiniJson.parseObject(body) } catch (e: Exception) { return null }
        val info = root.obj("info")?.let { LsDeviceInfo.fromJson(it) } ?: return null
        val filesObj = root.obj("files") ?: return null
        val files = LinkedHashMap<String, LsFileDto>()
        for ((key, value) in filesObj) {
            val m = value as? Map<*, *> ?: continue
            @Suppress("UNCHECKED_CAST")
            val dto = LsFileDto.fromJson(m as Map<String, Any?>) ?: continue
            files[key] = dto
        }
        if (files.isEmpty()) return null
        return info to files
    }
}

/** Server side: lets real LocalSend apps send files to Mersal (HTTP mode). */
class LocalSendServer(
    private val ownInfo: () -> LsDeviceInfo,
    private val approve: (peerName: String, files: List<LsFileDto>) -> Boolean,
    private val sink: ReceiveSink,
    private val onTask: (TransferTask) -> Unit,
    private val onHistory: (HistoryEntry) -> Unit
) {
    val sessions = LocalSendSessions()
    private val server = MiniHttpServer(LocalSend.PORT) { req, res -> handle(req, res) }

    fun start() = server.start()
    fun stop() = server.stop()

    private fun handle(req: HttpRequest, res: HttpResponse) {
        res.contentType = "application/json; charset=utf-8"
        when {
            req.method == "GET" && req.path == "${LocalSend.BASE}/info" -> {
                res.sendText(MiniJson.stringify(ownInfo().toJson()))
            }
            req.method == "POST" && req.path == "${LocalSend.BASE}/register" -> {
                // A peer announcing itself; answer with our device info.
                res.sendText(MiniJson.stringify(ownInfo().toJson()))
            }
            req.method == "POST" && req.path == "${LocalSend.BASE}/prepare-upload" -> {
                val parsed = sessions.parsePrepareRequest(req.readBodyText())
                if (parsed == null) { res.status = 204; res.sendBytes(ByteArray(0)); return }
                val (info, files) = parsed
                if (!approve(info.alias, files.values.toList())) { res.status = 403; res.sendText("{\"message\":\"rejected\"}"); return }
                val session = sessions.create(info, files)
                val task = TransferTask(
                    id = session.id, direction = TransferTask.Direction.RECEIVE,
                    peerName = info.alias, peerAddress = "",
                    fileNames = files.values.map { it.fileName },
                    totalBytes = files.values.sumOf { it.size }, protocol = "localsend"
                )
                sessionTasks[session.id] = task
                onTask(task)
                task.moveTo(TransferState.TRANSFERRING)
                res.sendText(sessions.prepareResponseJson(session))
            }
            req.method == "POST" && req.path == "${LocalSend.BASE}/upload" -> {
                val sessionId = req.query["sessionId"]
                val fileId = req.query["fileId"]
                val token = req.query["token"]
                val session = sessions.get(sessionId)
                if (session == null) { res.status = 409; res.sendText("{\"message\":\"no session\"}"); return }
                if (!sessions.tokenValid(sessionId, fileId, token)) { res.status = 403; res.sendText("{\"message\":\"bad token\"}"); return }
                val dto = session.files[fileId] ?: run { res.status = 400; res.sendText("{}"); return }
                val safeName = Sanitize.fileName(dto.fileName)
                val part = sink.partFile(safeName)
                part.parentFile?.mkdirs()
                val task = sessionTasks[session.id]
                var written = 0L
                var cancelled = false
                FileOutputStream(part).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        // Receive-side cancel (UI cancel / Stop-all) mid-file:
                        // stop reading, keep the partial .part, never publish.
                        if (task != null && task.cancelRequested) { cancelled = true; break }
                        val n = req.body.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        written += n
                        if (task != null) task.doneBytes += n
                    }
                }
                if (cancelled && task != null) {
                    task.moveTo(TransferState.CANCELLED)
                    res.status = 409
                    res.sendText("{\"message\":\"cancelled\"}")
                    return
                }
                sessions.markReceived(session.id, dto.id)
                val saved = try { sink.publish(safeName, part) } catch (e: Exception) { "" }
                onHistory(
                    HistoryEntry(
                        id = UUID.randomUUID().toString(), direction = "receive", peerName = session.info.alias,
                        fileName = safeName, size = written, timestamp = System.currentTimeMillis(),
                        status = "completed", protocol = "localsend", savedPath = saved
                    )
                )
                if (task != null && session.received.size >= session.files.size) task.moveTo(TransferState.COMPLETED)
                res.sendText("{}")
            }
            req.method == "POST" && req.path == "${LocalSend.BASE}/cancel" -> {
                sessions.cancel(req.query["sessionId"])
                sessionTasks.remove(req.query["sessionId"])?.moveTo(TransferState.CANCELLED)
                res.sendText("{}")
            }
            else -> { res.status = 404; res.sendText("{\"message\":\"not found\"}") }
        }
    }

    private val sessionTasks = HashMap<String, TransferTask>()
}

/** Client side: sends files from Mersal to a LocalSend peer (HTTP mode). */
object LocalSendClient {

    fun send(
        host: String,
        port: Int,
        ownInfo: LsDeviceInfo,
        items: List<OutgoingSource>,
        task: TransferTask,
        onHistory: (HistoryEntry) -> Unit
    ) {
        try {
            task.moveTo(TransferState.CONNECTING)
            // register (best effort — prepare-upload carries our info anyway)
            try { postJson("http://$host:$port${LocalSend.BASE}/register", MiniJson.stringify(ownInfo.toJson())) } catch (e: Exception) {}

            val files = LinkedHashMap<String, Any?>()
            val dtos = ArrayList<Pair<LsFileDto, OutgoingSource>>()
            for (src in items) {
                val dto = LsFileDto(
                    id = UUID.randomUUID().toString(),
                    fileName = Sanitize.fileName(src.relPath),
                    size = src.size,
                    fileType = Sanitize.mimeFor(src.relPath)
                )
                files[dto.id] = dto.toJson()
                dtos.add(dto to src)
            }
            val prepareBody = MiniJson.stringify(
                linkedMapOf<String, Any?>("info" to ownInfo.toJson(), "files" to files)
            )
            task.moveTo(TransferState.WAITING_ACCEPT)
            val (code, responseText) = postJson("http://$host:$port${LocalSend.BASE}/prepare-upload", prepareBody)
            if (code == 403) { task.moveTo(TransferState.REJECTED); return }
            if (code != 200) throw IllegalStateException("prepare-upload HTTP $code")
            val response = MiniJson.parseObject(responseText)
            val sessionId = response.str("sessionId") ?: throw IllegalStateException("no sessionId")
            val tokensObj = response.obj("files") ?: throw IllegalStateException("no tokens")

            task.moveTo(TransferState.TRANSFERRING)
            for ((dto, src) in dtos) {
                if (task.cancelRequested) {
                    try { postJson("http://$host:$port${LocalSend.BASE}/cancel?sessionId=$sessionId", "") } catch (e: Exception) {}
                    task.moveTo(TransferState.CANCELLED)
                    return
                }
                val token = tokensObj.str(dto.id) ?: throw IllegalStateException("no token for ${dto.fileName}")
                task.currentFile = dto.fileName
                val url = URL("http://$host:$port${LocalSend.BASE}/upload?sessionId=$sessionId&fileId=${dto.id}&token=$token")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(src.size)
                conn.connectTimeout = 10_000
                conn.readTimeout = 120_000
                src.open().buffered().use { input ->
                    conn.outputStream.use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            task.doneBytes += n
                        }
                    }
                }
                val rc = conn.responseCode
                if (rc != 200) throw IllegalStateException("upload HTTP $rc for ${dto.fileName}")
                onHistory(
                    HistoryEntry(
                        id = UUID.randomUUID().toString(), direction = "send", peerName = host,
                        fileName = dto.fileName, size = dto.size, timestamp = System.currentTimeMillis(),
                        status = "completed", protocol = "localsend"
                    )
                )
            }
            task.moveTo(TransferState.COMPLETED)
        } catch (e: Exception) {
            if (task.cancelRequested) task.moveTo(TransferState.CANCELLED)
            else if (!task.state.isTerminal()) { task.error = e.message ?: e.javaClass.simpleName; task.moveTo(TransferState.FAILED) }
        }
    }

    private fun postJson(url: String, body: String): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 10_000
        conn.readTimeout = 60_000
        conn.setRequestProperty("Content-Type", "application/json")
        val bytes = body.toByteArray(Charsets.UTF_8)
        conn.setFixedLengthStreamingMode(bytes.size)
        conn.outputStream.use { it.write(bytes) }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.readBytes()?.toString(Charsets.UTF_8) ?: ""
        return code to text
    }
}

/** UDP multicast announcements, compatible with LocalSend's discovery shape. */
class LocalSendAnnouncer(
    private val ownInfo: () -> LsDeviceInfo,
    private val onPeer: (com.ahmed.mersal.net.Peer) -> Unit
) {
    @Volatile private var running = false
    private var socket: java.net.MulticastSocket? = null

    fun start() {
        if (running) return
        running = true
        Thread({
            try {
                val s = java.net.MulticastSocket(LocalSend.PORT)
                socket = s
                val group = java.net.InetSocketAddress(java.net.InetAddress.getByName(LocalSend.MULTICAST_GROUP), LocalSend.PORT)
                try { s.joinGroup(group, null) } catch (e: Exception) {
                    @Suppress("DEPRECATION") s.joinGroup(group.address)
                }
                val buf = ByteArray(4096)
                while (running) {
                    val packet = java.net.DatagramPacket(buf, buf.size)
                    s.receive(packet)
                    try {
                        val m = MiniJson.parseObject(String(packet.data, 0, packet.length, Charsets.UTF_8))
                        val alias = m.str("alias") ?: continue
                        val fp = m.str("fingerprint") ?: ""
                        val own = ownInfo()
                        if (fp == own.fingerprint) continue
                        val ip = packet.address?.hostAddress ?: continue
                        onPeer(com.ahmed.mersal.net.Peer(alias, ip, m.int("port").takeIf { it > 0 } ?: LocalSend.PORT, "localsend"))
                    } catch (e: Exception) {}
                }
            } catch (e: Exception) {
                // multicast unavailable — HTTP discovery paths still work
            }
        }, "mersal-localsend-announce").apply { isDaemon = true; start() }
        Thread({
            // announce ourselves every 5s
            while (running) {
                try {
                    val info = ownInfo()
                    val payload = MiniJson.stringify(
                        info.toJson() + ("announce" to true)
                    ).toByteArray(Charsets.UTF_8)
                    val s = socket
                    if (s != null && !s.isClosed) {
                        s.send(java.net.DatagramPacket(payload, payload.size, java.net.InetAddress.getByName(LocalSend.MULTICAST_GROUP), LocalSend.PORT))
                    }
                } catch (e: Exception) {}
                try { Thread.sleep(5000) } catch (e: InterruptedException) { return@Thread }
            }
        }, "mersal-localsend-send").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        try { socket?.close() } catch (e: Exception) {}
        socket = null
    }
}
