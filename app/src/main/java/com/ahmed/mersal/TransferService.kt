package com.ahmed.mersal

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.ahmed.mersal.core.Sanitize
import com.ahmed.mersal.ui.MainActivity

/**
 * Foreground service that owns the receive engines and keeps active transfers
 * alive with the screen off. Its notification mirrors live transfer progress.
 */
class TransferService : Service() {

    @Volatile private var updaterRunning = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        AppCore.init(this)
        createChannel()
        // API 34+ (targetSdk 35): startForeground MUST carry the service type
        // declared in the manifest, or the process dies with
        // MissingForegroundServiceTypeException at launch (v1.0.0 crash).
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, buildNotification())
        }
        if (AppCore.receivingEnabled) AppCore.startEngines()
        startUpdater()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // Explicit user STOP (notification action): full stop — receiving off
            // (so the next app launch does not restart the service), engines down,
            // foreground notification REMOVED, service ends.
            AppCore.receivingEnabled = false
            updaterRunning = false
            AppCore.stopEngines()
            removeForegroundNotification()
            stopSelf()
            return START_NOT_STICKY
        }
        if (AppCore.receivingEnabled && !AppCore.enginesRunning) AppCore.startEngines()
        return START_STICKY
    }

    override fun onDestroy() {
        updaterRunning = false
        // However the service dies (stopService from the UI toggle, system, …),
        // its foreground notification must not linger after it.
        removeForegroundNotification()
        AppCore.stopEngines()
        super.onDestroy()
    }

    private fun removeForegroundNotification() {
        try {
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE)
            else @Suppress("DEPRECATION") stopForeground(true)
        } catch (e: Exception) {}
    }

    private fun startUpdater() {
        if (updaterRunning) return
        updaterRunning = true
        Thread({
            val nm = getSystemService(NotificationManager::class.java)
            while (updaterRunning) {
                try {
                    nm?.notify(NOTIF_ID, buildNotification())
                } catch (e: Exception) {}
                try { Thread.sleep(1000) } catch (e: InterruptedException) { break }
            }
        }, "mersal-notif").apply { isDaemon = true; start() }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val active = AppCore.activeTasks()
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID)
        else @Suppress("DEPRECATION") Notification.Builder(this)
        builder.setSmallIcon(R.drawable.ic_stat_mersal)
            .setContentIntent(openIntent)
            .setOngoing(true)
        if (active.isEmpty()) {
            builder.setContentTitle(getString(R.string.app_name))
                .setContentText(
                    if (AppCore.enginesRunning) getString(R.string.notif_receiving, AppCore.receiveCode)
                    else getString(R.string.notif_idle)
                )
        } else {
            val t = active.first()
            builder.setContentTitle(getString(if (t.direction.name == "SEND") R.string.notif_sending else R.string.notif_receiving_file, t.peerName))
                .setContentText("${t.currentFile} · ${t.percent()}% · ${Sanitize.formatSize(t.doneBytes)} / ${Sanitize.formatSize(t.totalBytes)}")
                .setProgress(100, t.percent(), false)
        }
        // STOP action — always present (idle or mid-transfer): one tap fully
        // stops receiving + the service and removes this notification.
        val stopPending = PendingIntent.getService(
            this, 1, Intent(this, TransferService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIcon = android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_stat_mersal)
        builder.addAction(Notification.Action.Builder(stopIcon, getString(R.string.notif_stop), stopPending).build())
        return builder.build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(CHANNEL_ID, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW)
            nm?.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_ID = "mersal_transfers"
        const val NOTIF_ID = 53315
        const val ACTION_STOP = "com.ahmed.mersal.action.STOP"
    }
}
