package com.netlimiter.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Cek rilis terbaru di GitHub Releases, unduh APK, lalu buka installer sistem. Status dibaca UI lewat polling. */
object Updater {
    const val IDLE = 0
    const val CHECKING = 1
    const val UP_TO_DATE = 2
    const val AVAILABLE = 3
    const val DOWNLOADING = 4
    const val ERROR = 5

    @Volatile var state = IDLE
    @Volatile var message = ""
    @Volatile var progress = 0
    @Volatile var newTag = ""
    @Volatile var notes = ""
    @Volatile var lastChecked = 0L

    @Volatile private var apkUrl: String? = null

    private const val CHECK_INTERVAL = 6 * 60 * 60 * 1000L

    fun check(ctx: Context, manual: Boolean) {
        val repo = BuildConfig.GITHUB_REPO
        if (repo.startsWith("USERNAME/")) {
            if (manual) {
                state = ERROR
                message = "Repo GitHub belum diatur (build lewat GitHub Actions)"
            }
            return
        }
        if (state == CHECKING || state == DOWNLOADING) return
        val prefs = ctx.applicationContext.getSharedPreferences("cfg", Context.MODE_PRIVATE)
        if (!manual) {
            if (state == AVAILABLE) return
            if (System.currentTimeMillis() - prefs.getLong("upd_last", 0) < CHECK_INTERVAL) return
        }
        state = CHECKING
        message = "Mengecek pembaruan..."
        LogBuf.i("Update", "Cek pembaruan ($repo)")
        Thread {
            try {
                val c = URL("https://api.github.com/repos/$repo/releases/latest").openConnection() as HttpURLConnection
                c.connectTimeout = 10_000
                c.readTimeout = 10_000
                c.setRequestProperty("Accept", "application/vnd.github+json")
                c.setRequestProperty("User-Agent", "NetLimiter")
                if (c.responseCode != 200) throw Exception("HTTP ${c.responseCode}")
                val j = JSONObject(c.inputStream.bufferedReader().readText())
                val now = System.currentTimeMillis()
                prefs.edit().putLong("upd_last", now).apply()
                lastChecked = now
                val tag = j.getString("tag_name")
                var url: String? = null
                val assets = j.getJSONArray("assets")
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.getString("name").endsWith(".apk")) {
                        url = a.getString("browser_download_url")
                        break
                    }
                }
                if (url != null && isNewer(tag, BuildConfig.VERSION_NAME)) {
                    apkUrl = url
                    newTag = tag
                    notes = j.optString("body", "").replace(Regex("[#*`]"), "").trim().take(240)
                    message = "Versi $tag tersedia (terpasang ${BuildConfig.VERSION_NAME})"
                    state = AVAILABLE
                    LogBuf.i("Update", "Versi baru tersedia: $tag")
                } else {
                    message = "Sudah versi terbaru (${BuildConfig.VERSION_NAME})"
                    state = UP_TO_DATE
                    LogBuf.i("Update", "Sudah versi terbaru (${BuildConfig.VERSION_NAME})")
                }
            } catch (e: Exception) {
                LogBuf.w("Update", "Gagal cek pembaruan: ${e.message}")
                if (manual) {
                    message = "Gagal cek pembaruan: ${e.message}"
                    state = ERROR
                } else {
                    message = ""
                    state = IDLE
                }
            }
        }.start()
    }

    fun download(ctx: Context) {
        val url = apkUrl ?: return
        if (state == DOWNLOADING) return
        val app = ctx.applicationContext
        if (Build.VERSION.SDK_INT >= 26 && !app.packageManager.canRequestPackageInstalls()) {
            message = "Izinkan \"Pasang aplikasi tidak dikenal\" untuk Net Limiter, lalu tekan tombol lagi"
            LogBuf.w("Update", "Izin pasang aplikasi belum diberikan")
            app.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }
        state = DOWNLOADING
        progress = 0
        message = "Mengunduh $newTag..."
        LogBuf.i("Update", "Mengunduh $newTag")
        Thread {
            try {
                val dir = File(app.cacheDir, "updates").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                val f = File(dir, "update.apk")
                val c = URL(url).openConnection() as HttpURLConnection
                c.instanceFollowRedirects = true
                c.connectTimeout = 15_000
                c.readTimeout = 30_000
                c.setRequestProperty("User-Agent", "NetLimiter")
                val total = c.contentLengthLong
                var done = 0L
                c.inputStream.use { ins ->
                    f.outputStream().use { out ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (total > 0) progress = (done * 100 / total).toInt()
                        }
                    }
                }
                LogBuf.i("Update", "Unduhan selesai (${Fmt.bytes(done)}), membuka installer")
                message = "Unduhan selesai. Konfirmasi pemasangan di layar Android."
                state = AVAILABLE
                install(app, f)
            } catch (e: Exception) {
                LogBuf.e("Update", "Gagal mengunduh: ${e.message}")
                message = "Gagal mengunduh: ${e.message}"
                state = ERROR
            }
        }.start()
    }

    private fun install(app: Context, f: File) {
        try {
            val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", f)
            app.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: Exception) {
            LogBuf.e("Update", "Gagal membuka installer: ${e.message}")
            message = "Gagal membuka installer: ${e.message}"
            state = ERROR
        }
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
}
