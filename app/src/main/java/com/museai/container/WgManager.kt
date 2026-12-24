package com.museai.container

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.wireguard.android.backend.Backend
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import java.io.ByteArrayInputStream
import kotlin.concurrent.thread

/**
 * Fast VPN mode (clean build addition): WireGuard with a config the user
 * pastes from a free provider (Proton/Windscribe). While on, it is a
 * whole-device VPN, so the account proxy/Tor should be off.
 */
object WgManager {
    var isUp: Boolean by androidx.compose.runtime.mutableStateOf(false)
        private set

    private var backend: Backend? = null

    /** Dipanggil di main thread tiap tunnel naik/turun (kill switch). */
    var onStateChanged: ((Boolean) -> Unit)? = null

    private fun notifyState() {
        val up = isUp
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            onStateChanged?.invoke(up)
        }
    }

    private val tunnel = object : Tunnel {
        override fun getName(): String = "musemulti"
        override fun onStateChange(newState: Tunnel.State) {
            isUp = newState == Tunnel.State.UP
            notifyState()
        }
    }

    fun start(context: Context, configText: String, onResult: (String) -> Unit) {
        thread(name = "wg-start") {
            val message = runCatching {
                val config = Config.parse(ByteArrayInputStream(configText.toByteArray()))
                val be = backend ?: GoBackend(context.applicationContext).also { backend = it }
                be.setState(tunnel, Tunnel.State.UP, config)
                isUp = true
                notifyState()
                "VPN cepat nyala. Sekarang IP lo ikut negara config itu."
            }.getOrElse { e ->
                isUp = false
                notifyState()
                "VPN gagal: ${e.message}. Cek config-nya lengkap atau belum."
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post { onResult(message) }
        }
    }

    fun stop(context: Context, onResult: (String) -> Unit) {
        thread(name = "wg-stop") {
            val message = runCatching {
                backend?.setState(tunnel, Tunnel.State.DOWN, null)
                isUp = false
                notifyState()
                "VPN cepat mati."
            }.getOrElse { e -> "Gagal matikan VPN: ${e.message}" }
            android.os.Handler(android.os.Looper.getMainLooper()).post { onResult(message) }
        }
    }
}
