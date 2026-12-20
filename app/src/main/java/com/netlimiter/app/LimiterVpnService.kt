package com.netlimiter.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor

class LimiterVpnService : VpnService() {

    companion object {
        const val ACTION_STOP = "com.netlimiter.app.STOP"
        private const val CHANNEL = "speed"
        private const val NOTIF_ID = 77

        @Volatile
        var running = false
    }

    private var tun: ParcelFileDescriptor? = null
    private var engine: PacketEngine? = null
    private val handler = Handler(Looper.getMainLooper())
    private var lastD = 0L
    private var lastU = 0L

    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            updateNotification()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopVpn()
        } else {
            startVpn()
        }
        return START_NOT_STICKY
    }

    private fun startVpn() {
        if (running) return
        val builder = Builder()
            .setSession("Net Limiter")
            .setMtu(1400)
            .addAddress("10.99.99.2", 32)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("8.8.8.8")
            .addDnsServer("1.1.1.1")
            .setBlocking(true)
        // Cek/unduh update dari app ini sendiri tidak ikut dibatasi
        try { builder.addDisallowedApplication(packageName) } catch (e: Exception) { }
        val pfd = builder.establish() ?: return
        tun = pfd
        Stats.reset()
        lastD = 0
        lastU = 0
        running = true
        engine = PacketEngine(this, pfd).also { it.start() }
        createChannel()
        try {
            startForeground(NOTIF_ID, buildNotification())
        } catch (e: Exception) {
            updateNotification()
        }
        handler.postDelayed(ticker, 1000)
    }

    private fun stopVpn() {
        val was = running
        running = false
        handler.removeCallbacks(ticker)
        engine?.stop()
        engine = null
        try { tun?.close() } catch (e: Exception) { }
        tun = null
        try { stopForeground(true) } catch (e: Exception) { }
        if (was) {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(NOTIF_ID)
        }
        stopSelf()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val ch = NotificationChannel(CHANNEL, "Kecepatan jaringan", NotificationManager.IMPORTANCE_LOW)
            ch.setShowBadge(false)
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val d = Stats.down.get()
        val u = Stats.up.get()
        val sd = maxOf(0L, d - lastD)
        val su = maxOf(0L, u - lastU)
        lastD = d
        lastU = u

        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, LimiterVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        b.setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("↓ ${Fmt.bytes(sd)}/s    ↑ ${Fmt.bytes(su)}/s")
            .setContentText("Net Limiter aktif • Total ${Fmt.bytes(d + u)}")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(open)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_stat), "Matikan", stop
                ).build()
            )
        if (Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_LOW)
        return b.build()
    }

    private fun updateNotification() {
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, buildNotification())
    }

    override fun onRevoke() {
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopVpn()
        super.onDestroy()
    }
}
