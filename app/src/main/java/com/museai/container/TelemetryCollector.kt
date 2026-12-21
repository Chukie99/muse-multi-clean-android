package com.museai.container

import android.app.ActivityManager
import android.content.Context
import android.os.Environment
import android.os.StatFs
import androidx.webkit.WebViewCompat
import com.museai.container.ui.HomeTelemetry
import com.museai.container.ui.MuseAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TelemetryCollector(private val context: Context) {

    fun collectLocalSnapshot(
        multiProfileSupported: Boolean,
        warmWebViewCount: Int,
        cookieProfileCount: Int,
        previous: HomeTelemetry
    ): HomeTelemetry {
        val runtime = Runtime.getRuntime()
        val heapUsedMb = ((runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024)).toInt()
        val heapMaxMb = (runtime.maxMemory() / (1024 * 1024)).toInt().coerceAtLeast(1)

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        val totalRamBytes = memInfo.totalMem.coerceAtLeast(1L)
        val usedRamBytes = (totalRamBytes - memInfo.availMem).coerceAtLeast(0L)
        val totalRamGb = totalRamBytes / (1024f * 1024f * 1024f)
        val usedRamGb = usedRamBytes / (1024f * 1024f * 1024f)
        val ramPercent = ((usedRamBytes * 100L) / totalRamBytes).toInt().coerceIn(0, 100)

        val storageBytes = calculateAppWebDataSize()
        val freeGb = runCatching {
            val stat = StatFs(Environment.getDataDirectory().path)
            stat.availableBytes / (1024f * 1024f * 1024f)
        }.getOrDefault(0f)

        val webViewVersion = runCatching {
            WebViewCompat.getCurrentWebViewPackage(context)?.versionName ?: "System WebView"
        }.getOrDefault("System WebView")

        return previous.copy(
            appHeapUsedMb = heapUsedMb,
            appHeapMaxMb = heapMaxMb,
            deviceRamUsedGb = usedRamGb,
            deviceRamTotalGb = totalRamGb,
            deviceRamPercent = ramPercent,
            profileStorageBytes = storageBytes,
            deviceFreeGb = freeGb,
            webViewVersion = webViewVersion,
            multiProfileSupported = multiProfileSupported,
            warmWebViewCount = warmWebViewCount,
            cookieProfileCount = cookieProfileCount,
            lastUpdatedText = formatNow()
        )
    }

    suspend fun probeMuseEndpoint(current: HomeTelemetry): HomeTelemetry = withContext(Dispatchers.IO) {
        val startNs = System.nanoTime()
        var online = false
        var statusCode: Int? = null
        var latencyMs: Long? = null

        runCatching {
            val url = URL(MuseAccount.MUSE_BASE_URL)
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                connectTimeout = 4500
                readTimeout = 4500
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "MuseMultiContainer/1.0")
            }
            try {
                val code = conn.responseCode
                if (code == HttpURLConnection.HTTP_BAD_METHOD || code == HttpURLConnection.HTTP_NOT_IMPLEMENTED) {
                    val getConn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 4500
                        readTimeout = 4500
                        instanceFollowRedirects = true
                        setRequestProperty("User-Agent", "MuseMultiContainer/1.0")
                        setRequestProperty("Range", "bytes=0-0")
                    }
                    try {
                        val getCode = getConn.responseCode
                        statusCode = getCode
                        online = getCode in 200..499
                    } finally {
                        getConn.disconnect()
                    }
                } else {
                    statusCode = code
                    online = code in 200..499
                }
                latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            } finally {
                conn.disconnect()
            }
        }

        current.copy(
            museOnline = online,
            museLatencyMs = latencyMs,
            museHttpStatus = statusCode,
            isProbing = false,
            lastUpdatedText = formatNow()
        )
    }

    private fun calculateAppWebDataSize(): Long {
        val dataDir = context.applicationInfo.dataDir?.let(::File)
        val webViewDirs = dataDir
            ?.listFiles()
            ?.filter { it.isDirectory && it.name.startsWith("app_webview") }
            .orEmpty()
        val candidates = webViewDirs + listOf(context.cacheDir, context.filesDir)
        return candidates.sumOf { dirSize(it) }
    }

    private fun dirSize(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        val children = file.listFiles() ?: return 0L
        var total = 0L
        for (child in children) {
            total += dirSize(child)
        }
        return total
    }

    private fun formatNow(): String {
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        return fmt.format(Date())
    }
}
