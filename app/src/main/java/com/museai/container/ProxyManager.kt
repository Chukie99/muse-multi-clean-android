package com.museai.container

import android.content.Context
import androidx.core.content.ContextCompat
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.museai.container.ui.MuseAccount

/**
 * Per-account proxy setting (clean build addition).
 *
 * Android WebView only supports one process-wide proxy override, so the
 * proxy follows the account that was opened most recently. Background
 * WebViews share that same proxy; there is no per-WebView proxy API.
 * No direct-connection fallback is added: if the proxy is down, pages
 * fail instead of silently leaking the real IP.
 */
object ProxyManager {

    @Volatile
    var activeProxyHost: String = ""
        private set

    @Volatile
    var activeProxyUsername: String = ""
        private set

    @Volatile
    var activeProxyPassword: String = ""
        private set

    @Volatile
    var activeProxyRule: String = ""
        private set

    @Volatile
    private var lastAccount: MuseAccount? = null

    /** Re-apply the last account's proxy, e.g. once Tor knows its real port. */
    fun reapplyLast(context: Context) {
        lastAccount?.let { applyForAccount(context, it) }
    }

    val isSupported: Boolean
        get() = WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)

    /** Returns a short status message for the user, or null if nothing to say. */
    fun applyForAccount(context: Context, account: MuseAccount?, wgUp: Boolean = false, onDone: (() -> Unit)? = null): String? {
        lastAccount = account
        if (!isSupported) {
            onDone?.invoke()
            return if (account?.proxyEnabled == true) {
                "WebView di HP ini tidak mendukung proxy override"
            } else {
                null
            }
        }
        val executor = ContextCompat.getMainExecutor(context.applicationContext)
        val enabled = (account?.proxyEnabled == true &&
            account.proxyScheme.lowercase() in listOf("http", "socks5") &&
            account.proxyHost.isNotBlank() &&
            account.proxyPort in 1..65535)
        if (!enabled || account == null) {
            // WireGuard whole-device nyala: proxy WebView WAJIB dibersihkan
            // (direct lewat VPN), jangan tinggalkan proxy manual lama/mati
            // yang bikin halaman macet 0% fail-closed. Callback ditunggu
            // pemanggil sebelum load, clear ini async.
            activeProxyHost = ""
            activeProxyUsername = ""
            activeProxyPassword = ""
            activeProxyRule = if (wgUp) "langsung lewat VPN WireGuard" else "langsung (tanpa proxy)"
            ProxyController.getInstance().clearProxyOverride(executor) { onDone?.invoke() }
            return null
        }
        val scheme = account.proxyScheme.lowercase().ifBlank { "http" }
        val rule = "$scheme://${account.proxyHost.trim()}:${account.proxyPort}"
        val config = ProxyConfig.Builder()
            .addProxyRule(rule)
            .build()
        activeProxyRule = rule
        activeProxyHost = account.proxyHost.trim()
        activeProxyUsername = account.proxyUsername
        activeProxyPassword = account.proxyPassword
        ProxyController.getInstance().setProxyOverride(config, executor) { onDone?.invoke() }
        return "Proxy aktif: $rule"
    }

    fun clear(context: Context) {
        applyForAccount(context, null)
    }
}
