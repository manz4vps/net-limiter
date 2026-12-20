package com.netlimiter.app

import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor

class LimiterVpnService : VpnService() {

    companion object {
        const val ACTION_STOP = "com.netlimiter.app.STOP"

        @Volatile
        var running = false
    }

    private var tun: ParcelFileDescriptor? = null
    private var engine: PacketEngine? = null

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
        val pfd = Builder()
            .setSession("Net Limiter")
            .setMtu(1400)
            .addAddress("10.99.99.2", 32)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("8.8.8.8")
            .addDnsServer("1.1.1.1")
            .setBlocking(true)
            .establish() ?: return
        tun = pfd
        Stats.reset()
        running = true
        engine = PacketEngine(this, pfd).also { it.start() }
    }

    private fun stopVpn() {
        running = false
        engine?.stop()
        engine = null
        try { tun?.close() } catch (e: Exception) { }
        tun = null
        stopSelf()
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
