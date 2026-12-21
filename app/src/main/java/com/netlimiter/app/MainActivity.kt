package com.netlimiter.app

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private class TabItem(val root: LinearLayout, val icon: ImageView, val label: TextView)

    // ---- palet
    private val bg = Color.parseColor("#0A1118")
    private val card = Color.parseColor("#111C26")
    private val stroke = Color.parseColor("#1D2C39")
    private val field = Color.parseColor("#0C151D")
    private val accent = Color.parseColor("#2EE6C5")
    private val accentSoft = Color.argb(46, 46, 230, 197)
    private val purple = Color.parseColor("#B07CFF")
    private val amber = Color.parseColor("#FFB547")
    private val red = Color.parseColor("#FF5A5F")
    private val txt = Color.parseColor("#EAF1F6")
    private val gray = Color.parseColor("#8394A3")
    private val tagColor = Color.parseColor("#7FB2FF")

    private val M = ViewGroup.LayoutParams.MATCH_PARENT
    private val W = ViewGroup.LayoutParams.WRAP_CONTENT

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences

    // header + tab
    private lateinit var dotBg: GradientDrawable
    private lateinit var tvPill: TextView
    private lateinit var tabVpn: TabItem
    private lateinit var tabLog: TabItem
    private lateinit var pageVpn: ScrollView
    private lateinit var pageLog: LinearLayout

    // kartu utama
    private lateinit var toggle: SwipeToggle
    private lateinit var tvStatusBig: TextView
    private lateinit var tvStatusSub: TextView
    private lateinit var tvPing: TextView
    private lateinit var tvSession: TextView
    private lateinit var tvData: TextView

    // kecepatan
    private lateinit var tvDlSpeed: TextView
    private lateinit var tvUlSpeed: TextView
    private lateinit var tvDlTotal: TextView
    private lateinit var tvUlTotal: TextView

    // bulanan
    private lateinit var tvMonthName: TextView
    private lateinit var tvMonthTotal: TextView
    private lateinit var tvMonthDown: TextView
    private lateinit var tvMonthUp: TextView
    private lateinit var tvMonthPrev: TextView
    private lateinit var barDown: View
    private lateinit var barUp: View

    // batas
    private lateinit var etDown: EditText
    private lateinit var etUp: EditText

    // update
    private lateinit var updCard: LinearLayout
    private lateinit var tvUpdStatus: TextView
    private lateinit var tvUpdNotes: TextView
    private lateinit var updBar: ProgressBar
    private lateinit var btnUpd: TextView

    // log
    private lateinit var logScroll: ScrollView
    private lateinit var tvLog: TextView
    private lateinit var tvLogCount: TextView

    private var tab = 0
    private var lastDown = 0L
    private var lastUp = 0L
    private var userToggleAt = 0L
    private var logShown = -1
    private var shownUpdState = -1
    private var lastWd = -1f
    private var lastWu = -1f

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
        MonthlyUsage.init(this)
        setContentView(buildUi())
        etDown.setText(prefs.getString("dl_mbps", "0"))
        etUp.setText(prefs.getString("ul_mbps", "0"))
        applyLimits(false)
        selectTab(0)
        LogBuf.i("App", "Net Limiter ${BuildConfig.VERSION_NAME} dibuka")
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

    // ------------------------------------------------------------ logika

    private fun parseMbps(t: String): Double =
        (t.trim().replace(',', '.').toDoubleOrNull() ?: 0.0).coerceAtLeast(0.0)

    private fun fmtMbps(v: Double): String =
        if (v == Math.floor(v)) v.toLong().toString() else v.toString()

    private fun limitTxt(rate: Long): String =
        if (rate <= 0) "Tanpa batas" else fmtMbps(Math.round(rate * 8 / 10_000.0) / 100.0) + " Mbps"

    private fun applyLimits(notify: Boolean) {
        val d = parseMbps(etDown.text.toString())
        val u = parseMbps(etUp.text.toString())
        // 1 Mbps = 1.000.000 bit/s = 125.000 byte/s (sama seperti Speedtest)
        Stats.dlLimit.rate = (d * 125_000.0).toLong()
        Stats.ulLimit.rate = (u * 125_000.0).toLong()
        prefs.edit().putString("dl_mbps", fmtMbps(d)).putString("ul_mbps", fmtMbps(u)).apply()
        if (notify) {
            etDown.setText(fmtMbps(d))
            etUp.setText(fmtMbps(u))
            hideKeyboard()
            Toast.makeText(this, "Batas diterapkan", Toast.LENGTH_SHORT).show()
            LogBuf.i("Batas", "Diterapkan: \u2193 ${limitTxt(Stats.dlLimit.rate)}   \u2191 ${limitTxt(Stats.ulLimit.rate)}")
        }
    }

    private fun hideKeyboard() {
        currentFocus?.let {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .hideSoftInputFromWindow(it.windowToken, 0)
            it.clearFocus()
        }
    }

    private fun onUserToggle(on: Boolean) {
        userToggleAt = System.currentTimeMillis()
        if (on) {
            applyLimits(false)
            val i = VpnService.prepare(this)
            if (i != null) startActivityForResult(i, 1) else startVpn()
        } else {
            startService(Intent(this, LimiterVpnService::class.java).setAction(LimiterVpnService.ACTION_STOP))
        }
        handler.postDelayed({ refresh() }, 500)
    }

    private fun startVpn() {
        userToggleAt = System.currentTimeMillis()
        startService(Intent(this, LimiterVpnService::class.java))
        handler.postDelayed({ refresh() }, 500)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1) {
            if (resultCode == RESULT_OK) {
                startVpn()
            } else {
                LogBuf.w("VPN", "Izin VPN ditolak")
                userToggleAt = 0
                toggle.setChecked(false)
            }
        }
    }

    private fun monthLabel(key: String): String {
        val names = arrayOf(
            "Januari", "Februari", "Maret", "April", "Mei", "Juni", "Juli",
            "Agustus", "September", "Oktober", "November", "Desember"
        )
        val parts = key.split("-")
        val m = parts.getOrNull(1)?.toIntOrNull() ?: return key
        return "${names.getOrElse(m - 1) { key }} ${parts[0]}"
    }

    private fun refresh() {
        refreshVpn()
        refreshUpdate()
        if (tab == 1) refreshLog(false)
    }

    private fun refreshVpn() {
        val on = LimiterVpnService.running
        if (!toggle.isDragging() && System.currentTimeMillis() - userToggleAt > 2500) toggle.setChecked(on)

        val d = Stats.down.get()
        val u = Stats.up.get()
        val sd = if (on) maxOf(0L, d - lastDown) else 0L
        val su = if (on) maxOf(0L, u - lastUp) else 0L
        lastDown = d
        lastUp = u

        val c = if (on) accent else gray
        dotBg.setColor(c)
        tvPill.text = if (on) "AKTIF" else "NONAKTIF"
        tvPill.setTextColor(c)
        tvStatusBig.text = if (on) "Terhubung" else "Tidak aktif"
        tvStatusBig.setTextColor(c)
        tvStatusSub.text = if (on)
            "Batas  \u2193 ${limitTxt(Stats.dlLimit.rate)}   \u2191 ${limitTxt(Stats.ulLimit.rate)}"
        else "Geser ke kanan untuk menyalakan limiter"

        val pg = Stats.pingMs
        when {
            !on -> { tvPing.text = "\u2014"; tvPing.setTextColor(gray) }
            pg >= 0 -> {
                tvPing.text = "$pg ms"
                tvPing.setTextColor(if (pg < 80) accent else if (pg < 200) amber else red)
            }
            pg == -1L -> { tvPing.text = "Timeout"; tvPing.setTextColor(red) }
            else -> { tvPing.text = "\u2026"; tvPing.setTextColor(gray) }
        }
        val secs = if (on) (System.currentTimeMillis() - Stats.startTime) / 1000 else 0
        tvSession.text = "%02d:%02d:%02d".format(secs / 3600, (secs / 60) % 60, secs % 60)
        tvData.text = Fmt.bytes(d + u)

        tvDlSpeed.text = if (on) Fmt.bytes(sd) + "/s" else "\u2014"
        tvUlSpeed.text = if (on) Fmt.bytes(su) + "/s" else "\u2014"
        tvDlTotal.text = "Sesi: ${Fmt.bytes(d)}"
        tvUlTotal.text = "Sesi: ${Fmt.bytes(u)}"

        val mu = MonthlyUsage.get()
        tvMonthName.text = monthLabel(mu.monthKey)
        tvMonthTotal.text = Fmt.bytes(mu.down + mu.up)
        tvMonthDown.text = Fmt.bytes(mu.down)
        tvMonthUp.text = Fmt.bytes(mu.up)
        tvMonthPrev.text = if (mu.prevKey != null)
            "Bulan lalu (${monthLabel(mu.prevKey)}): ${Fmt.bytes(mu.prevDown + mu.prevUp)}"
        else "Reset otomatis tiap tanggal 1. Hanya menghitung saat limiter menyala."
        val tot = mu.down + mu.up
        val wd = if (tot == 0L) 0f else mu.down.toFloat()
        val wu = if (tot == 0L) 0f else mu.up.toFloat()
        if (wd != lastWd || wu != lastWu) {
            lastWd = wd
            lastWu = wu
            (barDown.layoutParams as LinearLayout.LayoutParams).weight = wd
            (barUp.layoutParams as LinearLayout.LayoutParams).weight = wu
            barDown.requestLayout()
        }
    }

    private fun refreshUpdate() {
        val st = Updater.state
        val col = when (st) {
            Updater.UP_TO_DATE -> accent
            Updater.AVAILABLE -> amber
            Updater.ERROR -> red
            else -> gray
        }
        val last = if (Updater.lastChecked > 0 && (st == Updater.IDLE || st == Updater.UP_TO_DATE))
            "\nTerakhir dicek " + SimpleDateFormat("dd MMM HH:mm", Locale("id", "ID")).format(Date(Updater.lastChecked))
        else ""
        tvUpdStatus.text = (if (st == Updater.IDLE) "Periksa apakah ada versi baru di GitHub." else Updater.message) + last
        tvUpdStatus.setTextColor(col)
        val showNotes = st == Updater.AVAILABLE && Updater.notes.isNotEmpty()
        tvUpdNotes.visibility = if (showNotes) View.VISIBLE else View.GONE
        if (showNotes) tvUpdNotes.text = Updater.notes
        updBar.visibility = if (st == Updater.DOWNLOADING) View.VISIBLE else View.GONE
        updBar.progress = Updater.progress
        btnUpd.text = when (st) {
            Updater.CHECKING -> "MENGECEK..."
            Updater.DOWNLOADING -> "MENGUNDUH ${Updater.progress}%"
            Updater.AVAILABLE -> "UNDUH & PASANG ${Updater.newTag}"
            else -> "CEK PEMBARUAN"
        }
        btnUpd.alpha = if (st == Updater.CHECKING || st == Updater.DOWNLOADING) 0.6f else 1f
        if (shownUpdState != st) {
            shownUpdState = st
            updCard.background = round(card, 18, if (st == Updater.AVAILABLE) amber else stroke)
        }
    }

    private fun selectTab(i: Int) {
        tab = i
        listOf(tabVpn, tabLog).forEachIndexed { idx, t ->
            val sel = idx == i
            t.root.background = if (sel) ripple(accentSoft, 11) else null
            t.icon.setColorFilter(if (sel) accent else gray)
            t.label.setTextColor(if (sel) accent else gray)
        }
        pageVpn.visibility = if (i == 0) View.VISIBLE else View.GONE
        pageLog.visibility = if (i == 1) View.VISIBLE else View.GONE
        if (i == 1) refreshLog(true)
    }

    private fun refreshLog(force: Boolean) {
        val v = LogBuf.version
        if (!force && v == logShown) return
        logShown = v
        val list = LogBuf.snapshot()
        tvLogCount.text = "${list.size} entri"

        val child = logScroll.getChildAt(0)
        val atBottom = child == null || child.bottom - (logScroll.height + logScroll.scrollY) < dp(48)

        val sb = SpannableStringBuilder()
        if (list.isEmpty()) {
            sb.append("Belum ada log.")
            sb.setSpan(ForegroundColorSpan(gray), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        } else {
            val tf = SimpleDateFormat("HH:mm:ss", Locale.US)
            for (e in list) {
                var s0 = sb.length
                sb.append(tf.format(Date(e.time))).append("  ")
                sb.setSpan(ForegroundColorSpan(gray), s0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                s0 = sb.length
                val (lv, lc) = when (e.level) {
                    'E' -> Pair("ERR", red)
                    'W' -> Pair("WRN", amber)
                    else -> Pair("INF", accent)
                }
                sb.append(lv).append("  ")
                sb.setSpan(ForegroundColorSpan(lc), s0, s0 + 3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(StyleSpan(Typeface.BOLD), s0, s0 + 3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                s0 = sb.length
                sb.append(e.tag).append("  ")
                sb.setSpan(ForegroundColorSpan(tagColor), s0, s0 + e.tag.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.append(e.msg).append('\n')
            }
            sb.delete(sb.length - 1, sb.length)
        }
        tvLog.text = sb
        if (atBottom || force) logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun logAsText(): String {
        val tf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        return LogBuf.snapshot().joinToString("\n") {
            "${tf.format(Date(it.time))} ${it.level} ${it.tag}: ${it.msg}"
        }
    }

    // ------------------------------------------------------------ helper UI

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun round(color: Int, r: Int, strokeColor: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(r).toFloat()
        if (strokeColor != 0) setStroke(dp(1), strokeColor)
    }

    private fun ripple(color: Int, r: Int, strokeColor: Int = 0) =
        RippleDrawable(ColorStateList.valueOf(Color.argb(40, 255, 255, 255)), round(color, r, strokeColor), null)

    private fun tv(text: String, size: Float, color: Int, medium: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (medium) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun label(text: String) = tv(text, 10.5f, gray, true).apply { letterSpacing = 0.08f }

    private fun lp(w: Int, h: Int, weight: Float = 0f, top: Int = 0, bottom: Int = 0) =
        LinearLayout.LayoutParams(w, h, weight).apply {
            topMargin = dp(top)
            bottomMargin = dp(bottom)
        }

    private fun cardBox(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = round(card, 18, stroke)
        setPadding(dp(16), dp(16), dp(16), dp(16))
    }

    private fun icon(res: Int, color: Int, size: Int = 20) = ImageView(this).apply {
        setImageResource(res)
        setColorFilter(color)
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    private fun metric(title: String, value: TextView, size: Float = 17f): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(label(title))
        value.textSize = size
        value.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        value.setTextColor(txt)
        addView(value, lp(W, W, 0f, 4))
    }

    private fun divider() = View(this).apply { setBackgroundColor(stroke) }

    private fun iconButton(res: Int, desc: String, onClick: () -> Unit) = ImageView(this).apply {
        setImageResource(res)
        setColorFilter(txt)
        contentDescription = desc
        setPadding(dp(10), dp(10), dp(10), dp(10))
        background = ripple(card, 12, stroke)
        setOnClickListener { onClick() }
    }

    private fun input(hint: String): EditText = EditText(this).apply {
        this.hint = hint
        setHintTextColor(Color.parseColor("#4F6070"))
        setTextColor(txt)
        textSize = 16f
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        imeOptions = EditorInfo.IME_ACTION_DONE
        setSingleLine(true)
        background = round(field, 12, stroke)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        setOnEditorActionListener { _, _, _ ->
            hideKeyboard()
            false
        }
    }

    private fun tabItem(res: Int, title: String, onClick: () -> Unit): TabItem {
        val ic = icon(res, gray, 18)
        val t = tv(title, 14f, gray, true)
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(ic)
            addView(t, lp(W, W).apply { leftMargin = dp(8) })
            setOnClickListener { onClick() }
        }
        return TabItem(r, ic, t)
    }

    // ------------------------------------------------------------ UI

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            setPadding(dp(16), dp(14), dp(16), 0)
        }

        // header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(icon(R.drawable.ic_shield, accent, 26))
        header.addView(tv("Net Limiter", 20f, txt, true), lp(0, W, 1f).apply { leftMargin = dp(10) })
        dotBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(gray)
        }
        tvPill = tv("NONAKTIF", 11f, gray, true).apply { letterSpacing = 0.08f }
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = round(card, 20, stroke)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            addView(View(this@MainActivity).apply { background = dotBg }, LinearLayout.LayoutParams(dp(8), dp(8)))
            addView(tvPill, lp(W, W).apply { leftMargin = dp(8) })
        }
        header.addView(pill, lp(W, W))
        root.addView(header, lp(M, W))

        // tab: kiri VPN, kanan Log
        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = round(card, 14, stroke)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        tabVpn = tabItem(R.drawable.ic_shield, "VPN") { selectTab(0) }
        tabLog = tabItem(R.drawable.ic_list, "Log") { selectTab(1) }
        tabs.addView(tabVpn.root, lp(0, dp(42), 1f))
        tabs.addView(tabLog.root, lp(0, dp(42), 1f).apply { leftMargin = dp(4) })
        root.addView(tabs, lp(M, W, 0f, 14))

        pageVpn = buildVpnPage()
        pageLog = buildLogPage()
        val frame = FrameLayout(this)
        frame.addView(pageVpn, FrameLayout.LayoutParams(M, M))
        frame.addView(pageLog, FrameLayout.LayoutParams(M, M))
        root.addView(frame, lp(M, 0, 1f, 12))
        return root
    }

    private fun buildVpnPage(): ScrollView {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(24))
        }

        // --- kartu utama: saklar geser
        val hero = cardBox()
        toggle = SwipeToggle(this).apply { onToggle = { on -> onUserToggle(on) } }
        hero.addView(toggle, lp(M, dp(64)))
        tvStatusBig = tv("Tidak aktif", 20f, gray, true)
        tvStatusSub = tv("", 12.5f, gray)
        hero.addView(tvStatusBig, lp(W, W, 0f, 16))
        hero.addView(tvStatusSub, lp(W, W, 0f, 2))
        hero.addView(divider(), lp(M, dp(1), 0f, 14))
        tvPing = TextView(this)
        tvSession = TextView(this)
        tvData = TextView(this)
        val hrow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        hrow.addView(metric("PING", tvPing), lp(0, W, 1f))
        hrow.addView(metric("WAKTU SESI", tvSession), lp(0, W, 1f))
        hrow.addView(metric("DATA SESI", tvData), lp(0, W, 1f))
        hero.addView(hrow, lp(M, W, 0f, 14))
        col.addView(hero, lp(M, W))

        // --- kecepatan live
        val speed = cardBox()
        tvDlSpeed = TextView(this)
        tvUlSpeed = TextView(this)
        tvDlTotal = tv("", 11.5f, gray)
        tvUlTotal = tv("", 11.5f, gray)
        val srow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val c1 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(metric("DOWNLOAD", tvDlSpeed, 20f))
            addView(tvDlTotal, lp(W, W, 0f, 2))
        }
        val c2 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(metric("UPLOAD", tvUlSpeed, 20f))
            addView(tvUlTotal, lp(W, W, 0f, 2))
        }
        tvDlSpeed.setTextColor(accent)
        tvUlSpeed.setTextColor(purple)
        srow.addView(c1, lp(0, W, 1f))
        srow.addView(divider(), lp(dp(1), M).apply { leftMargin = dp(16); rightMargin = dp(16) })
        srow.addView(c2, lp(0, W, 1f))
        speed.addView(srow, lp(M, W))
        col.addView(speed, lp(M, W, 0f, 12))

        // --- pemakaian bulanan
        val month = cardBox()
        val mhead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        mhead.addView(label("PEMAKAIAN BULAN INI"), lp(0, W, 1f))
        tvMonthName = tv("", 11.5f, accent, true).apply {
            background = round(accentSoft, 10)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        mhead.addView(tvMonthName, lp(W, W))
        month.addView(mhead, lp(M, W))
        tvMonthTotal = tv("", 28f, txt, true)
        month.addView(tvMonthTotal, lp(W, W, 0f, 8))
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = round(field, 4)
        }
        barDown = View(this).apply { background = round(accent, 4) }
        barUp = View(this).apply { background = round(purple, 4) }
        bar.addView(barDown, LinearLayout.LayoutParams(0, dp(8), 1f))
        bar.addView(barUp, LinearLayout.LayoutParams(0, dp(8), 1f))
        month.addView(bar, lp(M, W, 0f, 10))
        tvMonthDown = TextView(this)
        tvMonthUp = TextView(this)
        val mrow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        mrow.addView(metric("DOWNLOAD", tvMonthDown, 15f), lp(0, W, 1f))
        mrow.addView(metric("UPLOAD", tvMonthUp, 15f), lp(0, W, 1f))
        month.addView(mrow, lp(M, W, 0f, 12))
        tvMonthPrev = tv("", 11.5f, gray)
        month.addView(tvMonthPrev, lp(M, W, 0f, 12))
        col.addView(month, lp(M, W, 0f, 12))

        // --- batas kecepatan
        val lim = cardBox()
        lim.addView(label("BATAS KECEPATAN"), lp(W, W))
        lim.addView(tv("Dalam Mbps. Isi 0 untuk tanpa batas. Berlaku untuk semua aplikasi.", 12f, gray), lp(M, W, 0f, 4))
        etDown = input("0")
        etUp = input("0")
        val lrow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val lc1 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(tv("Download", 12f, gray))
            addView(etDown, lp(M, W, 0f, 6))
        }
        val lc2 = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(tv("Upload", 12f, gray))
            addView(etUp, lp(M, W, 0f, 6))
        }
        lrow.addView(lc1, lp(0, W, 1f).apply { rightMargin = dp(6) })
        lrow.addView(lc2, lp(0, W, 1f).apply { leftMargin = dp(6) })
        lim.addView(lrow, lp(M, W, 0f, 14))
        val applyBtn = tv("TERAPKAN", 14f, Color.parseColor("#04201A"), true).apply {
            gravity = Gravity.CENTER
            background = ripple(accent, 12)
            setPadding(0, dp(13), 0, dp(13))
            letterSpacing = 0.06f
            setOnClickListener { applyLimits(true) }
        }
        lim.addView(applyBtn, lp(M, W, 0f, 14))
        col.addView(lim, lp(M, W, 0f, 12))

        // --- pembaruan
        updCard = cardBox()
        val uhead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        uhead.addView(icon(R.drawable.ic_refresh, accent, 18))
        uhead.addView(label("PEMBARUAN").apply { letterSpacing = 0.08f }, lp(0, W, 1f).apply { leftMargin = dp(8) })
        uhead.addView(tv("v${BuildConfig.VERSION_NAME}", 12f, gray, true), lp(W, W))
        updCard.addView(uhead, lp(M, W))
        tvUpdStatus = tv("", 13f, gray)
        updCard.addView(tvUpdStatus, lp(M, W, 0f, 10))
        tvUpdNotes = tv("", 12f, gray).apply {
            visibility = View.GONE
            background = round(field, 10)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        updCard.addView(tvUpdNotes, lp(M, W, 0f, 10))
        updBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            progressTintList = ColorStateList.valueOf(accent)
            progressBackgroundTintList = ColorStateList.valueOf(stroke)
        }
        updCard.addView(updBar, lp(M, dp(6), 0f, 12))
        btnUpd = tv("CEK PEMBARUAN", 13f, accent, true).apply {
            gravity = Gravity.CENTER
            background = ripple(Color.TRANSPARENT, 12, accent)
            setPadding(0, dp(12), 0, dp(12))
            letterSpacing = 0.06f
            setOnClickListener {
                when (Updater.state) {
                    Updater.AVAILABLE -> Updater.download(this@MainActivity)
                    Updater.CHECKING, Updater.DOWNLOADING -> {}
                    else -> Updater.check(this@MainActivity, true)
                }
                refreshUpdate()
            }
        }
        updCard.addView(btnUpd, lp(M, W, 0f, 14))
        col.addView(updCard, lp(M, W, 0f, 12))

        col.addView(
            tv("VPN lokal di perangkat ini. Data tidak dikirim ke server mana pun.", 11f, gray).apply {
                gravity = Gravity.CENTER
            }, lp(M, W, 0f, 16)
        )

        return ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(col, ViewGroup.LayoutParams(M, W))
        }
    }

    private fun buildLogPage(): LinearLayout {
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(tv("Log aktivitas", 16f, txt, true))
        }
        tvLogCount = tv("0 entri", 12f, gray)
        titles.addView(tvLogCount, lp(W, W, 0f, 2))
        bar.addView(titles, lp(0, W, 1f))
        bar.addView(iconButton(R.drawable.ic_copy, "Salin log") {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Net Limiter log", logAsText()))
            Toast.makeText(this, "Log disalin", Toast.LENGTH_SHORT).show()
        }, lp(dp(40), dp(40)))
        bar.addView(iconButton(R.drawable.ic_trash, "Bersihkan log") {
            LogBuf.clear()
            refreshLog(true)
            Toast.makeText(this, "Log dibersihkan", Toast.LENGTH_SHORT).show()
        }, lp(dp(40), dp(40)).apply { leftMargin = dp(8) })
        page.addView(bar, lp(M, W))

        tvLog = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 11.5f
            setTextColor(txt)
            setLineSpacing(dp(3).toFloat(), 1f)
            setTextIsSelectable(true)
        }
        logScroll = ScrollView(this).apply {
            background = round(card, 14, stroke)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(tvLog, ViewGroup.LayoutParams(M, W))
        }
        page.addView(logScroll, lp(M, 0, 1f, 12, 16))
        return page
    }
}
