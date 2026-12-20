package com.netlimiter.app

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val bg = Color.parseColor("#0B1520")
    private val card = Color.parseColor("#102A33")
    private val accent = Color.parseColor("#2EE6C5")
    private val purple = Color.parseColor("#B07CFF")
    private val gray = Color.parseColor("#8FA3AD")
    private val red = Color.parseColor("#E5484D")

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences
    private lateinit var tvState: TextView
    private lateinit var tvSession: TextView
    private lateinit var tvData: TextView
    private lateinit var tvDown: TextView
    private lateinit var tvUp: TextView
    private lateinit var tvSpeed: TextView
    private lateinit var tvDiag: TextView
    private lateinit var etDown: EditText
    private lateinit var etUp: EditText
    private lateinit var btn: TextView
    private var lastDown = 0L
    private var lastUp = 0L

    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        prefs = getSharedPreferences("cfg", MODE_PRIVATE)
        setContentView(buildUi())
        etDown.setText(prefs.getString("dl_mbps", "0"))
        etUp.setText(prefs.getString("ul_mbps", "0"))
        applyLimits(false)
        Updater.check(this, false)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }

    override fun onResume() {
        super.onResume()
        handler.post(tick)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(tick)
    }

    // ------------------------------------------------------------ logic

    private fun parseMbps(t: String): Double =
        (t.trim().replace(',', '.').toDoubleOrNull() ?: 0.0).coerceAtLeast(0.0)

    private fun fmtMbps(v: Double): String =
        if (v == Math.floor(v)) v.toLong().toString() else v.toString()

    private fun applyLimits(toast: Boolean) {
        val d = parseMbps(etDown.text.toString())
        val u = parseMbps(etUp.text.toString())
        // 1 Mbps = 1.000.000 bit/s = 125.000 byte/s (sama seperti Speedtest)
        Stats.dlLimit.rate = (d * 125_000.0).toLong()
        Stats.ulLimit.rate = (u * 125_000.0).toLong()
        prefs.edit().putString("dl_mbps", fmtMbps(d)).putString("ul_mbps", fmtMbps(u)).apply()
        if (toast) Toast.makeText(this, "Batas diterapkan", Toast.LENGTH_SHORT).show()
    }

    private fun toggle() {
        if (LimiterVpnService.running) {
            startService(Intent(this, LimiterVpnService::class.java).setAction(LimiterVpnService.ACTION_STOP))
            handler.postDelayed({ refresh() }, 400)
        } else {
            applyLimits(false)
            val i = VpnService.prepare(this)
            if (i != null) startActivityForResult(i, 1) else startVpn()
        }
    }

    private fun startVpn() {
        startService(Intent(this, LimiterVpnService::class.java))
        handler.postDelayed({ refresh() }, 400)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK) startVpn()
    }

    private fun fmt(b: Long): String = when {
        b < 1024 -> "$b B"
        b < 1024L * 1024 -> "%.1f KB".format(b / 1024.0)
        b < 1024L * 1024 * 1024 -> "%.2f MB".format(b / (1024.0 * 1024.0))
        else -> "%.2f GB".format(b / (1024.0 * 1024.0 * 1024.0))
    }

    private fun refresh() {
        val on = LimiterVpnService.running
        val d = Stats.down.get()
        val u = Stats.up.get()
        tvState.text = if (on) "TERHUBUNG" else "MATI"
        tvState.setTextColor(if (on) accent else gray)
        val secs = if (on) (System.currentTimeMillis() - Stats.startTime) / 1000 else 0
        tvSession.text = "%02d:%02d:%02d".format(secs / 3600, (secs / 60) % 60, secs % 60)
        tvData.text = fmt(d + u)
        tvDown.text = fmt(d)
        tvUp.text = fmt(u)
        tvSpeed.text = if (on) "↓ ${fmt(maxOf(0, d - lastDown))}/s     ↑ ${fmt(maxOf(0, u - lastUp))}/s"
        else "Limiter mati"
        lastDown = d
        lastUp = u
        tvDiag.text = if (on)
            "paket ${Stats.pkts.get()} • TCP ${Stats.tcpTotal.get()} (gagal ${Stats.tcpFail.get()}) • aktif ${Stats.active.get()} • UDP ${Stats.udpTotal.get()}\nrtx ${Stats.retrans.get()} • ooo ${Stats.ooo.get()}" +
                "\nkonek ${if (Stats.connN.get() > 0) Stats.connMs.get() / Stats.connN.get() else 0} ms" +
                " • dns ${if (Stats.dnsN.get() > 0) Stats.dnsMs.get() / Stats.dnsN.get() else 0} ms" +
                (if (Stats.lastError.isNotEmpty()) "\n${Stats.lastError}" else "")
        else ""
        btn.text = if (on) "MATIKAN LIMITER" else "NYALAKAN LIMITER"
        btn.background = round(if (on) red else accent, 36)
        btn.setTextColor(if (on) Color.WHITE else Color.parseColor("#04130F"))
    }

    // ------------------------------------------------------------ UI

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun round(color: Int, r: Int, stroke: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(r).toFloat()
        if (stroke != 0) setStroke(dp(1), stroke)
    }

    private fun tv(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun lp(w: Int, h: Int, weight: Float = 0f, top: Int = 0) =
        LinearLayout.LayoutParams(w, h, weight).apply { topMargin = dp(top) }

    private fun cardBox(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = round(card, 20, Color.parseColor("#1D4A52"))
        setPadding(dp(18), dp(16), dp(18), dp(16))
    }

    private fun stat(label: String, value: TextView, color: Int): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(tv(label, 11f, gray))
            value.textSize = 20f
            value.typeface = Typeface.DEFAULT_BOLD
            value.setTextColor(color)
            addView(value, lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0f, 4))
        }

    private fun input(hint: String): EditText = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        setTextColor(Color.WHITE)
        setHintTextColor(gray)
        this.hint = hint
        background = round(Color.parseColor("#0B1F27"), 12, Color.parseColor("#1D4A52"))
        setPadding(dp(14), dp(10), dp(14), dp(10))
        setSingleLine()
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(28))
        }
        val m = ViewGroup.LayoutParams.MATCH_PARENT
        val w = ViewGroup.LayoutParams.WRAP_CONTENT

        root.addView(tv("NET LIMITER", 28f, Color.WHITE, true).apply { gravity = Gravity.CENTER }, lp(m, w))
        root.addView(tv("Kontrol bandwidth lokal • semua aplikasi • TCP + UDP", 12f, gray).apply {
            gravity = Gravity.CENTER
        }, lp(m, w, 0f, 4))

        // kartu status
        val status = cardBox()
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        head.addView(tv("STATUS LIMITER", 15f, Color.WHITE, true), lp(0, w, 1f))
        tvState = tv("MATI", 12f, gray, true)
        head.addView(tvState, lp(w, w))
        status.addView(head, lp(m, w))

        tvSession = TextView(this)
        tvData = TextView(this)
        tvDown = TextView(this)
        tvUp = TextView(this)
        tvSpeed = tv("", 13f, accent)

        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(stat("WAKTU SESI", tvSession, Color.WHITE), lp(0, w, 1f))
        row1.addView(stat("DATA TERPAKAI", tvData, accent), lp(0, w, 1f))
        status.addView(row1, lp(m, w, 0f, 18))

        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row2.addView(stat("DOWNLOAD", tvDown, accent), lp(0, w, 1f))
        row2.addView(stat("UPLOAD", tvUp, purple), lp(0, w, 1f))
        status.addView(row2, lp(m, w, 0f, 14))
        status.addView(tvSpeed, lp(m, w, 0f, 14))
        root.addView(status, lp(m, w, 0f, 22))

        // kartu batas
        val lim = cardBox()
        lim.addView(tv("BATAS KECEPATAN (Mbps)", 13f, Color.WHITE, true), lp(m, w))
        lim.addView(tv("Isi 0 = tanpa batas. Berlaku untuk semua aplikasi.", 11f, gray), lp(m, w, 0f, 2))
        etDown = input("Download, contoh 5")
        etUp = input("Upload, contoh 2")
        lim.addView(tv("Download", 11f, gray), lp(m, w, 0f, 12))
        lim.addView(etDown, lp(m, w, 0f, 4))
        lim.addView(tv("Upload", 11f, gray), lp(m, w, 0f, 10))
        lim.addView(etUp, lp(m, w, 0f, 4))
        val apply = tv("TERAPKAN", 14f, accent, true).apply {
            gravity = Gravity.CENTER
            background = round(Color.TRANSPARENT, 14, accent)
            setPadding(0, dp(12), 0, dp(12))
            setOnClickListener { applyLimits(true) }
        }
        lim.addView(apply, lp(m, w, 0f, 14))
        root.addView(lim, lp(m, w, 0f, 16))

        // tombol utama
        btn = tv("", 16f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setOnClickListener { toggle() }
        }
        root.addView(btn, lp(m, dp(72), 0f, 22))

        root.addView(tv(
            "Pakai VPN lokal di perangkat ini. Data tidak dikirim ke server mana pun.",
            11f, gray
        ).apply { gravity = Gravity.CENTER }, lp(m, w, 0f, 14))

        tvDiag = tv("", 10f, gray).apply { gravity = Gravity.CENTER }
        root.addView(tvDiag, lp(m, w, 0f, 10))

        root.addView(tv("Versi ${BuildConfig.VERSION_NAME}  •  Cek update", 12f, accent).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(10))
            setOnClickListener { Updater.check(this@MainActivity, true) }
        }, lp(m, w, 0f, 8))

        return ScrollView(this).apply {
            setBackgroundColor(bg)
            isFillViewport = true
            addView(root)
        }
    }
}
