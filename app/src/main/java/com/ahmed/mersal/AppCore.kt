package com.ahmed.mersal

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.OpenableColumns
import com.ahmed.mersal.core.Protocol
import com.ahmed.mersal.core.QrPayload
import com.ahmed.mersal.core.Sanitize
import com.ahmed.mersal.core.TransferTask
import com.ahmed.mersal.data.HistoryEntry
import com.ahmed.mersal.data.HistoryStore
import com.ahmed.mersal.data.Publisher
import com.ahmed.mersal.localsend.LocalSendAnnouncer
import com.ahmed.mersal.localsend.LocalSendClient
import com.ahmed.mersal.localsend.LocalSendServer
import com.ahmed.mersal.localsend.LsDeviceInfo
import com.ahmed.mersal.net.Discovery
import com.ahmed.mersal.net.OutgoingSource
import com.ahmed.mersal.net.Peer
import com.ahmed.mersal.net.TransferClient
import com.ahmed.mersal.net.TransferServer
import com.ahmed.mersal.web.WebShareServer
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** An outgoing file backed by a content URI (SAF picker, sharesheet, folder walk). */
class UriSource(
    private val context: Context,
    val uri: Uri,
    override val relPath: String,
    private val knownSize: Long = -1
) : OutgoingSource {
    override val size: Long by lazy {
        if (knownSize >= 0) knownSize else querySize()
    }

    private fun querySize(): Long {
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val v = c.getLong(0)
                    if (v > 0) return v
                }
            }
        } catch (e: Exception) {}
        return try {
            context.contentResolver.openInputStream(uri)?.use { s ->
                var total = 0L
                val buf = ByteArray(64 * 1024)
                while (true) { val n = s.read(buf); if (n < 0) break; total += n }
                total
            } ?: 0L
        } catch (e: Exception) { 0L }
    }

    override fun open(): InputStream =
        context.contentResolver.openInputStream(uri) ?: throw IllegalStateException("cannot open $uri")
}

/** A user decision request from one of the receive servers, shown by MainActivity. */
class PendingApproval(
    val peerName: String,
    val fileDescriptions: List<String>,
    val totalBytes: Long
) {
    private val latch = CountDownLatch(1)
    @Volatile var accepted: Boolean = false
    fun resolve(accept: Boolean) { accepted = accept; latch.countDown() }
    fun await(timeoutSec: Long): Boolean {
        latch.await(timeoutSec, TimeUnit.SECONDS)
        return accepted
    }
}

/** Single wiring point for engines, prefs, tasks, peers and staged outgoing files. */
object AppCore {
    private const val PREFS = "mersal_prefs"

    lateinit var appContext: Context
        private set
    private var initialized = false

    lateinit var history: HistoryStore
        private set
    lateinit var publisher: Publisher
        private set

    val tasks = CopyOnWriteArrayList<TransferTask>()
    val staged = CopyOnWriteArrayList<OutgoingSource>()
    @Volatile var pendingApproval: PendingApproval? = null

    /** A Mersal peer captured by QR scan (Send page), waiting for files to be staged. */
    @Volatile var scannedPeer: QrPayload.Connect? = null
    @Volatile var enginesRunning = false

    private var transferServer: TransferServer? = null
    private var localSendServer: LocalSendServer? = null
    private var webServer: WebShareServer? = null
    private var discovery: Discovery? = null
    private var announcer: LocalSendAnnouncer? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    private val peerMap = LinkedHashMap<String, Peer>()
    val peers: List<Peer>
        get() = synchronized(peerMap) { ArrayList(peerMap.values) }

    // ---------- prefs ----------
    private fun prefs() = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var deviceName: String
        get() = prefs().getString("device_name", null) ?: (Build.MODEL ?: "Mersal")
        set(v) = prefs().edit().putString("device_name", v).apply()

    val receiveCode: String
        get() {
            var code = prefs().getString("receive_code", null)
            if (code == null) {
                code = "%06d".format((0..999999).random())
                prefs().edit().putString("receive_code", code).apply()
            }
            return code
        }

    fun regenerateCode() {
        prefs().edit().putString("receive_code", "%06d".format((0..999999).random())).apply()
    }

    val webPin: String
        get() {
            var pin = prefs().getString("web_pin", null)
            if (pin == null) {
                pin = "%04d".format((0..9999).random())
                prefs().edit().putString("web_pin", pin).apply()
            }
            return pin
        }

    val fingerprint: String
        get() {
            var fp = prefs().getString("fingerprint", null)
            if (fp == null) {
                fp = UUID.randomUUID().toString()
                prefs().edit().putString("fingerprint", fp).apply()
            }
            return fp
        }

    var safTreeUriString: String?
        get() = prefs().getString("saf_tree", null)
        set(v) = prefs().edit().putString("saf_tree", v).apply()

    var receivingEnabled: Boolean
        get() = prefs().getBoolean("receiving_enabled", true)
        set(v) = prefs().edit().putBoolean("receiving_enabled", v).apply()

    // ---------- lifecycle ----------
    fun init(context: Context) {
        if (initialized) return
        initialized = true
        appContext = context.applicationContext
        history = HistoryStore(File(appContext.filesDir, "history.json"))
        publisher = Publisher(appContext) {
            safTreeUriString?.let { Uri.parse(it) }
        }
    }

    fun ownLsInfo(): LsDeviceInfo = LsDeviceInfo(
        alias = deviceName,
        deviceModel = Build.MODEL,
        deviceType = "mobile",
        fingerprint = fingerprint,
        port = com.ahmed.mersal.localsend.LocalSend.PORT,
        protocol = "http",
        download = false
    )

    fun webShareDir(): File = File(appContext.filesDir, "webshare").apply { mkdirs() }
    private fun webUploadDir(): File = File(appContext.filesDir, "webupload").apply { mkdirs() }

    fun startEngines() {
        if (enginesRunning) return
        enginesRunning = true
        acquireMulticastLock()
        transferServer = TransferServer(
            deviceName = { deviceName },
            expectedCode = { receiveCode },
            approve = { peer, files -> requestApproval(peer, files.map { "${it.path} (${Sanitize.formatSize(it.size)})" }, files.sumOf { it.size }) },
            sink = publisher,
            onTask = { addTask(it) },
            onHistory = { history.add(it) }
        ).also { it.start() }
        localSendServer = LocalSendServer(
            ownInfo = { ownLsInfo() },
            approve = { peer, files -> requestApproval(peer, files.map { "${it.fileName} (${Sanitize.formatSize(it.size)})" }, files.sumOf { it.size }) },
            sink = publisher,
            onTask = { addTask(it) },
            onHistory = { history.add(it) }
        ).also { it.start() }
        webServer = WebShareServer(
            shareDir = webShareDir(),
            uploadDir = webUploadDir(),
            pin = { webPin },
            onUploaded = { name, size ->
                val stagedFile = File(webUploadDir(), name)
                val saved = try { publisher.publish(name, stagedFile) } catch (e: Exception) { "" }
                history.add(
                    HistoryEntry(
                        id = UUID.randomUUID().toString(), direction = "receive", peerName = "web",
                        fileName = name, size = size, timestamp = System.currentTimeMillis(),
                        status = "completed", protocol = "web", savedPath = saved
                    )
                )
            }
        ).also { it.start() }
        discovery = Discovery({ deviceName }, { list -> mergePeers(list) }).also { it.start() }
        announcer = LocalSendAnnouncer({ ownLsInfo() }, { peer -> mergePeers(listOf(peer)) }).also { it.start() }
    }

    fun stopEngines() {
        enginesRunning = false
        transferServer?.stop(); transferServer = null
        localSendServer?.stop(); localSendServer = null
        webServer?.stop(); webServer = null
        discovery?.stop(); discovery = null
        announcer?.stop(); announcer = null
        try { multicastLock?.release() } catch (e: Exception) {}
        multicastLock = null
    }

    private fun acquireMulticastLock() {
        try {
            val wm = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            multicastLock = wm.createMulticastLock("mersal-discovery").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            // Discovery still works for broadcast in most cases without the lock.
        }
    }

    private fun mergePeers(list: List<Peer>) {
        synchronized(peerMap) {
            for (p in list) peerMap[p.key] = p
            val now = System.currentTimeMillis()
            val it = peerMap.entries.iterator()
            while (it.hasNext()) {
                if (now - it.next().value.lastSeen > 20_000) it.remove()
            }
        }
    }

    // ---------- approvals ----------
    fun requestApproval(peerName: String, descriptions: List<String>, totalBytes: Long): Boolean {
        val pending = PendingApproval(peerName, descriptions, totalBytes)
        pendingApproval = pending
        val result = pending.await(90)
        if (pendingApproval === pending) pendingApproval = null
        return result
    }

    // ---------- tasks / sending ----------
    fun addTask(task: TransferTask) {
        tasks.add(0, task)
        while (tasks.size > 30) tasks.removeAt(tasks.lastIndex)
    }

    fun activeTasks(): List<TransferTask> = tasks.filter { !it.state.isTerminal() }

    fun startService() {
        val intent = Intent(appContext, TransferService::class.java)
        if (Build.VERSION.SDK_INT >= 26) appContext.startForegroundService(intent)
        else appContext.startService(intent)
    }

    /** Sends the staged items to a Mersal peer (own protocol). Blocking parts run on a new thread. */
    fun sendStagedToMersal(host: String, code: String) {
        val items = ArrayList(staged)
        if (items.isEmpty()) return
        val task = TransferTask(
            id = UUID.randomUUID().toString(), direction = TransferTask.Direction.SEND,
            peerName = host, peerAddress = host,
            fileNames = items.map { it.relPath }, totalBytes = items.sumOf { it.size }
        )
        addTask(task)
        startService()
        Thread({
            TransferClient.send(host, Protocol.PORT, code, deviceName, items, task) { history.add(it) }
        }, "mersal-send").apply { isDaemon = true; start() }
    }

    /** Sends the staged items to a LocalSend peer (HTTP subset). */
    fun sendStagedToLocalSend(host: String, port: Int) {
        val items = ArrayList(staged)
        if (items.isEmpty()) return
        val task = TransferTask(
            id = UUID.randomUUID().toString(), direction = TransferTask.Direction.SEND,
            peerName = host, peerAddress = host,
            fileNames = items.map { it.relPath }, totalBytes = items.sumOf { it.size },
            protocol = "localsend"
        )
        addTask(task)
        startService()
        Thread({
            LocalSendClient.send(host, port, ownLsInfo(), items, task) { history.add(it) }
        }, "mersal-localsend-send").apply { isDaemon = true; start() }
    }

    fun displayNameFor(uri: Uri): String {
        try {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val name = c.getString(0)
                    if (!name.isNullOrBlank()) return name
                }
            }
        } catch (e: Exception) {}
        return Sanitize.fileName(uri.lastPathSegment ?: "file")
    }
}
