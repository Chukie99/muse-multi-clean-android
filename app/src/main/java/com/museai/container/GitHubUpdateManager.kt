package com.museai.container

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.runtime.Immutable
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

@Immutable
data class AppUpdateInfo(
    val latestTag: String,
    val latestVersion: String,
    val releaseTitle: String,
    val releaseNotes: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val releasePageUrl: String,
    val apkSha256: String = ""
)

sealed interface UpdateCheckResult {
    data class Available(val info: AppUpdateInfo) : UpdateCheckResult
    data class UpToDate(val currentVersion: String) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

object GitHubUpdateManager {
    // Sumber update = rilis Muse Multi Clean kita sendiri (bukan upstream).
    // Repo diatur user di Pengaturan format owner/repo, disimpan di prefs update_repo.
    fun updateRepo(context: Context): String =
        context.getSharedPreferences("muse_app_prefs", Context.MODE_PRIVATE)
            .getString("update_repo", "")?.trim().orEmpty()
    fun setUpdateRepo(context: Context, repo: String) {
        context.getSharedPreferences("muse_app_prefs", Context.MODE_PRIVATE)
            .edit().putString("update_repo", repo.trim()).apply()
    }
    fun releasesUrl(context: Context): String {
        val repo = updateRepo(context)
        return if (repo.isBlank()) "https://github.com" else "https://github.com/$repo/releases"
    }

    fun getInstalledVersionName(context: Context): String {
        return runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    android.content.pm.PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            info.versionName?.trim().orEmpty().ifEmpty { "1.0.0" }
        }.getOrDefault("1.0.0")
    }

    suspend fun checkForUpdate(context: Context, currentVersion: String): UpdateCheckResult = withContext(Dispatchers.IO) {
        val repo = updateRepo(context)
        if (!repo.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))) {
            return@withContext UpdateCheckResult.Error(
                "Sumber update belum diatur. Isi repo rilis Muse Multi Clean kita di Pengaturan (format owner/repo)."
            )
        }
        val latestReleaseApi = "https://api.github.com/repos/$repo/releases/latest"
        runCatching {
            val conn = (URL(latestReleaseApi).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 8000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "MuseMulti-Android/$currentVersion")
            }

            try {
                val code = conn.responseCode
                if (code == HttpURLConnection.HTTP_NOT_FOUND) {
                    return@withContext UpdateCheckResult.UpToDate(currentVersion)
                }
                if (code !in 200..299) {
                    return@withContext UpdateCheckResult.Error("GitHub merespons HTTP $code")
                }

                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(body)
                val tag = json.optString("tag_name", "").trim()
                if (tag.isEmpty()) {
                    return@withContext UpdateCheckResult.UpToDate(currentVersion)
                }

                val latestNumeric = extractNumericVersion(tag)
                if (!isNewerVersion(latestNumeric, currentVersion)) {
                    return@withContext UpdateCheckResult.UpToDate(currentVersion)
                }

                val assets = json.optJSONArray("assets")
                var apkUrl = ""
                var apkSize = 0L
                var apkSha256 = ""
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val item = assets.optJSONObject(i) ?: continue
                        val name = item.optString("name", "")
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            apkUrl = item.optString("browser_download_url", "")
                            apkSize = item.optLong("size", 0L)
                            // GitHub API: digest "sha256:<hex>" pada asset rilis
                            apkSha256 = item.optString("digest", "").removePrefix("sha256:").trim().lowercase()
                            break
                        }
                    }
                }

                if (apkUrl.isEmpty()) {
                    return@withContext UpdateCheckResult.Error("Rilis $tag belum memiliki file APK")
                }

                val title = json.optString("name", "").trim().ifEmpty { "Muse Multi Clean $tag" }
                val notes = json.optString("body", "").trim()
                val htmlUrl = json.optString("html_url", "https://github.com/$repo/releases/latest")

                UpdateCheckResult.Available(
                    AppUpdateInfo(
                        latestTag = tag,
                        latestVersion = latestNumeric,
                        releaseTitle = title,
                        releaseNotes = notes,
                        apkUrl = apkUrl,
                        apkSizeBytes = apkSize,
                        releasePageUrl = htmlUrl,
                        apkSha256 = apkSha256
                    )
                )
            } finally {
                conn.disconnect()
            }
        }.getOrElse { err ->
            UpdateCheckResult.Error(err.localizedMessage ?: "Gagal terhubung ke GitHub")
        }
    }

    suspend fun downloadApk(
        context: Context,
        info: AppUpdateInfo,
        onProgress: (Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            updatesDir.listFiles()?.forEach { it.delete() }
            val outFile = File(updatesDir, "MuseMulti-${info.latestVersion}.apk")

            var currentUrl = info.apkUrl
            var redirects = 0
            var conn: HttpURLConnection
            while (true) {
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 12000
                    readTimeout = 20000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "MuseMulti-Android")
                }
                val code = conn.responseCode
                if (code in 300..399 && redirects < 5) {
                    val location = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (location.isNullOrBlank()) error("Redirect unduhan tidak valid")
                    currentUrl = location
                    redirects++
                } else {
                    break
                }
            }

            try {
                if (conn.responseCode !in 200..299) {
                    error("Gagal mengunduh APK (HTTP ${conn.responseCode})")
                }
                val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: info.apkSizeBytes
                var downloaded = 0L
                var lastPct = -1

                conn.inputStream.use { input ->
                    FileOutputStream(outFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (totalBytes > 0L) {
                                val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    withContext(Dispatchers.Main) { onProgress(pct) }
                                }
                            }
                        }
                    }
                }
                withContext(Dispatchers.Main) { onProgress(100) }
                if (info.apkSha256.isNotBlank()) {
                    val digest = java.security.MessageDigest.getInstance("SHA-256")
                    outFile.inputStream().use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) { val r = input.read(buf); if (r == -1) break; digest.update(buf, 0, r) }
                    }
                    val actual = digest.digest().joinToString("") { "%02x".format(it) }
                    if (actual != info.apkSha256) {
                        outFile.delete()
                        error("SHA-256 APK tidak cocok dengan rilis resmi, pemasangan ditolak")
                    }
                }
                outFile
            } finally {
                conn.disconnect()
            }
        }
    }

    fun installApk(context: Context, apkFile: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(
                context,
                "Aktifkan 'Izinkan dari sumber ini' untuk Muse Multi, lalu tekan Pasang lagi.",
                Toast.LENGTH_LONG
            ).show()
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(settingsIntent) }
            return false
        }

        val apkUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(installIntent)
            true
        }.onFailure {
            Toast.makeText(context, "Tidak dapat membuka installer Android", Toast.LENGTH_SHORT).show()
        }.isSuccess
    }

    private fun extractNumericVersion(raw: String): String {
        val match = Regex("""(\d+(?:\.\d+)*)""").find(raw)
        return match?.groupValues?.getOrNull(1) ?: raw.trimStart('v', 'V')
    }

    internal fun isNewerVersion(latest: String, current: String): Boolean {
        val cleanLatest = Regex("""clean\.(\d+)""").find(latest)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val cleanCurrent = Regex("""clean\.(\d+)""").find(current)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (cleanLatest != null && cleanCurrent != null) return cleanLatest > cleanCurrent
        val plainLatest = Regex("""^v?(\d+)$""").find(latest.trim())?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (plainLatest != null && cleanCurrent != null) return plainLatest + 1 > cleanCurrent // v41 = clean.42
        // tag rilis kita bisa "v41"/"clean.42": angka tunggal > clean sekarang juga dianggap baru bila >42? tidak, hanya clean.N yang pasti.

        val latestParts = extractNumericVersion(latest).split(".").map { it.toIntOrNull() ?: 0 }
        val currentParts = extractNumericVersion(current).split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(latestParts.size, currentParts.size)
        for (i in 0 until maxLen) {
            val l = latestParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (l != c) return l > c
        }
        return false
    }
}
