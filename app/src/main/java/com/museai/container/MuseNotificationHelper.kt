package com.museai.container

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

object MuseNotificationHelper {
    const val EXTRA_ACCOUNT_ID = "extra_account_id"
    private const val CHANNEL_MESSAGES = "muse_incoming_messages"
    private const val CHANNEL_APPROVALS = "muse_approvals"
    private const val CHANNEL_DOWNLOADS = "muse_downloads"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val msgChannel = NotificationChannel(
            CHANNEL_MESSAGES,
            "Pesan Masuk Muse",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Notifikasi balasan atau pesan baru dari akun Muse AI"
        }

        val approvalChannel = NotificationChannel(
            CHANNEL_APPROVALS,
            "Persetujuan Muse",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Notifikasi permintaan persetujuan (Approvals) yang menunggu tindakan"
        }

        val downloadChannel = NotificationChannel(
            CHANNEL_DOWNLOADS,
            "Unduhan Muse",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Notifikasi file hasil generate yang tersimpan di folder Download"
        }

        manager.createNotificationChannel(msgChannel)
        manager.createNotificationChannel(approvalChannel)
        manager.createNotificationChannel(downloadChannel)
    }

    fun showIncomingMessage(
        context: Context,
        accountId: String,
        accountLabel: String,
        preview: String
    ) {
        if (!canPostNotifications(context)) return
        ensureChannels(context)

        val contentText = preview.trim().ifEmpty { "Ada pesan baru di akun $accountLabel" }
        val pendingIntent = buildAccountPendingIntent(context, accountId, requestCodeOffset = 100)

        val notification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_notif_muse)
            .setContentTitle("$accountLabel • Pesan Baru")
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        runCatching {
            NotificationManagerCompat.from(context)
                .notify(("msg_$accountId").hashCode(), notification)
        }
    }

    fun showApprovalAlert(
        context: Context,
        accountId: String,
        accountLabel: String,
        count: Int
    ) {
        if (count <= 0 || !canPostNotifications(context)) return
        ensureChannels(context)

        val contentText = "$count permintaan persetujuan menunggu di $accountLabel"
        val pendingIntent = buildAccountPendingIntent(context, accountId, requestCodeOffset = 200)

        val notification = NotificationCompat.Builder(context, CHANNEL_APPROVALS)
            .setSmallIcon(R.drawable.ic_notif_muse)
            .setContentTitle("$accountLabel • Approval Dibutuhkan")
            .setContentText(contentText)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        runCatching {
            NotificationManagerCompat.from(context)
                .notify(("appr_$accountId").hashCode(), notification)
        }
    }

    /** Notifikasi unduhan tersimpan dengan tombol Buka ke file-nya. */
    fun showDownloadSaved(context: Context, fileName: String, fileUri: Uri?, mimeType: String): Boolean {
        if (!canPostNotifications(context)) return false
        ensureChannels(context)
        val openIntent = if (fileUri != null) {
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(fileUri, mimeType.ifBlank { "*/*" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            ("dl_" + fileName).hashCode(),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val text = "Tersimpan di Download: $fileName"
        val notification = NotificationCompat.Builder(context, CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_notif_muse)
            .setContentTitle("Unduhan tersimpan")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .addAction(0, "Buka", pendingIntent)
            .build()
        return runCatching {
            NotificationManagerCompat.from(context)
                .notify(("dl_" + fileName).hashCode(), notification)
            true
        }.getOrDefault(false)
    }

    private fun buildAccountPendingIntent(
        context: Context,
        accountId: String,
        requestCodeOffset: Int
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_ACCOUNT_ID, accountId)
        }
        return PendingIntent.getActivity(
            context,
            accountId.hashCode() + requestCodeOffset,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun canPostNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }
}
