package com.netlimiter.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Cek rilis terbaru di GitHub Releases, unduh APK, lalu buka installer sistem. */
object Updater {

    private const val CHECK_INTERVAL = 6 * 60 * 60 * 1000L

    @Volatile
    private var busy = false

    fun check(act: Activity, manual: Boolean) {
        val repo = BuildConfig.GITHUB_REPO
        if (repo.startsWith("USERNAME/")) {
            if (manual) toast(act, "Repo GitHub belum diatur (build lewat GitHub Actions)")
            return
        }
        val prefs = act.getSharedPreferences("cfg", Context.MODE_PRIVATE)
        if (!manual && System.currentTimeMillis() - prefs.getLong("upd_last", 0) < CHECK_INTERVAL) return
        if (busy) return
        busy = true
        if (manual) toast(act, "Mengecek update...")
        Thread {
            try {
                val c = URL("https://api.github.com/repos/$repo/releases/latest").openConnection() as HttpURLConnection
                c.connectTimeout = 10_000
                c.readTimeout = 10_000
                c.setRequestProperty("Accept", "application/vnd.github+json")
                if (c.responseCode != 200) throw Exception("HTTP ${c.responseCode}")
                val j = JSONObject(c.inputStream.bufferedReader().readText())
                prefs.edit().putLong("upd_last", System.currentTimeMillis()).apply()
                val tag = j.getString("tag_name")
                val notes = j.optString("body", "").trim()
                var apkUrl: String? = null
                val assets = j.getJSONArray("assets")
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.getString("name").endsWith(".apk")) {
                        apkUrl = a.getString("browser_download_url")
                        break
                    }
                }
                if (apkUrl != null && isNewer(tag, BuildConfig.VERSION_NAME)) {
                    act.runOnUiThread { askUpdate(act, tag, notes, apkUrl) }
                } else if (manual) {
                    act.runOnUiThread { toast(act, "Sudah versi terbaru (${BuildConfig.VERSION_NAME})") }
                }
            } catch (e: Exception) {
                if (manual) act.runOnUiThread { toast(act, "Gagal cek update: ${e.message}") }
            } finally {
                busy = false
            }
        }.start()
    }

    private fun isNewer(tag: String, current: String): Boolean {
        fun parse(v: String) = v.trim().removePrefix("v").split(".", "-")
            .map { it.filter { ch -> ch.isDigit() }.toIntOrNull() ?: 0 }
        val a = parse(tag)
        val b = parse(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun askUpdate(act: Activity, tag: String, notes: String, url: String) {
        if (act.isFinishing) return
        AlertDialog.Builder(act, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Update tersedia: $tag")
            .setMessage(
                (if (notes.isNotEmpty()) notes.take(500) + "\n\n" else "") +
                    "Versi sekarang: ${BuildConfig.VERSION_NAME}"
            )
            .setPositiveButton("Unduh & pasang") { _, _ -> startDownload(act, url) }
            .setNegativeButton("Nanti", null)
            .show()
    }

    private fun startDownload(act: Activity, url: String) {
        if (Build.VERSION.SDK_INT >= 26 && !act.packageManager.canRequestPackageInstalls()) {
            toast(act, "Izinkan \"Pasang aplikasi tidak dikenal\" untuk Net Limiter, lalu ulangi Cek update")
            act.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}"))
            )
            return
        }
        val dialog = AlertDialog.Builder(act, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Mengunduh update")
            .setMessage("0%")
            .setCancelable(false)
            .show()
        Thread {
            try {
                val dir = File(act.cacheDir, "updates").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                val f = File(dir, "update.apk")
                val c = URL(url).openConnection() as HttpURLConnection // GitHub me-redirect ke CDN
                c.instanceFollowRedirects = true
                c.connectTimeout = 15_000
                c.readTimeout = 30_000
                val total = c.contentLengthLong
                var done = 0L
                var lastPct = -1
                c.inputStream.use { ins ->
                    f.outputStream().use { out ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (total > 0) {
                                val pct = (done * 100 / total).toInt()
                                if (pct != lastPct) {
                                    lastPct = pct
                                    act.runOnUiThread { dialog.setMessage("$pct%") }
                                }
                            }
                        }
                    }
                }
                act.runOnUiThread {
                    dialog.dismiss()
                    install(act, f)
                }
            } catch (e: Exception) {
                act.runOnUiThread {
                    dialog.dismiss()
                    toast(act, "Gagal unduh: ${e.message}")
                }
            }
        }.start()
    }

    private fun install(act: Activity, f: File) {
        try {
            val uri = FileProvider.getUriForFile(act, "${act.packageName}.fileprovider", f)
            act.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            toast(act, "Gagal membuka installer: ${e.message}")
        }
    }

    private fun toast(ctx: Context, s: String) = Toast.makeText(ctx, s, Toast.LENGTH_LONG).show()
}
