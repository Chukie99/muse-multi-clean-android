package com.museai.container

import android.content.Context
import android.net.Uri
import android.util.Base64
import com.museai.container.ui.AccountStatus
import com.museai.container.ui.MuseAccount
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Backup terenkripsi AES-GCM, kunci dari password user via PBKDF2-HMAC-SHA256.
 * Isi: slot akun, nama, foto/avatar, email slot (detectedName), proxy per akun,
 * config VPN WireGuard, URL+room Muse Space. TANPA password Muse, TANPA cookie.
 */
object BackupManager {
    private const val FORMAT = "muse-multi-clean-backup"
    private const val ITERATIONS = 210_000
    private const val UNDO_FILE = "backup_undo_snapshot.json"

    fun exportEncrypted(context: Context, accounts: List<MuseAccount>, password: String, uri: Uri): String {
        require(password.length >= 6) { "Password backup minimal 6 karakter" }
        val plain = buildPayload(context, accounts).toString().toByteArray(Charsets.UTF_8)
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveKey(password, salt), GCMParameterSpec(128, iv))
        val envelope = JSONObject().apply {
            put("format", FORMAT); put("version", 1)
            put("kdf", "PBKDF2WithHmacSHA256"); put("iterations", ITERATIONS)
            put("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
            put("data", Base64.encodeToString(cipher.doFinal(plain), Base64.NO_WRAP))
        }
        context.contentResolver.openOutputStream(uri, "wt")?.use {
            it.write(envelope.toString().toByteArray(Charsets.UTF_8))
        } ?: error("Tidak bisa menulis file backup")
        return "Backup tersimpan: ${accounts.size} akun, terkunci password. Password Muse dan cookie tidak ikut."
    }

    /** Return pesan sukses; lempar IllegalArgumentException bila password salah/file rusak, data lama tidak disentuh. */
    fun importEncrypted(context: Context, password: String, uri: Uri): Pair<String, List<MuseAccount>> {
        val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error("Tidak bisa membaca file backup")
        val payload = decrypt(password, raw) // gagal di sini = data lama utuh
        // snapshot keadaan sekarang untuk Batalkan restore terakhir
        val repo = AccountRepository(context)
        File(context.filesDir, UNDO_FILE).writeText(buildPayload(context, repo.loadAccounts()).toString())
        val accounts = applyPayload(context, payload)
        return "Restore berhasil: ${accounts.size} akun. Setiap akun login ulang sekali (cookie memang tidak dibackup)." to accounts
    }

    fun hasUndo(context: Context): Boolean = File(context.filesDir, UNDO_FILE).exists()

    fun undoLastRestore(context: Context): Pair<String, List<MuseAccount>> {
        val f = File(context.filesDir, UNDO_FILE)
        if (!f.exists()) error("Tidak ada restore yang bisa dibatalkan")
        val accounts = applyPayload(context, JSONObject(f.readText()))
        f.delete()
        return "Restore dibatalkan, data kembali seperti sebelum restore." to accounts
    }

    private fun decrypt(password: String, raw: ByteArray): JSONObject {
        val env = runCatching { JSONObject(String(raw, Charsets.UTF_8)) }
            .getOrElse { throw IllegalArgumentException("File ini bukan backup Muse Multi Clean") }
        if (env.optString("format") != FORMAT) throw IllegalArgumentException("File ini bukan backup Muse Multi Clean")
        val salt = Base64.decode(env.getString("salt"), Base64.NO_WRAP)
        val iv = Base64.decode(env.getString("iv"), Base64.NO_WRAP)
        val data = Base64.decode(env.getString("data"), Base64.NO_WRAP)
        val iter = env.optInt("iterations", ITERATIONS)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveKey(password, salt, iter), GCMParameterSpec(128, iv))
        val plain = runCatching { cipher.doFinal(data) }
            .getOrElse { throw IllegalArgumentException("Password backup salah. Data lama tidak berubah.") }
        return JSONObject(String(plain, Charsets.UTF_8))
    }

    private fun deriveKey(password: String, salt: ByteArray, iterations: Int = ITERATIONS): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, 256)
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return SecretKeySpec(key, "AES")
    }

    private fun buildPayload(context: Context, accounts: List<MuseAccount>): JSONObject {
        val arr = JSONArray()
        accounts.forEach { a ->
            arr.put(JSONObject().apply {
                put("id", a.id); put("label", a.label); put("status", a.status.name)
                put("accentId", a.accentId); put("avatarIconId", a.avatarIconId)
                put("pixelAvatarIndex", a.pixelAvatarIndex); put("teamRole", a.teamRole)
                put("targetUrl", a.targetUrl)
                put("detectedName", a.detectedName ?: "") // email/nama slot terdeteksi
                a.avatarPath?.let { p ->
                    val f = File(p)
                    if (f.exists() && f.length() in 1..2_000_000) {
                        put("avatarBase64", Base64.encodeToString(f.readBytes(), Base64.NO_WRAP))
                    }
                }
                put("proxy", JSONObject().apply {
                    put("enabled", a.proxyEnabled); put("scheme", a.proxyScheme)
                    put("country", a.proxyCountry); put("host", a.proxyHost)
                    put("port", a.proxyPort); put("username", a.proxyUsername)
                    put("password", a.proxyPassword)
                })
            })
        }
        val wg = context.getSharedPreferences("wg_vpn", Context.MODE_PRIVATE)
        val space = context.getSharedPreferences("muse_cloudflare_space", Context.MODE_PRIVATE)
        return JSONObject().apply {
            put("accounts", arr)
            put("wgConfig", wg.getString("config", "") ?: "")
            put("spaceUrl", space.getString("base_url", "") ?: "")
            put("spaceRoom", space.getString("room_name", "") ?: "")
            put("createdAt", System.currentTimeMillis())
        }
    }

    private fun applyPayload(context: Context, payload: JSONObject): List<MuseAccount> {
        val arr = payload.optJSONArray("accounts") ?: error("Backup tidak berisi akun")
        val avatarDir = File(context.filesDir, "avatars").apply { mkdirs() }
        val accounts = buildList {
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val id = o.optString("id").ifBlank { "muse_restore_$i" }
                var avatarPath: String? = null
                o.optString("avatarBase64").takeIf { it.isNotBlank() }?.let { b64 ->
                    runCatching {
                        val f = File(avatarDir, "${id}_restore.jpg")
                        f.writeBytes(Base64.decode(b64, Base64.NO_WRAP))
                        avatarPath = f.absolutePath
                    }
                }
                val proxy = o.optJSONObject("proxy") ?: JSONObject()
                add(MuseAccount(
                    id = id,
                    label = o.optString("label", "Muse ${i + 1}"),
                    status = AccountStatus.NEW, // login ulang sekali
                    accentId = o.optString("accentId", "emerald"),
                    avatarPath = avatarPath,
                    avatarIconId = o.optString("avatarIconId", "initials"),
                    lastOpenedText = "Belum dibuka",
                    targetUrl = o.optString("targetUrl", MuseAccount.MUSE_BASE_URL),
                    detectedName = o.optString("detectedName").takeIf { it.isNotBlank() },
                    sessionExpired = true,
                    proxyEnabled = proxy.optBoolean("enabled", false),
                    proxyScheme = proxy.optString("scheme", "http"),
                    proxyCountry = proxy.optString("country", ""),
                    proxyHost = proxy.optString("host", ""),
                    proxyPort = proxy.optInt("port", 0),
                    proxyUsername = proxy.optString("username", ""),
                    proxyPassword = proxy.optString("password", ""),
                    pixelAvatarIndex = o.optInt("pixelAvatarIndex", -1),
                    teamRole = o.optString("teamRole", "")
                ))
            }
        }
        AccountRepository(context).saveAccounts(accounts)
        val wgConfig = payload.optString("wgConfig")
        if (wgConfig.isNotBlank()) {
            context.getSharedPreferences("wg_vpn", Context.MODE_PRIVATE)
                .edit().putString("config", wgConfig).apply()
        }
        val spaceUrl = payload.optString("spaceUrl")
        if (spaceUrl.isNotBlank()) {
            context.getSharedPreferences("muse_cloudflare_space", Context.MODE_PRIVATE).edit()
                .putString("base_url", spaceUrl)
                .putString("room_name", payload.optString("spaceRoom"))
                .apply()
        }
        return accounts
    }
}
