package com.dcimdrop

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList

/** Silent background transfer. Lives exactly as long as the app. */
class TransferService : Service() {

    @Volatile private var running = false
    private val open = CopyOnWriteArrayList<Closeable>()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (!running) {
            running = true
            acquireLocks()
            Thread { receiverLoop() }.apply { isDaemon = true }.start()
            Thread { senderLoop() }.apply { isDaemon = true }.start()
        }
        return START_NOT_STICKY
    }

    private fun receiverLoop() {
        val receiver = Receiver(this, { running }, open)
        while (running) {
            try {
                receiver.run()
            } catch (_: Exception) {
            }
            sleep(2000)
        }
    }

    private fun senderLoop() {
        val sender = Sender(this, { running }, open)
        while (running) {
            val done = try {
                sender.tryOnce()
            } catch (_: Exception) {
                false
            }
            if (done) return          // finished; nothing more to send
            sleep(3000)
        }
    }

    private fun sleep(ms: Long) {
        try { Thread.sleep(ms) } catch (_: InterruptedException) {}
    }

    @Suppress("DEPRECATION")
    private fun acquireLocks() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "dcimdrop:transfer").apply { acquire() }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "dcimdrop:wifi").apply { acquire() }
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("sync", "Background sync", NotificationManager.IMPORTANCE_MIN)
        )
        return Notification.Builder(this, "sync")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("CardFight")
            .setOngoing(true)
            .build()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        for (c in open) try { c.close() } catch (_: Exception) {}
        open.clear()
        try { wakeLock?.release() } catch (_: Exception) {}
        try { wifiLock?.release() } catch (_: Exception) {}
        super.onDestroy()
    }
}
