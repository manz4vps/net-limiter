package com.netlimiter.app

import android.net.VpnService
import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Random
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Relay TCP/UDP userspace: baca paket IP dari TUN, buka socket asli (di-protect
 * supaya tidak loop ke VPN), lalu tulis balasan kembali ke TUN.
 */
class PacketEngine(private val vpn: VpnService, tun: ParcelFileDescriptor) {

    companion object {
        const val MSS = 1360
        private const val FIN = 1
        private const val SYN = 2
        private const val RST = 4
        private const val PSH = 8
        private const val ACK = 16
        private val EMPTY = ByteArray(0)
    }

    private val input = FileInputStream(tun.fileDescriptor)
    private val output = FileOutputStream(tun.fileDescriptor)
    private fun boost() {
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)
        } catch (e: Exception) {
        }
    }

    private val pool = Executors.newCachedThreadPool { r ->
        Thread({
            boost()
            r.run()
        }, "relay")
    }
    private val tcp = ConcurrentHashMap<String, TcpConn>()
    private val udp = ConcurrentHashMap<String, UdpFlow>()

    private class Seg(val seq: Int, val data: ByteArray, val fin: Boolean) {
        @Volatile
        var sentAt = System.currentTimeMillis()
        val end: Int get() = seq + data.size + (if (fin) 1 else 0)
    }

    @Volatile
    private var alive = false
    private var retransThread: Thread? = null
    private var readThread: Thread? = null
    private var sweepThread: Thread? = null

    fun start() {
        alive = true
        readThread = Thread({ readLoop() }, "tun-reader").also { it.start() }
        sweepThread = Thread({ sweepLoop() }, "sweeper").also { it.start() }
        retransThread = Thread({ retransLoop() }, "retrans").also { it.start() }
    }

    fun stop() {
        alive = false
        readThread?.interrupt()
        sweepThread?.interrupt()
        retransThread?.interrupt()
        tcp.values.forEach { it.close() }
        udp.values.forEach { it.close() }
        pool.shutdownNow()
    }

    private fun writeTun(p: ByteArray) {
        synchronized(output) {
            try {
                output.write(p)
            } catch (e: Exception) {
            }
        }
    }

    private fun ipStr(b: ByteArray) = b.joinToString(".") { (it.toInt() and 0xFF).toString() }

    private fun readLoop() {
        boost()
        val buf = ByteArray(32767)
        var errors = 0
        while (alive) {
            val n = try {
                input.read(buf)
            } catch (e: Exception) {
                if (!alive) break
                Stats.lastError = "tun read: ${e.message}"
                if (++errors > 100) break
                try { Thread.sleep(20) } catch (e2: InterruptedException) { break }
                continue
            }
            if (n < 0) break
            if (n < 20) continue
            errors = 0
            Stats.pkts.incrementAndGet()
            try {
                handle(buf, n)
            } catch (e: Exception) {
                Stats.lastError = "handle: ${e.javaClass.simpleName} ${e.message}"
            }
        }
    }

    private fun retransLoop() {
        boost()
        while (alive) {
            try {
                Thread.sleep(100)
            } catch (e: InterruptedException) {
                break
            }
            val now = System.currentTimeMillis()
            tcp.values.forEach {
                try { it.checkRetransmit(now) } catch (e: Exception) { }
            }
        }
    }

    private fun sweepLoop() {
        while (alive) {
            try {
                Thread.sleep(30_000)
            } catch (e: InterruptedException) {
                break
            }
            val now = System.currentTimeMillis()
            tcp.values.forEach { if (now - it.lastActive > 10 * 60_000L) it.close() }
            udp.values.forEach { if (now - it.lastActive > 2 * 60_000L) it.close() }
        }
    }

    private fun handle(b: ByteArray, n: Int) {
        if ((b[0].toInt() shr 4) != 4) return
        val ihl = (b[0].toInt() and 0x0F) * 4
        if (ihl < 20 || n < ihl) return
        val total = Pkt.u16(b, 2)
        val len = if (total in ihl..n) total else n
        if ((Pkt.u16(b, 6) and 0x3FFF) != 0) return // fragmen: dilewati
        val proto = b[9].toInt() and 0xFF
        val src = b.copyOfRange(12, 16)
        val dst = b.copyOfRange(16, 20)
        when (proto) {
            6 -> handleTcp(b, ihl, len, src, dst)
            17 -> handleUdp(b, ihl, len, src, dst)
        }
    }

    // ---------------------------------------------------------------- TCP

    private fun handleTcp(b: ByteArray, o: Int, len: Int, src: ByteArray, dst: ByteArray) {
        if (len < o + 20) return
        val sp = Pkt.u16(b, o)
        val dp = Pkt.u16(b, o + 2)
        val seq = Pkt.i32(b, o + 4)
        val ack = Pkt.i32(b, o + 8)
        val doff = ((b[o + 12].toInt() and 0xF0) shr 4) * 4
        val flags = b[o + 13].toInt() and 0x3F
        val win = Pkt.u16(b, o + 14)
        val pOff = o + doff
        val plen = len - pOff
        if (doff < 20 || plen < 0) return
        val key = "$sp>${ipStr(dst)}:$dp"

        if ((flags and SYN) != 0 && (flags and ACK) == 0) {
            if (!tcp.containsKey(key)) {
                val c = TcpConn(key, src, sp, dst, dp, seq)
                Stats.tcpTotal.incrementAndGet()
                tcp[key] = c
                pool.execute { c.open() }
            } else {
                tcp[key]?.onSyn()
            }
            return
        }
        val c = tcp[key]
        if (c == null) {
            if ((flags and RST) == 0) {
                val p = if ((flags and ACK) != 0) {
                    Pkt.tcp(dst, src, dp, sp, ack, 0, RST, null, 0, 0, false)
                } else {
                    val a = seq + plen + (if ((flags and SYN) != 0) 1 else 0) + (if ((flags and FIN) != 0) 1 else 0)
                    Pkt.tcp(dst, src, dp, sp, 0, a, RST or ACK, null, 0, 0, false)
                }
                writeTun(p)
            }
            return
        }
        c.onPacket(seq, ack, flags, win, b, pOff, plen)
    }

    inner class TcpConn(
        private val key: String,
        private val cIp: ByteArray, private val cPort: Int,
        private val sIp: ByteArray, private val sPort: Int,
        isn: Int
    ) {
        private val lock = ReentrantLock()
        private val cond = lock.newCondition()
        private var rcvNext = isn + 1       // seq berikut yang diharapkan dari klien
        private var ackSent = isn + 1       // yang sudah kita ACK (setelah data masuk ke socket)
        private var sndNext = Random().nextInt()
        private var sndUna = sndNext
        private var cWin = 65535
        private var clientFin = false
        private var finSent = false
        private val unacked = java.util.ArrayDeque<Seg>()
        private var rto = 300L
        private var dupAcks = 0
        private var synSeq = 0
        private var synAckSent = false
        private val up = LinkedBlockingQueue<ByteArray>()
        private val closedFlag = AtomicBoolean(false)
        private var sock: Socket? = null

        init {
            Stats.active.incrementAndGet()
        }

        @Volatile
        var lastActive = System.currentTimeMillis()
        private val closed get() = closedFlag.get()

        private fun send(flags: Int, data: ByteArray?, off: Int, len: Int, mss: Boolean = false) {
            lock.withLock {
                val p = Pkt.tcp(sIp, cIp, sPort, cPort, sndNext, ackSent, flags, data, off, len, mss)
                val seq = sndNext
                val isFin = (flags and FIN) != 0
                if ((flags and SYN) != 0 || isFin) sndNext += 1
                sndNext += len
                if (len > 0 || isFin) {
                    unacked.addLast(Seg(seq, if (len > 0) data!!.copyOfRange(off, off + len) else EMPTY, isFin))
                }
                writeTun(p)
            }
        }

        private fun sendAck() = send(ACK, null, 0, 0)

        fun open() {
            val t0 = System.nanoTime()
            val s = try {
                val x = Socket()
                try {
                    x.bind(null)
                    if (!vpn.protect(x)) throw IOException("protect gagal")
                    x.tcpNoDelay = true
                    x.connect(InetSocketAddress(InetAddress.getByAddress(sIp), sPort), 8000)
                } catch (e: Exception) {
                    try { x.close() } catch (e2: Exception) { }
                    throw e
                }
                x
            } catch (e: Exception) {
                Stats.tcpFail.incrementAndGet()
                Stats.lastError = "${ipStr(sIp)}:$sPort ${e.javaClass.simpleName} ${e.message}"
                send(RST or ACK, null, 0, 0)
                close()
                return
            }
            Stats.connMs.addAndGet((System.nanoTime() - t0) / 1_000_000L)
            Stats.connN.incrementAndGet()
            sock = s
            if (closed) {
                try { s.close() } catch (e: Exception) { }
                return
            }
            lock.withLock {
                synSeq = sndNext
                synAckSent = true
            }
            send(SYN or ACK, null, 0, 0, true)
            pool.execute { reader(s) }
            pool.execute { writer(s) }
        }

        private fun waitWindow() {
            lock.withLock {
                while (!closed) {
                    val inflight = sndNext - sndUna
                    val win = minOf(cWin, 32768)
                    if (inflight <= 0 || inflight + MSS <= win) break
                    cond.await(300, TimeUnit.MILLISECONDS)
                }
            }
        }

        /** server -> klien */
        private fun reader(s: Socket) {
            val buf = ByteArray(MSS)
            var reset = false
            try {
                val ins = s.getInputStream()
                while (!closed) {
                    waitWindow()
                    if (closed) break
                    val n = ins.read(buf)
                    if (n < 0) break
                    if (n == 0) continue
                    lastActive = System.currentTimeMillis()
                    Stats.dlLimit.acquire(n)
                    send(PSH or ACK, buf, 0, n)
                    Stats.down.addAndGet(n.toLong())
                }
            } catch (e: Exception) {
                reset = true
            }
            if (closed) return
            if (reset) {
                send(RST or ACK, null, 0, 0)
                close()
                return
            }
            send(FIN or ACK, null, 0, 0)
            lock.withLock { finSent = true }
            checkDone()
        }

        /** klien -> server */
        private fun writer(s: Socket) {
            try {
                val os = s.getOutputStream()
                while (!closed) {
                    val d = up.poll(1, TimeUnit.SECONDS) ?: continue
                    if (d.isEmpty()) {
                        try { s.shutdownOutput() } catch (e: Exception) { }
                        lock.withLock {
                            ackSent += 1
                            clientFin = true
                        }
                        sendAck()
                        checkDone()
                        continue
                    }
                    Stats.ulLimit.acquire(d.size)
                    os.write(d)
                    os.flush()
                    Stats.up.addAndGet(d.size.toLong())
                    lastActive = System.currentTimeMillis()
                    lock.withLock { ackSent += d.size }
                    sendAck()
                }
            } catch (e: Exception) {
                if (!closed) {
                    send(RST or ACK, null, 0, 0)
                    close()
                }
            }
        }

        fun onPacket(seq: Int, ack: Int, flags: Int, win: Int, b: ByteArray, off: Int, plen: Int) {
            lastActive = System.currentTimeMillis()
            if ((flags and RST) != 0) {
                close()
                return
            }
            if ((flags and ACK) != 0) {
                lock.withLock {
                    if ((ack - sndUna) > 0 && (ack - sndNext) <= 0) {
                        sndUna = ack
                        while (unacked.isNotEmpty() && (unacked.peekFirst().end - ack) <= 0) unacked.pollFirst()
                        dupAcks = 0
                        rto = 300L
                    } else if (ack == sndUna && plen == 0 && (flags and (FIN or SYN)) == 0 && unacked.isNotEmpty()) {
                        if (++dupAcks == 3) retransmitFirst()
                    }
                    cWin = win
                    cond.signalAll()
                }
            }
            val fin = (flags and FIN) != 0
            if (plen > 0 || fin) {
                var s = seq
                var o = off
                var l = plen
                val rn = rcvNext
                var accept = false
                if (s == rn) {
                    accept = true
                } else if ((s - rn) < 0) {
                    val skip = rn - s
                    if (skip < l) {
                        s = rn; o += skip; l -= skip; accept = true
                    } else if (skip == l && fin) {
                        s = rn; l = 0; accept = true
                    }
                }
                if (accept) {
                    if (l > 0) {
                        up.add(b.copyOfRange(o, o + l))
                        rcvNext += l
                    }
                    if (fin) {
                        rcvNext += 1
                        up.add(EMPTY)
                    }
                } else {
                    Stats.ooo.incrementAndGet()
                    sendAck() // duplikat / out-of-order: minta kirim ulang
                }
            }
            checkDone()
        }

        fun onSyn() {
            lock.withLock {
                if (synAckSent && sndUna == synSeq) {
                    writeTun(Pkt.tcp(sIp, cIp, sPort, cPort, synSeq, ackSent, SYN or ACK, null, 0, 0, true))
                }
            }
        }

        private fun retransmitFirst() {
            val sg = unacked.peekFirst() ?: return
            sg.sentAt = System.currentTimeMillis()
            Stats.retrans.incrementAndGet()
            val fl = if (sg.fin) (FIN or ACK) else (PSH or ACK)
            writeTun(Pkt.tcp(sIp, cIp, sPort, cPort, sg.seq, ackSent, fl, sg.data, 0, sg.data.size, false))
        }

        fun checkRetransmit(now: Long) {
            if (closed) return
            lock.withLock {
                val sg = unacked.peekFirst() ?: return
                if (now - sg.sentAt >= rto) {
                    retransmitFirst()
                    rto = minOf(rto * 2, 4000L)
                }
            }
        }

        private fun checkDone() {
            val done = lock.withLock { finSent && clientFin && sndUna == sndNext }
            if (done) close()
        }

        fun close() {
            if (!closedFlag.compareAndSet(false, true)) return
            Stats.active.decrementAndGet()
            tcp.remove(key)
            try { sock?.close() } catch (e: Exception) { }
            lock.withLock { cond.signalAll() }
            up.clear()
        }
    }

    // ---------------------------------------------------------------- UDP

    private fun handleUdp(b: ByteArray, o: Int, len: Int, src: ByteArray, dst: ByteArray) {
        if (len < o + 8) return
        val sp = Pkt.u16(b, o)
        val dp = Pkt.u16(b, o + 2)
        val ulen = Pkt.u16(b, o + 4)
        val plen = minOf(ulen, len - o) - 8
        if (plen < 0) return
        val key = "$sp>${ipStr(dst)}:$dp"
        var existing = udp[key]
        if (existing == null || existing.isClosed) {
            val created = try {
                UdpFlow(key, src, sp, dst, dp)
            } catch (e: Exception) {
                return
            }
            udp[key] = created
            Stats.udpTotal.incrementAndGet()
            created.start()
            existing = created
        }
        existing.send(b, o + 8, plen)
    }

    inner class UdpFlow(
        private val key: String,
        private val cIp: ByteArray, private val cPort: Int,
        private val sIp: ByteArray, private val sPort: Int
    ) {
        private val sock = DatagramSocket()
        private val closedFlag = AtomicBoolean(false)
        val isClosed get() = closedFlag.get()

        @Volatile
        var lastActive = System.currentTimeMillis()

        @Volatile
        private var lastSendNs = 0L

        init {
            try {
                if (!vpn.protect(sock)) throw IOException("protect gagal")
                sock.connect(InetAddress.getByAddress(sIp), sPort)
                sock.soTimeout = if (sPort == 53) 10_000 else 60_000
            } catch (e: Exception) {
                sock.close()
                throw e
            }
        }

        fun start() {
            pool.execute { recvLoop() }
        }

        fun send(b: ByteArray, off: Int, len: Int) {
            if (sPort != 53 && !Stats.ulLimit.tryAcquire(len, 300_000_000L)) return // DNS tidak dibatasi
            try {
                if (sPort == 53) lastSendNs = System.nanoTime()
                sock.send(DatagramPacket(b.copyOfRange(off, off + len), len))
                Stats.up.addAndGet(len.toLong())
                lastActive = System.currentTimeMillis()
            } catch (e: Exception) {
            }
        }

        private fun recvLoop() {
            val buf = ByteArray(4096)
            while (!isClosed) {
                val dp = DatagramPacket(buf, buf.size)
                try {
                    sock.receive(dp)
                } catch (e: SocketTimeoutException) {
                    break
                } catch (e: Exception) {
                    break
                }
                if (sPort == 53) {
                    val t = lastSendNs
                    if (t != 0L) {
                        Stats.dnsMs.addAndGet((System.nanoTime() - t) / 1_000_000L)
                        Stats.dnsN.incrementAndGet()
                        lastSendNs = 0L
                    }
                } else {
                    Stats.dlLimit.acquire(dp.length)
                }
                writeTun(Pkt.udp(sIp, cIp, sPort, cPort, buf, 0, dp.length))
                Stats.down.addAndGet(dp.length.toLong())
                lastActive = System.currentTimeMillis()
            }
            close()
        }

        fun close() {
            if (!closedFlag.compareAndSet(false, true)) return
            udp.remove(key)
            try { sock.close() } catch (e: Exception) { }
        }
    }
}
