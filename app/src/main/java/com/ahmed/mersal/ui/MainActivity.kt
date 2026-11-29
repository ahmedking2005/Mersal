package com.ahmed.mersal.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.ahmed.mersal.AppCore
import com.ahmed.mersal.PendingApproval
import com.ahmed.mersal.R
import com.ahmed.mersal.UriSource
import com.ahmed.mersal.core.Protocol
import com.ahmed.mersal.core.QrPayload
import com.ahmed.mersal.core.Sanitize
import com.ahmed.mersal.core.TransferState
import com.ahmed.mersal.core.TransferTask
import com.ahmed.mersal.data.TreeWalker
import com.ahmed.mersal.net.Discovery
import com.ahmed.mersal.net.FileSource
import com.ahmed.mersal.net.OutgoingSource
import com.ahmed.mersal.web.WebShareServer
import java.io.File
import java.text.DateFormat
import java.util.Date

class MainActivity : Activity() {

    private var currentTab = 0
    private lateinit var content: FrameLayout
    private val tabLabels = ArrayList<TextView>()
    private val handler = Handler(Looper.getMainLooper())

    // dynamic containers (refilled by the refresh loop)
    private var stagedContainer: LinearLayout? = null
    private var scannedContainer: LinearLayout? = null
    private var peersContainer: LinearLayout? = null
    private var connectQrImage: ImageView? = null
    private var webQrImage: ImageView? = null
    private var tasksContainer: LinearLayout? = null
    private var historyContainer: LinearLayout? = null
    private var folderLabel: TextView? = null
    private var shownApproval: PendingApproval? = null

    private val refreshRunnable = object : Runnable {
        override fun run() {
            refreshDynamic()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (!Glass.isNight(this)) setTheme(R.style.AppThemeLight)
        super.onCreate(savedInstanceState)
        AppCore.init(this)
        if (Build.VERSION.SDK_INT >= 33) {
            try { requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7) } catch (e: Exception) {}
        }
        val root = Glass.rootLayout(this)
        content = FrameLayout(this)
        content.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        )
        root.addView(content)
        root.addView(buildBottomBar())
        setContentView(root)
        showTab(0)
        if (AppCore.receivingEnabled) AppCore.startService()
    }

    override fun onResume() {
        super.onResume()
        handler.post(refreshRunnable)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(refreshRunnable)
    }

    // ---------------- bottom bar (floating glass, 4 items — checklist §أ) ----------------
    private fun buildBottomBar(): LinearLayout {
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.setBackgroundResource(Glass.barDrawable(this))
        bar.setPadding(Glass.dp(this, 8), Glass.dp(this, 8), Glass.dp(this, 8), Glass.dp(this, 8))
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.setMargins(Glass.dp(this, 16), Glass.dp(this, 4), Glass.dp(this, 16), Glass.dp(this, 12))
        bar.layoutParams = lp
        val tabs = listOf(
            "⬆  " + getString(R.string.tab_send),
            "⬇  " + getString(R.string.tab_receive),
            "⇄  " + getString(R.string.tab_transfers),
            "🕘  " + getString(R.string.tab_history)
        )
        tabLabels.clear()
        for ((index, label) in tabs.withIndex()) {
            val tv = TextView(this)
            tv.text = label
            tv.textSize = 13f
            tv.gravity = Gravity.CENTER
            tv.setPadding(0, Glass.dp(this, 10), 0, Glass.dp(this, 10))
            tv.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            tv.setOnClickListener { showTab(index) }
            tabLabels.add(tv)
            bar.addView(tv)
        }
        return bar
    }

    private fun showTab(index: Int) {
        currentTab = index
        stagedContainer = null; scannedContainer = null; peersContainer = null; tasksContainer = null; historyContainer = null
        connectQrImage = null; webQrImage = null
        for ((i, tv) in tabLabels.withIndex()) {
            if (i == index) {
                tv.setTextColor(Glass.accent())
                tv.typeface = Typeface.DEFAULT_BOLD
            } else {
                tv.setTextColor(Glass.textSecondary(this))
                tv.typeface = Typeface.DEFAULT
            }
        }
        content.removeAllViews()
        val page = when (index) {
            0 -> buildSendPage()
            1 -> buildReceivePage()
            2 -> buildTransfersPage()
            else -> buildHistoryPage()
        }
        content.addView(page)
        refreshDynamic()
    }

    private fun scrollPage(inner: LinearLayout): ScrollView {
        val sv = ScrollView(this)
        sv.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        )
        inner.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        sv.addView(inner)
        return sv
    }

    private fun pageColumn(): LinearLayout {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        return col
    }

    // ---------------- Send page ----------------
    private fun buildSendPage(): View {
        val col = pageColumn()
        col.addView(Glass.largeTitle(this, getString(R.string.send_title), getString(R.string.send_subtitle)))

        val pickCard = Glass.card(this)
        val pickRow = Glass.row(this)
        pickRow.addView(Glass.capsuleButton(this, getString(R.string.pick_files)) { pickFiles() })
        pickRow.addView(Glass.capsuleButton(this, getString(R.string.pick_folder)) { pickFolder(REQ_PICK_FOLDER) })
        pickRow.addView(Glass.capsuleButton(this, getString(R.string.pick_app)) { pickApp() })
        pickCard.addView(pickRow)
        val scanRow = Glass.row(this)
        scanRow.addView(Glass.capsuleButton(this, getString(R.string.qr_scan_btn)) {
            startActivityForResult(Intent(this, QrScannerActivity::class.java), REQ_QR_SCAN)
        })
        pickCard.addView(scanRow)
        col.addView(pickCard)

        val scannedHolder = LinearLayout(this); scannedHolder.orientation = LinearLayout.VERTICAL
        scannedContainer = scannedHolder
        col.addView(scannedHolder)

        val stagedCard = Glass.card(this)
        val stagedHead = Glass.row(this)
        stagedHead.addView(Glass.label(this, getString(R.string.staged_title), 16f, bold = true))
        val clearBtn = Glass.capsuleButton(this, getString(R.string.clear)) {
            AppCore.staged.clear()
            refreshDynamic()
        }
        stagedHead.addView(clearBtn)
        stagedCard.addView(stagedHead)
        val sc = LinearLayout(this); sc.orientation = LinearLayout.VERTICAL
        stagedCard.addView(sc)
        stagedContainer = sc
        col.addView(stagedCard)

        val peersCard = Glass.card(this)
        peersCard.addView(Glass.label(this, getString(R.string.peers_title), 16f, bold = true))
        val pc = LinearLayout(this); pc.orientation = LinearLayout.VERTICAL
        peersCard.addView(pc)
        peersContainer = pc
        col.addView(peersCard)

        val manualCard = Glass.card(this)
        manualCard.addView(Glass.label(this, getString(R.string.manual_title), 16f, bold = true))
        val ipInput = glassInput(getString(R.string.hint_ip), numeric = false)
        val codeInput = glassInput(getString(R.string.hint_code), numeric = true)
        manualCard.addView(ipInput)
        manualCard.addView(codeInput)
        manualCard.addView(Glass.primaryButton(this, getString(R.string.send_now)) {
            val ip = ipInput.text.toString().trim()
            val code = codeInput.text.toString().trim()
            when {
                AppCore.staged.isEmpty() -> toast(getString(R.string.need_files))
                ip.isEmpty() || code.length < 4 -> toast(getString(R.string.need_peer))
                else -> {
                    AppCore.sendStagedToMersal(ip, code)
                    showTab(2)
                }
            }
        })
        col.addView(manualCard)
        col.addView(Glass.spacer(this, 10))
        return scrollPage(col)
    }

    // ---------------- QR plates (Receive page) ----------------
    private fun qrImageView(): ImageView {
        val iv = ImageView(this)
        val size = Glass.dp(this, 200)
        iv.layoutParams = LinearLayout.LayoutParams(size, size)
        iv.scaleType = ImageView.ScaleType.FIT_CENTER
        return iv
    }

    /** White rounded plate behind a QR — the code itself stays pure black-on-white for scannability. */
    private fun qrPlate(image: ImageView): LinearLayout {
        val plate = LinearLayout(this)
        plate.orientation = LinearLayout.VERTICAL
        plate.gravity = Gravity.CENTER
        plate.setBackgroundResource(R.drawable.qr_white)
        plate.setPadding(Glass.dp(this, 12), Glass.dp(this, 12), Glass.dp(this, 12), Glass.dp(this, 12))
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.gravity = Gravity.CENTER_HORIZONTAL
        lp.setMargins(0, Glass.dp(this, 8), 0, Glass.dp(this, 8))
        plate.layoutParams = lp
        plate.addView(image)
        return plate
    }

    /** (Re)generates both Receive-page QRs from the current IP / code / PIN. */
    private fun refreshQrImages(ips: List<String>) {
        val ip = ips.firstOrNull() ?: return
        val payload = QrPayload.encode(listOf(ip), Protocol.PORT, AppCore.receiveCode, AppCore.deviceName)
        connectQrImage?.setImageBitmap(QrRender.bitmap(payload, 560))
        val webUrl = "http://$ip:${WebShareServer.PORT}/?pin=${AppCore.webPin}"
        webQrImage?.setImageBitmap(QrRender.bitmap(webUrl, 560))
    }

    private fun glassInput(hint: String, numeric: Boolean): EditText {
        val et = EditText(this)
        et.hint = hint
        et.setSingleLine(true)
        et.textSize = 15f
        et.setTextColor(Glass.textPrimary(this))
        et.setHintTextColor(Glass.textSecondary(this))
        et.setBackgroundResource(Glass.capsuleDrawable(this))
        et.setPadding(Glass.dp(this, 16), Glass.dp(this, 10), Glass.dp(this, 16), Glass.dp(this, 10))
        if (numeric) et.inputType = InputType.TYPE_CLASS_NUMBER
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.setMargins(0, Glass.dp(this, 6), 0, Glass.dp(this, 6))
        et.layoutParams = lp
        return et
    }

    // ---------------- Receive page ----------------
    private fun buildReceivePage(): View {
        val col = pageColumn()
        col.addView(Glass.largeTitle(this, getString(R.string.receive_title), getString(R.string.receive_subtitle)))

        val toggleCard = Glass.card(this)
        val row = Glass.row(this)
        val stateLabel = Glass.label(
            this,
            if (AppCore.receivingEnabled) getString(R.string.receiving) else getString(R.string.not_receiving),
            16f, bold = true
        )
        row.addView(stateLabel)
        val sw = Switch(this)
        sw.isChecked = AppCore.receivingEnabled
        sw.setOnCheckedChangeListener { _, checked ->
            AppCore.receivingEnabled = checked
            stateLabel.text = if (checked) getString(R.string.receiving) else getString(R.string.not_receiving)
            if (checked) {
                AppCore.startService()
            } else {
                try { stopService(android.content.Intent(this, com.ahmed.mersal.TransferService::class.java)) } catch (e: Exception) {}
                AppCore.stopEngines()
            }
        }
        row.addView(sw)
        toggleCard.addView(row)
        toggleCard.addView(Glass.label(this, getString(R.string.toggle_hint), 13f, secondary = true))
        // Full STOP (Ahmed's v1.0.2 request): kills receiving + the foreground
        // service + its notification in one tap, and receiving stays off across
        // app restarts until the user turns it back on.
        toggleCard.addView(Glass.primaryButton(this, getString(R.string.stop_service_btn)) {
            AppCore.receivingEnabled = false
            try { stopService(android.content.Intent(this, com.ahmed.mersal.TransferService::class.java)) } catch (e: Exception) {}
            AppCore.stopEngines()
            showTab(1)
        })
        col.addView(toggleCard)

        val infoCard = Glass.card(this)
        infoCard.addView(Glass.label(this, getString(R.string.your_addresses), 16f, bold = true))
        val ips = Discovery.localIpv4Addresses()
        infoCard.addView(
            Glass.label(
                this,
                if (ips.isEmpty()) getString(R.string.no_network) else ips.joinToString("\n"),
                16f
            )
        )
        infoCard.addView(Glass.spacer(this, 6))
        infoCard.addView(Glass.label(this, getString(R.string.your_code), 13f, secondary = true))
        val codeLabel = Glass.label(this, AppCore.receiveCode, 34f, bold = true)
        infoCard.addView(codeLabel)
        infoCard.addView(Glass.capsuleButton(this, getString(R.string.new_code)) {
            AppCore.regenerateCode()
            codeLabel.text = AppCore.receiveCode
            refreshQrImages(ips)
        })
        col.addView(infoCard)

        val qrCard = Glass.card(this)
        qrCard.addView(Glass.label(this, getString(R.string.qr_connect_title), 16f, bold = true))
        connectQrImage = qrImageView()
        qrCard.addView(qrPlate(connectQrImage!!))
        qrCard.addView(Glass.label(this, getString(R.string.qr_connect_hint), 13f, secondary = true))
        qrCard.addView(Glass.spacer(this, 12))
        qrCard.addView(Glass.label(this, getString(R.string.qr_web_title), 16f, bold = true))
        webQrImage = qrImageView()
        qrCard.addView(qrPlate(webQrImage!!))
        qrCard.addView(Glass.label(this, getString(R.string.qr_web_hint), 13f, secondary = true))
        col.addView(qrCard)
        refreshQrImages(ips)

        val webCard = Glass.card(this)
        webCard.addView(Glass.label(this, getString(R.string.web_title), 16f, bold = true))
        val firstIp = ips.firstOrNull() ?: "0.0.0.0"
        webCard.addView(Glass.label(this, "${getString(R.string.web_url_label)}: http://$firstIp:${WebShareServer.PORT}", 15f))
        webCard.addView(Glass.label(this, "${getString(R.string.web_pin_label)}: ${AppCore.webPin}", 15f))
        col.addView(webCard)

        val hintCard = Glass.card(this)
        hintCard.addView(Glass.label(this, getString(R.string.hotspot_hint), 13f, secondary = true))
        col.addView(hintCard)
        col.addView(Glass.spacer(this, 10))
        return scrollPage(col)
    }

    // ---------------- Transfers page ----------------
    private fun buildTransfersPage(): View {
        val col = pageColumn()
        col.addView(Glass.largeTitle(this, getString(R.string.transfers_title)))
        val tc = LinearLayout(this); tc.orientation = LinearLayout.VERTICAL
        tasksContainer = tc
        col.addView(tc)
        return scrollPage(col)
    }

    // ---------------- History + settings page ----------------
    private fun buildHistoryPage(): View {
        val col = pageColumn()
        col.addView(Glass.largeTitle(this, getString(R.string.history_title)))
        val hc = LinearLayout(this); hc.orientation = LinearLayout.VERTICAL
        historyContainer = hc
        col.addView(hc)

        val clearCard = Glass.card(this)
        clearCard.addView(Glass.capsuleButton(this, getString(R.string.clear_history)) {
            AppCore.history.clear()
            refreshDynamic()
        })
        col.addView(clearCard)

        val settingsCard = Glass.card(this)
        settingsCard.addView(Glass.label(this, getString(R.string.settings_title), 16f, bold = true))
        settingsCard.addView(Glass.label(this, getString(R.string.device_name_label), 13f, secondary = true))
        val nameInput = glassInput(AppCore.deviceName, numeric = false)
        nameInput.setText(AppCore.deviceName)
        settingsCard.addView(nameInput)
        settingsCard.addView(Glass.capsuleButton(this, getString(R.string.save)) {
            val v = nameInput.text.toString().trim()
            if (v.isNotEmpty()) AppCore.deviceName = v
        })
        settingsCard.addView(Glass.spacer(this, 8))
        settingsCard.addView(Glass.label(this, getString(R.string.receive_folder_label), 13f, secondary = true))
        val fl = Glass.label(this, folderLabelText(), 14f)
        folderLabel = fl
        settingsCard.addView(fl)
        settingsCard.addView(Glass.capsuleButton(this, getString(R.string.pick_folder_btn)) { pickFolder(REQ_DEST_FOLDER) })
        settingsCard.addView(Glass.spacer(this, 8))
        settingsCard.addView(Glass.capsuleButton(this, getString(R.string.share_web_btn)) { shareReceivedToWeb() })
        col.addView(settingsCard)

        val aboutCard = Glass.card(this)
        aboutCard.addView(Glass.label(this, getString(R.string.about_title), 16f, bold = true))
        aboutCard.addView(Glass.label(this, getString(R.string.about_text), 13f, secondary = true))
        aboutCard.addView(Glass.label(this, getString(R.string.version_label), 12f, secondary = true))
        col.addView(aboutCard)
        col.addView(Glass.spacer(this, 10))
        return scrollPage(col)
    }

    private fun folderLabelText(): String =
        AppCore.safTreeUriString?.let { Uri.decode(it).substringAfterLast('/') }
            ?: getString(R.string.folder_not_set)

    // ---------------- dynamic refresh ----------------
    private fun refreshDynamic() {
        stagedContainer?.let { fillStaged(it) }
        scannedContainer?.let { fillScanned(it) }
        peersContainer?.let { fillPeers(it) }
        tasksContainer?.let { fillTasks(it) }
        historyContainer?.let { fillHistory(it) }
        checkApproval()
    }

    private fun fillStaged(container: LinearLayout) {
        container.removeAllViews()
        if (AppCore.staged.isEmpty()) {
            container.addView(Glass.label(this, getString(R.string.staged_empty), 13f, secondary = true))
            return
        }
        for (item in ArrayList(AppCore.staged)) {
            val row = Glass.row(this)
            val text = Glass.label(this, "• ${item.relPath}  (${Sanitize.formatSize(item.size)})", 14f)
            text.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            row.addView(text)
            row.addView(Glass.capsuleButton(this, "↗") { shareOut(item) })
            row.addView(Glass.capsuleButton(this, "✕") {
                AppCore.staged.remove(item)
                refreshDynamic()
            })
            container.addView(row)
        }
    }

    private fun fillScanned(container: LinearLayout) {
        container.removeAllViews()
        val peer = AppCore.scannedPeer ?: return
        val name = peer.name.ifBlank { peer.primaryHost }
        val card = Glass.card(this)
        card.addView(Glass.label(this, getString(R.string.qr_scanned_card_title), 16f, bold = true))
        card.addView(Glass.label(this, "📷 $name · ${peer.primaryHost}", 14f))
        val row = Glass.row(this)
        row.addView(Glass.capsuleButton(this, getString(R.string.send_to_peer, name)) {
            if (AppCore.staged.isEmpty()) {
                toast(getString(R.string.need_files))
            } else {
                AppCore.sendStagedToMersal(peer.primaryHost, peer.code)
                AppCore.scannedPeer = null
                showTab(2)
            }
        })
        row.addView(Glass.capsuleButton(this, "✕") {
            AppCore.scannedPeer = null
            refreshDynamic()
        })
        card.addView(row)
        container.addView(card)
    }

    /** Handles raw text coming back from the QR scanner (Mersal payload or foreign QR). */
    private fun handleQrText(text: String) {
        val parsed = QrPayload.parse(text)
        if (parsed != null) {
            val name = parsed.name.ifBlank { parsed.primaryHost }
            if (AppCore.staged.isNotEmpty()) {
                AppCore.sendStagedToMersal(parsed.primaryHost, parsed.code)
                showTab(2)
            } else {
                AppCore.scannedPeer = parsed
                toast(getString(R.string.qr_scanned_peer, name))
                refreshDynamic()
            }
            return
        }
        // Foreign QR: show the content, offer copy, and open when it is a web link.
        val isUrl = text.startsWith("http://", ignoreCase = true) || text.startsWith("https://", ignoreCase = true)
        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.qr_foreign_title)
            .setMessage(text)
            .setPositiveButton(R.string.qr_close, null)
            .setNeutralButton(R.string.qr_copy) { _, _ ->
                val cm = getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("qr", text))
                toast(getString(R.string.qr_copied))
            }
        if (isUrl) {
            builder.setNegativeButton(R.string.qr_open) { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(text)))
                } catch (e: Exception) {
                    toast(getString(R.string.error_share_no_app))
                }
            }
        }
        builder.show()
    }

    private fun fillPeers(container: LinearLayout) {
        container.removeAllViews()
        val peers = AppCore.peers
        if (peers.isEmpty()) {
            container.addView(Glass.label(this, getString(R.string.peers_empty), 13f, secondary = true))
            return
        }
        for (peer in peers) {
            val kindLabel = if (peer.kind == "localsend") getString(R.string.peer_localsend) else getString(R.string.peer_mersal)
            val btn = Glass.capsuleButton(this, "📱 ${peer.name} · ${peer.address} · $kindLabel") {
                if (AppCore.staged.isEmpty()) {
                    toast(getString(R.string.need_files))
                } else if (peer.kind == "localsend") {
                    AppCore.sendStagedToLocalSend(peer.address, peer.port)
                    showTab(2)
                } else {
                    promptCode(peer.name) { code ->
                        AppCore.sendStagedToMersal(peer.address, code)
                        showTab(2)
                    }
                }
            }
            btn.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            container.addView(btn)
        }
    }

    private fun fillTasks(container: LinearLayout) {
        container.removeAllViews()
        if (AppCore.tasks.isEmpty()) {
            val card = Glass.card(this)
            card.addView(Glass.label(this, getString(R.string.transfers_empty), 14f, secondary = true))
            container.addView(card)
            return
        }
        if (AppCore.tasks.any { !it.state.isTerminal() }) {
            val stopAllCard = Glass.card(this)
            stopAllCard.addView(Glass.primaryButton(this, getString(R.string.stop_all)) {
                for (t in AppCore.tasks) {
                    if (!t.state.isTerminal()) t.cancelRequested = true
                }
                refreshDynamic()
            })
            container.addView(stopAllCard)
        }
        for (task in ArrayList(AppCore.tasks)) {
            val card = Glass.card(this)
            val dirLabel = if (task.direction == TransferTask.Direction.SEND) getString(R.string.sending_label) else getString(R.string.receiving_label)
            card.addView(Glass.label(this, "$dirLabel ${task.peerName} · ${task.protocol}", 15f, bold = true))
            if (task.currentFile.isNotEmpty()) {
                card.addView(Glass.label(this, task.currentFile, 13f, secondary = true))
            }
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
            bar.max = 100
            bar.progress = task.percent()
            bar.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            card.addView(bar)
            val statusText = stateText(task.state) +
                " · ${Sanitize.formatSize(task.doneBytes)} / ${Sanitize.formatSize(task.totalBytes)}" +
                (task.error?.let { " · $it" } ?: "")
            card.addView(Glass.label(this, statusText, 13f, secondary = true))
            if (!task.state.isTerminal()) {
                card.addView(Glass.capsuleButton(this, getString(R.string.cancel)) {
                    task.cancelRequested = true
                })
            }
            container.addView(card)
        }
    }

    private fun fillHistory(container: LinearLayout) {
        container.removeAllViews()
        val entries = AppCore.history.list()
        if (entries.isEmpty()) {
            val card = Glass.card(this)
            card.addView(Glass.label(this, getString(R.string.history_empty), 14f, secondary = true))
            container.addView(card)
            return
        }
        val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        for (entry in entries.take(60)) {
            val card = Glass.card(this)
            val dir = if (entry.direction == "send") getString(R.string.dir_send) else getString(R.string.dir_receive)
            card.addView(Glass.label(this, entry.fileName, 14f, bold = true))
            card.addView(
                Glass.label(
                    this,
                    "$dir · ${entry.peerName} · ${Sanitize.formatSize(entry.size)} · ${entry.status} · ${entry.protocol}\n${fmt.format(Date(entry.timestamp))}" +
                        (if (entry.savedPath.isNotEmpty()) "\n${entry.savedPath}" else ""),
                    12f, secondary = true
                )
            )
            container.addView(card)
        }
    }

    private fun stateText(state: TransferState): String = when (state) {
        TransferState.QUEUED -> getString(R.string.state_queued)
        TransferState.CONNECTING -> getString(R.string.state_connecting)
        TransferState.WAITING_ACCEPT -> getString(R.string.state_waiting)
        TransferState.TRANSFERRING -> getString(R.string.state_transferring)
        TransferState.VERIFYING -> getString(R.string.state_verifying)
        TransferState.COMPLETED -> getString(R.string.state_completed)
        TransferState.FAILED -> getString(R.string.state_failed)
        TransferState.CANCELLED -> getString(R.string.state_cancelled)
        TransferState.REJECTED -> getString(R.string.state_rejected)
    }

    // ---------------- approval dialog ----------------
    private fun checkApproval() {
        val pending = AppCore.pendingApproval ?: return
        if (shownApproval === pending) return
        shownApproval = pending
        val body = getString(
            R.string.incoming_body, pending.peerName,
            pending.fileDescriptions.joinToString("\n") + "\n(${Sanitize.formatSize(pending.totalBytes)})"
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.incoming_title)
            .setMessage(body)
            .setCancelable(false)
            .setPositiveButton(R.string.accept) { _, _ -> pending.resolve(true) }
            .setNegativeButton(R.string.reject) { _, _ -> pending.resolve(false) }
            .show()
    }

    private fun promptCode(peerName: String, onCode: (String) -> Unit) {
        val input = EditText(this)
        input.inputType = InputType.TYPE_CLASS_NUMBER
        input.hint = getString(R.string.code_for_peer_hint, peerName)
        AlertDialog.Builder(this)
            .setTitle(R.string.code_for_peer_title)
            .setView(input)
            .setPositiveButton(R.string.send_now) { _, _ ->
                val code = input.text.toString().trim()
                if (code.length >= 4) onCode(code) else toast(getString(R.string.need_peer))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ---------------- pickers ----------------
    private fun pickFiles() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        intent.type = "*/*"
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        startActivityForResult(intent, REQ_PICK_FILES)
    }

    private fun pickFolder(requestCode: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        startActivityForResult(intent, requestCode)
    }

    private fun pickApp() {
        Thread({
            val pm = packageManager
            val apps = pm.getInstalledApplications(0)
                .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 || it.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0 }
                .sortedBy { pm.getApplicationLabel(it).toString().lowercase() }
            runOnUiThread {
                val labels = apps.map { pm.getApplicationLabel(it).toString() }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle(R.string.apps_title)
                    .setItems(labels) { _, which ->
                        val app = apps[which]
                        val label = pm.getApplicationLabel(app).toString()
                        val apk = File(app.sourceDir)
                        if (apk.exists()) {
                            AppCore.staged.add(FileSource(apk, Sanitize.fileName(label) + ".apk"))
                            refreshDynamic()
                        }
                    }
                    .show()
            }
        }, "mersal-apps").apply { isDaemon = true; start() }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        when (requestCode) {
            REQ_QR_SCAN -> {
                val text = data.getStringExtra(QrScannerActivity.EXTRA_TEXT) ?: return
                handleQrText(text)
            }
            REQ_PICK_FILES -> {
                val uris = ArrayList<Uri>()
                data.clipData?.let { clip -> for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { uris.add(it) } }
                if (uris.isEmpty()) data.data?.let { uris.add(it) }
                for (uri in uris) {
                    try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Exception) {}
                    AppCore.staged.add(UriSource(this, uri, Sanitize.fileName(AppCore.displayNameFor(uri))))
                }
                refreshDynamic()
            }
            REQ_PICK_FOLDER -> {
                val treeUri = data.data ?: return
                try {
                    contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                } catch (e: Exception) {}
                Thread({
                    val items = TreeWalker.walk(this, treeUri)
                    AppCore.staged.addAll(items)
                    runOnUiThread { refreshDynamic() }
                }, "mersal-walk").apply { isDaemon = true; start() }
            }
            REQ_DEST_FOLDER -> {
                val treeUri = data.data ?: return
                try {
                    contentResolver.takePersistableUriPermission(
                        treeUri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                } catch (e: Exception) {}
                AppCore.safTreeUriString = treeUri.toString()
                folderLabel?.text = folderLabelText()
            }
            REQ_WEB_SHARE -> {
                val uri = data.data ?: return
                Thread({
                    try {
                        val name = Sanitize.fileName(AppCore.displayNameFor(uri))
                        val dest = File(AppCore.webShareDir(), name)
                        contentResolver.openInputStream(uri)?.buffered()?.use { input ->
                            dest.outputStream().buffered().use { input.copyTo(it) }
                        }
                        runOnUiThread { toast(getString(R.string.share_web_done)) }
                    } catch (e: Exception) {
                        runOnUiThread { toast(getString(R.string.error_share_no_app)) }
                    }
                }, "mersal-webshare").apply { isDaemon = true; start() }
            }
        }
    }

    // ---------------- sharesheet out ----------------
    private fun shareOut(item: OutgoingSource) {
        Thread({
            try {
                val (uri, mime) = when (item) {
                    is UriSource -> item.uri to Sanitize.mimeFor(item.relPath)
                    is FileSource -> {
                        val copy = copyToShareOut(item.file)
                        FileProvider.getUriForFile(this, "com.ahmed.mersal.fileprovider", copy) to Sanitize.mimeFor(item.relPath)
                    }
                    else -> {
                        val tmp = File(File(cacheDir, "shareout").apply { mkdirs() }, Sanitize.fileName(item.relPath))
                        item.open().buffered().use { input -> tmp.outputStream().buffered().use { input.copyTo(it) } }
                        FileProvider.getUriForFile(this, "com.ahmed.mersal.fileprovider", tmp) to Sanitize.mimeFor(item.relPath)
                    }
                }
                runOnUiThread {
                    val intent = Intent(Intent.ACTION_SEND)
                    intent.type = mime
                    intent.putExtra(Intent.EXTRA_STREAM, uri)
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    try {
                        startActivity(Intent.createChooser(intent, getString(R.string.share_via_other)))
                    } catch (e: Exception) {
                        toast(getString(R.string.error_share_no_app))
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { toast(getString(R.string.error_share_no_app)) }
            }
        }, "mersal-shareout").apply { isDaemon = true; start() }
    }

    private fun copyToShareOut(src: File): File {
        val dir = File(cacheDir, "shareout").apply { mkdirs() }
        val copy = File(dir, src.name)
        src.inputStream().buffered().use { input -> copy.outputStream().buffered().use { input.copyTo(it) } }
        return copy
    }

    /**
     * Exposes a file on the web page: received files live in Download/Mersal or the
     * user's SAF folder after publishing, so the user picks the file to expose and
     * it is copied into the web share folder.
     */
    private fun shareReceivedToWeb() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        intent.type = "*/*"
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        startActivityForResult(intent, REQ_WEB_SHARE)
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val REQ_PICK_FILES = 1001
        private const val REQ_PICK_FOLDER = 1002
        private const val REQ_DEST_FOLDER = 1003
        private const val REQ_WEB_SHARE = 1004
        private const val REQ_QR_SCAN = 1005
    }
}
