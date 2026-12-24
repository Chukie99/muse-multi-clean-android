package com.museai.container

import com.museai.container.ui.MuseAccount
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import kotlin.concurrent.thread

/**
 * Cek IP/negara publik yang terlihat dari koneksi ini.
 * Negara terverifikasi disimpan sebagai profil region halaman
 * (zona waktu + bahasa mengikuti negara IP VPN).
 */
object IpChecker {
    fun check(
        context: android.content.Context,
        account: MuseAccount?,
        timeoutMs: Int = 12000,
        onResult: (String) -> Unit
    ) {
        val appContext = context.applicationContext
        thread(name = "ip-check") {
            var lastError: Throwable? = null
            val result = runCatching {
                val proxy = proxyFor(account)
                val conn = (URL("https://ipapi.co/json/").openConnection(proxy) as HttpURLConnection).apply {
                    connectTimeout = timeoutMs
                    readTimeout = timeoutMs
                    setRequestProperty("User-Agent", "MuseMultiClean/1.0")
                }
                val body = BufferedReader(InputStreamReader(conn.inputStream)).readText()
                val json = JSONObject(body)
                val ip = json.optString("ip", "?")
                val country = json.optString("country_name", "?")
                val code = json.optString("country_code", json.optString("country", ""))
                val city = json.optString("city", "")
                val ipTz = json.optString("timezone", "")
                val profile = RegionProfile.forCountry(code, country, ipTz)
                val regionLine = if (profile != null) {
                    RegionStore.save(appContext, profile)
                    "\nRegion halaman: ${profile.label}"
                } else {
                    "\nRegion halaman: belum dikenal untuk negara $country"
                }
                "IP: $ip\nNegara: $country${if (city.isNotBlank()) " ($city)" else ""}$regionLine"
            }.getOrElse { e ->
                lastError = e
                null
            }
            val finalResult = result
                ?: ("Belum bisa cek IP. VPN belum nyala.\n" +
                    "Tunggu banner VPN CEPAT NYALA hijau di halaman utama, lalu cek lagi. Error: ${lastError?.message}")
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                runCatching { onResult(finalResult) }
            }
        }
    }

    private fun proxyFor(account: MuseAccount?): Proxy {
        if (account?.proxyEnabled != true) return Proxy.NO_PROXY
        return when (account.proxyScheme.lowercase()) {
            "socks5" -> Proxy(Proxy.Type.SOCKS, InetSocketAddress(account.proxyHost, account.proxyPort))
            "http" -> Proxy(Proxy.Type.HTTP, InetSocketAddress(account.proxyHost, account.proxyPort))
            else -> Proxy.NO_PROXY
        }
    }
}
