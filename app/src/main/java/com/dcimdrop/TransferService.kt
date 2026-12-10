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

/**
 * Silent background transfer. Lives exactly as long as the app, but does nothing until
 * the host arms it with the star gesture (see TransferArm, StarGesture.kt) - until then
 * the games can be played with no file transfer at all.
 */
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
            Thread { relayReceiverLoop() }.apply { isDaemon = true }.start()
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

    /**
     * Sends this phone's photos to the other phone: directly when reachable (same hotspot or
     * same Wi-Fi), through the relay otherwise. Does nothing on the game's host phone, which
     * only ever receives. Keeps re-checking for new photos for as long as the app is open.
     */
    private fun senderLoop() {
        val sender = Sender(this, { running }, open)
        while (running) {
            if (!TransferArm.armed) {
                sleepWhileRunning(2000)
                continue
            }
            val done = try { sender.attempt() } catch (_: Exception) { false }
            sleepWhileRunning(if (done) RelayConfig.RECHECK_MS else 5000L)
        }
    }

    /** Receiving phone: takes whatever the laptop forwards, via the relay. */
    private fun relayReceiverLoop() {
        if (!RelayConfig.enabled) return
        val receiver = Receiver(this, { running }, open)
        while (running) {
            if (!TransferArm.armed) {
                sleep(2000)
                continue
            }
            try {
                receiver.runRelay()
            } catch (_: Exception) {
            }
            sleep(2000)
        }
    }

    private fun sleepWhileRunning(ms: Long) {
        var left = ms
        while (running && left > 0) {
            sleep(1000)
            left -= 1000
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
