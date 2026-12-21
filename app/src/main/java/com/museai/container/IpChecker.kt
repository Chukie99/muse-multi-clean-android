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

/** Checks the public IP/country the account connection appears from. */
object IpChecker {
    fun check(context: android.content.Context, account: MuseAccount?, onResult: (String) -> Unit) {
        thread(name = "ip-check") { runCatching {
            var lastError: Throwable? = null
            var result: String? = null
            for (attempt in 1..3) {
                result = runCatching {
                val proxy = proxyFor(account)
                val conn = (URL("https://ipapi.co/json/").openConnection(proxy) as HttpURLConnection).apply {
                    connectTimeout = 12000
                    readTimeout = 12000
                    setRequestProperty("User-Agent", "MuseMultiClean/1.0")
                }
                val body = BufferedReader(InputStreamReader(conn.inputStream)).readText()
                val json = JSONObject(body)
                val ip = json.optString("ip", "?")
                val country = json.optString("country_name", "?")
                val city = json.optString("city", "")
                "IP: $ip\nNegara: $country${if (city.isNotBlank()) " ($city)" else ""}"
                }.getOrElse { e ->
                    lastError = e
                    null
                }
                if (result != null) break
                break
                Thread.sleep(5000)
            }
            val finalResult = result
                ?: ("Belum bisa cek IP. VPN belum nyala.\n" +
                    "Tunggu banner VPN CEPAT NYALA hijau di halaman utama, lalu cek lagi. Error: ${lastError?.message}")
            android.os.Handler(android.os.Looper.getMainLooper()).post { runCatching { onResult(finalResult) } }
        }.onFailure { e ->
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                runCatching { onResult("Gagal cek IP: ${e.message}. Tunggu label TOR SIAP hijau, lalu cek lagi.") }
            }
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
