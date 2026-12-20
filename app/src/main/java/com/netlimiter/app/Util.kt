package com.netlimiter.app

import java.util.concurrent.atomic.AtomicLong

/** Token-bucket sederhana. rate = byte/detik, 0 = tanpa batas. */
class RateLimiter {
    @Volatile
    var rate: Long = 0L
    private var next = 0L

    /** Blok sampai jatah byte tersedia. */
    fun acquire(n: Int) {
        val ns = reserve(n)
        if (ns > 0) {
            try {
                Thread.sleep(ns / 1_000_000L, (ns % 1_000_000L).toInt())
            } catch (e: InterruptedException) {
            }
        }
    }

    private fun reserve(n: Int): Long {
        val r = rate
        if (r <= 0) return 0
        synchronized(this) {
            val now = System.nanoTime()
            if (next < now - BURST) next = now - BURST
            next += n * 1_000_000_000L / r
            return next - now
        }
    }

    /** Dipakai UDP upload: kalau antrean terlalu panjang, paket dibuang. */
    fun tryAcquire(n: Int, maxWaitNs: Long): Boolean {
        val r = rate
        if (r <= 0) return true
        synchronized(this) {
            val now = System.nanoTime()
            if (next < now - BURST) next = now - BURST
            val cost = n * 1_000_000_000L / r
            if (next + cost - now > maxWaitNs) return false
            next += cost
            return true
        }
    }

    companion object {
        private const val BURST = 200_000_000L
    }
}

object Stats {
    val down = AtomicLong(0)
    val up = AtomicLong(0)
    val pkts = AtomicLong(0)
    val tcpTotal = AtomicLong(0)
    val tcpFail = AtomicLong(0)
    val udpTotal = AtomicLong(0)
    val retrans = AtomicLong(0)
    val ooo = AtomicLong(0)
    val connMs = AtomicLong(0)
    val connN = AtomicLong(0)
    val dnsMs = AtomicLong(0)
    val dnsN = AtomicLong(0)
    val active = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile
    var lastError = ""
    @Volatile
    var startTime = 0L
    val dlLimit = RateLimiter()
    val ulLimit = RateLimiter()

    fun reset() {
        down.set(0)
        up.set(0)
        pkts.set(0)
        tcpTotal.set(0)
        tcpFail.set(0)
        udpTotal.set(0)
        retrans.set(0)
        ooo.set(0)
        connMs.set(0)
        connN.set(0)
        dnsMs.set(0)
        dnsN.set(0)
        active.set(0)
        lastError = ""
        startTime = System.currentTimeMillis()
    }
}

object Fmt {
    fun bytes(b: Long): String = when {
        b < 1024 -> "$b B"
        b < 1024L * 1024 -> "%.1f KB".format(b / 1024.0)
        b < 1024L * 1024 * 1024 -> "%.2f MB".format(b / (1024.0 * 1024.0))
        else -> "%.2f GB".format(b / (1024.0 * 1024.0 * 1024.0))
    }
}

/** Pembuat & parser paket IPv4 / TCP / UDP. */
object Pkt {
    fun u16(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

    fun i32(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or
            ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)

    private fun put16(b: ByteArray, o: Int, v: Int) {
        b[o] = (v shr 8).toByte()
        b[o + 1] = v.toByte()
    }

    private fun put32(b: ByteArray, o: Int, v: Int) {
        b[o] = (v ushr 24).toByte()
        b[o + 1] = (v ushr 16).toByte()
        b[o + 2] = (v ushr 8).toByte()
        b[o + 3] = v.toByte()
    }

    private fun csum(b: ByteArray, off: Int, len: Int, init: Long): Int {
        var sum = init
        var i = off
        val end = off + len
        while (i + 1 < end) {
            sum += ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < end) sum += (b[i].toInt() and 0xFF) shl 8
        while ((sum shr 16) != 0L) sum = (sum and 0xFFFF) + (sum shr 16)
        return sum.inv().toInt() and 0xFFFF
    }

    private fun pseudo(src: ByteArray, dst: ByteArray, proto: Int, len: Int): Long =
        (u16(src, 0) + u16(src, 2) + u16(dst, 0) + u16(dst, 2) + proto + len).toLong()

    private fun ipHeader(p: ByteArray, proto: Int, total: Int, src: ByteArray, dst: ByteArray) {
        p[0] = 0x45
        put16(p, 2, total)
        put16(p, 6, 0x4000)
        p[8] = 64
        p[9] = proto.toByte()
        System.arraycopy(src, 0, p, 12, 4)
        System.arraycopy(dst, 0, p, 16, 4)
        put16(p, 10, csum(p, 0, 20, 0L))
    }

    fun tcp(
        src: ByteArray, dst: ByteArray, sp: Int, dp: Int, seq: Int, ack: Int, flags: Int,
        data: ByteArray?, off: Int, len: Int, mss: Boolean
    ): ByteArray {
        val optLen = if (mss) 4 else 0
        val tcpLen = 20 + optLen + len
        val total = 20 + tcpLen
        val p = ByteArray(total)
        ipHeader(p, 6, total, src, dst)
        val o = 20
        put16(p, o, sp)
        put16(p, o + 2, dp)
        put32(p, o + 4, seq)
        put32(p, o + 8, ack)
        p[o + 12] = (((20 + optLen) / 4) shl 4).toByte()
        p[o + 13] = flags.toByte()
        put16(p, o + 14, 65535)
        if (mss) {
            p[o + 20] = 2
            p[o + 21] = 4
            put16(p, o + 22, PacketEngine.MSS)
        }
        if (data != null && len > 0) System.arraycopy(data, off, p, o + 20 + optLen, len)
        put16(p, o + 16, csum(p, o, tcpLen, pseudo(src, dst, 6, tcpLen)))
        return p
    }

    fun udp(
        src: ByteArray, dst: ByteArray, sp: Int, dp: Int, data: ByteArray, off: Int, len: Int
    ): ByteArray {
        val total = 28 + len
        val p = ByteArray(total)
        ipHeader(p, 17, total, src, dst)
        put16(p, 20, sp)
        put16(p, 22, dp)
        put16(p, 24, 8 + len)
        // checksum UDP = 0 (sah untuk IPv4)
        System.arraycopy(data, off, p, 28, len)
        return p
    }
}
