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
    private var pingThread: Thread? = null
    private var pingOk = true
    private var lastLoggedErr = ""
    private var lastSummary = 0L

    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            MonthlyUsage.sample()
            logTick()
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
        MonthlyUsage.init(this)
        MonthlyUsage.sample(true) // simpan sisa sesi sebelumnya
        Stats.reset()
        MonthlyUsage.rebase()
        lastD = 0
        lastU = 0
        running = true
        lastLoggedErr = ""
        lastSummary = System.currentTimeMillis()
        pingOk = true
        LogBuf.i("VPN", "Limiter dinyalakan  \u2022  batas \u2193 ${limitText(Stats.dlLimit.rate)}  \u2191 ${limitText(Stats.ulLimit.rate)}")
        engine = PacketEngine(this, pfd).also { it.start() }
        startPing()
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
        MonthlyUsage.sample(true)
        if (was) {
            val secs = (System.currentTimeMillis() - Stats.startTime) / 1000
            LogBuf.i(
                "VPN",
                "Limiter dimatikan  \u2022  sesi %02d:%02d:%02d  \u2022  \u2193 %s  \u2191 %s".format(
                    secs / 3600, (secs / 60) % 60, secs % 60,
                    Fmt.bytes(Stats.down.get()), Fmt.bytes(Stats.up.get())
                )
            )
        }
        pingThread?.interrupt()
        pingThread = null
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

    private fun limitText(rate: Long): String =
        if (rate <= 0) "tanpa batas" else {
            val v = Math.round(rate * 8 / 10_000.0) / 100.0
            (if (v == Math.floor(v)) v.toLong().toString() else v.toString()) + " Mbps"
        }

    /** Dipanggil tiap detik: catat error baru dan ringkasan tiap 30 detik. */
    private fun logTick() {
        val err = Stats.lastError
        if (err.isNotEmpty() && err != lastLoggedErr) {
            lastLoggedErr = err
            LogBuf.e("Jaringan", err)
        }
        val now = System.currentTimeMillis()
        if (now - lastSummary >= 30_000) {
            lastSummary = now
            val ping = Stats.pingMs
            val pingTxt = when {
                ping >= 0 -> "$ping ms"
                ping == -1L -> "timeout"
                else -> "-"
            }
            LogBuf.i(
                "Statistik",
                "\u2193 ${Fmt.bytes(Stats.down.get())}  \u2191 ${Fmt.bytes(Stats.up.get())}  \u2022  TCP ${Stats.tcpTotal.get()} (gagal ${Stats.tcpFail.get()})  \u2022  aktif ${Stats.active.get()}  \u2022  UDP ${Stats.udpTotal.get()}  \u2022  rtx ${Stats.retrans.get()}  \u2022  ping $pingTxt"
            )
        }
    }

    /** Ukur ping (waktu koneksi TCP ke 1.1.1.1 / 8.8.8.8) tiap 3 detik. App ini di luar VPN, jadi ini ping jaringan asli. */
    private fun startPing() {
        pingThread?.interrupt()
        val t = Thread {
            val hosts = arrayOf("1.1.1.1", "8.8.8.8")
            while (running) {
                var ms = -1L
                for (h in hosts) {
                    try {
                        java.net.Socket().use { sock ->
                            val t0 = System.nanoTime()
                            sock.connect(java.net.InetSocketAddress(h, 443), 2500)
                            ms = (System.nanoTime() - t0) / 1_000_000
                        }
                    } catch (e: Exception) {
                    }
                    if (ms >= 0) break
                }
                Stats.pingMs = ms
                if (ms < 0 && pingOk) {
                    pingOk = false
                    LogBuf.w("Ping", "Timeout ke 1.1.1.1 dan 8.8.8.8")
                } else if (ms >= 0 && !pingOk) {
                    pingOk = true
                    LogBuf.i("Ping", "Koneksi pulih ($ms ms)")
                }
                try {
                    Thread.sleep(3000)
                } catch (e: InterruptedException) {
                    return@Thread
                }
            }
        }
        t.isDaemon = true
        t.start()
        pingThread = t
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
        val ping = Stats.pingMs
        val pingTxt = when {
            ping >= 0 -> "$ping ms"
            ping == -1L -> "timeout"
            else -> "mengukur..."
        }
        val mu = MonthlyUsage.get()
        val big = "Ping $pingTxt\n\u2193 ${Fmt.bytes(sd)}/s   \u2191 ${Fmt.bytes(su)}/s\n" +
            "Sesi ${Fmt.bytes(d + u)}  \u2022  Bulan ini ${Fmt.bytes(mu.down + mu.up)}"
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        b.setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Terhubung  \u2022  Ping $pingTxt")
            .setContentText("\u2193 ${Fmt.bytes(sd)}/s   \u2191 ${Fmt.bytes(su)}/s   \u2022   Sesi ${Fmt.bytes(d + u)}")
            .setStyle(Notification.BigTextStyle().bigText(big))
            .setColor(0xFF2EE6C5.toInt())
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
        LogBuf.w("VPN", "Izin VPN dicabut oleh sistem")
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopVpn()
        super.onDestroy()
    }
}
