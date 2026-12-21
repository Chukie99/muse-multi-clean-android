package com.museai.container.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.MarkChatUnread
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun MonitorPage(
    accounts: List<MuseAccount>,
    telemetry: HomeTelemetry,
    warmAccountIds: Set<String>,
    cookieAccountIds: Set<String> = emptySet(),
    onRefreshTelemetry: () -> Unit,
    onAddAccountClick: () -> Unit,
    onOpenAccount: (MuseAccount) -> Unit,
    onSyncAccountQuota: (MuseAccount) -> Unit,
    onCloseWarmTab: (MuseAccount) -> Unit = {},
    onCloseAllWarmTabs: () -> Unit = {},
    onResetSession: (MuseAccount) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val syncedCount = remember(accounts) { accounts.count { it.usageQuota != null } }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 140.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item(key = "monitor_header", contentType = "header") {
            LightPageHeader(
                title = "Monitor",
                onRefresh = onRefreshTelemetry,
                onAddClick = onAddAccountClick
            )
        }

        // Card 1: Performa & Koneksi
        item(key = "perf_card", contentType = "perf") {
            Box(modifier = Modifier.padding(horizontal = 18.dp)) {
                EditorialCard(
                    shape = RoundedCornerShape(24.dp),
                    containerColor = MuseColors.SurfaceWhite,
                    borderColor = MuseColors.BorderSubtle
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Performa & Koneksi",
                                style = MaterialTheme.typography.titleSmall,
                                color = MuseColors.TextSecondary
                            )
                            Text(
                                text = telemetry.lastUpdatedText,
                                style = MaterialTheme.typography.labelMedium,
                                color = MuseColors.TextMuted
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val primaryMetric = when {
                                telemetry.isProbing -> "..."
                                telemetry.museOnline == true -> "${telemetry.museLatencyMs ?: 0}"
                                telemetry.museOnline == false -> "Off"
                                else -> "${telemetry.appHeapUsedMb}"
                            }
                            val primaryUnit = when {
                                telemetry.isProbing -> "uji koneksi"
                                telemetry.museOnline == true -> "ms muse.ai"
                                telemetry.museOnline == false -> "muse.ai offline"
                                else -> "MB heap"
                            }
                            Text(
                                text = primaryMetric,
                                style = MaterialTheme.typography.displaySmall.copy(fontSize = 36.sp),
                                color = if (telemetry.museOnline == false) MuseColors.StatusDanger else MuseColors.TextPrimary
                            )
                            Text(
                                text = primaryUnit,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MuseColors.TextSecondary,
                                modifier = Modifier.padding(bottom = 5.dp)
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            val ramDots = ((telemetry.deviceRamPercent / 100f) * 15f).toInt().coerceIn(1, 15)
                            val storageRatio = (telemetry.profileStorageBytes.toFloat() / (256f * 1024f * 1024f)).coerceIn(0.08f, 1f)
                            val storageDots = (storageRatio * 15f).toInt().coerceIn(1, 15)
                            val heapRatio = (telemetry.appHeapUsedMb.toFloat() / telemetry.appHeapMaxMb.coerceAtLeast(1)).coerceIn(0.08f, 1f)
                            val heapDots = (heapRatio * 15f).toInt().coerceIn(1, 15)

                            DotMetricColumn(
                                icon = Icons.Rounded.Memory,
                                value = "${telemetry.deviceRamPercent}% RAM HP",
                                filledDots = ramDots,
                                modifier = Modifier.weight(1f)
                            )
                            DotMetricColumn(
                                icon = Icons.Rounded.Storage,
                                value = formatBytes(telemetry.profileStorageBytes),
                                filledDots = storageDots,
                                modifier = Modifier.weight(1f)
                            )
                            DotMetricColumn(
                                icon = Icons.Rounded.Language,
                                value = "${telemetry.appHeapUsedMb} MB Heap",
                                filledDots = heapDots,
                                onClick = onRefreshTelemetry,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }

        // Card 3: Status, Sesi & Kuota Akun (merged Sesi & RAM + per-account quotas)
        item(key = "ops_quota_card", contentType = "ops_quota") {
            Box(modifier = Modifier.padding(horizontal = 18.dp)) {
                EditorialCard(
                    shape = RoundedCornerShape(24.dp),
                    containerColor = MuseColors.SurfaceWhite,
                    borderColor = MuseColors.BorderSubtle
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Status, Sesi & Kuota",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = MuseColors.TextPrimary
                            )
                            if (warmAccountIds.isNotEmpty()) {
                                Surface(
                                    onClick = onCloseAllWarmTabs,
                                    shape = CircleShape,
                                    color = MuseColors.StatusDangerBg
                                ) {
                                    Text(
                                        text = "Bebaskan RAM",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = MuseColors.StatusDangerText,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CompactStatTile(
                                label = "Tab RAM",
                                value = "${warmAccountIds.size}/${accounts.size}",
                                valueColor = if (warmAccountIds.isNotEmpty()) MuseColors.StatusLiveText else MuseColors.TextPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            CompactStatTile(
                                label = "Cookie Tersimpan",
                                value = "${cookieAccountIds.size}/${accounts.size}",
                                valueColor = if (cookieAccountIds.isNotEmpty()) MuseColors.StatusInfoText else MuseColors.TextPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            CompactStatTile(
                                label = "Kuota Sync",
                                value = "$syncedCount/${accounts.size}",
                                valueColor = if (syncedCount > 0) MuseColors.AccentText else MuseColors.TextPrimary,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        if (accounts.isEmpty()) {
                            Text(
                                text = "Belum ada akun Muse. Tambahkan akun untuk mulai memantau sesi, RAM, dan kuota.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MuseColors.TextSecondary
                            )
                        } else {
                            accounts.forEach { account ->
                                val isWarm = account.id in warmAccountIds
                                val hasCookie = account.id in cookieAccountIds
                                val quota = account.usageQuota
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(MuseColors.SurfaceSoft)
                                        .clickable { onOpenAccount(account) }
                                        .padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            AccountAvatar(account = account, size = 34.dp, showLiveDot = isWarm)
                                            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                                Row(
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Text(
                                                        text = account.label,
                                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                                        color = MuseColors.TextPrimary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    if (account.unreadCount > 0) {
                                                        Surface(
                                                            shape = CircleShape,
                                                            color = MuseColors.StatusDanger
                                                        ) {
                                                            Row(
                                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                                verticalAlignment = Alignment.CenterVertically,
                                                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                                                            ) {
                                                                Icon(
                                                                    imageVector = Icons.Rounded.MarkChatUnread,
                                                                    contentDescription = "Pesan baru",
                                                                    tint = Color.White,
                                                                    modifier = Modifier.size(11.dp)
                                                                )
                                                                Text(
                                                                    text = "${account.unreadCount}",
                                                                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                                                                    color = Color.White
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                                val stateText = buildString {
                                                    append(if (isWarm) "Tab Terbuka" else "Standby")
                                                    if (hasCookie) append(" • Cookie Tersimpan")
                                                    if (!account.vmState.isNullOrBlank()) append(" • VM ${account.vmState}")
                                                    if (account.sessionExpired) append(" • Kedaluwarsa")
                                                }
                                                Text(
                                                    text = stateText,
                                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                                    color = if (account.sessionExpired) MuseColors.StatusDanger else MuseColors.TextSecondary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }

                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Surface(
                                                onClick = { onSyncAccountQuota(account) },
                                                shape = CircleShape,
                                                color = if (isWarm) MuseColors.AccentSoft else MuseColors.SurfaceWhite
                                            ) {
                                                Text(
                                                    text = if (isWarm) "Sync" else "Buka",
                                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                    color = if (isWarm) MuseColors.AccentText else MuseColors.TextPrimary,
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                                )
                                            }
                                            if (isWarm) {
                                                Surface(
                                                    onClick = { onCloseWarmTab(account) },
                                                    shape = CircleShape,
                                                    color = MuseColors.StatusDangerBg
                                                ) {
                                                    Text(
                                                        text = "Tutup",
                                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                        color = MuseColors.StatusDangerText,
                                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                                    )
                                                }
                                            } else if (hasCookie) {
                                                Surface(
                                                    onClick = { onResetSession(account) },
                                                    shape = CircleShape,
                                                    color = MuseColors.SurfaceWhite
                                                ) {
                                                    Text(
                                                        text = "Reset",
                                                        style = MaterialTheme.typography.labelMedium,
                                                        color = MuseColors.TextSecondary,
                                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    if (quota != null) {
                                        quota.weeklyUsedPercent?.let { usedPct ->
                                            val leftPct = (100 - usedPct).coerceIn(0, 100)
                                            val barColor = when {
                                                usedPct >= 90 -> MuseColors.StatusDanger
                                                usedPct >= 70 -> Color(0xFFF2994A)
                                                else -> MuseColors.StatusLive
                                            }
                                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween
                                                ) {
                                                    Text(
                                                        text = "Weekly" + if (quota.weeklyResetText.isNotEmpty()) " • Reset ${quota.weeklyResetText}" else "",
                                                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                                                        color = MuseColors.TextMuted
                                                    )
                                                    Text(
                                                        text = "Sisa $leftPct%",
                                                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp),
                                                        color = MuseColors.TextPrimary
                                                    )
                                                }
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(5.dp)
                                                        .clip(CircleShape)
                                                        .background(MuseColors.SurfaceWhite)
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth((usedPct.coerceIn(0, 100) / 100f).coerceAtLeast(if (usedPct > 0) 0.04f else 0f))
                                                            .fillMaxHeight()
                                                            .clip(CircleShape)
                                                            .background(barColor)
                                                    )
                                                }
                                            }
                                        }

                                        if (quota.additionalUsedPercent != null || quota.additionalLeftText.isNotEmpty()) {
                                            val extraInfo = buildString {
                                                append("Additional: ")
                                                if (quota.additionalLeftText.isNotEmpty()) {
                                                    append(quota.additionalLeftText)
                                                } else if (quota.additionalUsedPercent != null) {
                                                    append("Sisa ${(100 - quota.additionalUsedPercent).coerceIn(0, 100)}%")
                                                }
                                            }
                                            Text(
                                                text = extraInfo,
                                                style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
                                                color = MuseColors.StatusInfoText
                                            )
                                        }
                                    } else {
                                        Text(
                                            text = "Kuota belum tersinkron. Tekan ${if (isWarm) "Sync" else "Buka"} setelah login muse.ai.",
                                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
                                            color = MuseColors.TextMuted
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DotMetricColumn(
    icon: ImageVector,
    value: String,
    filledDots: Int,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        DotMatrixIndicator(
            filledCount = filledDots,
            totalSlots = 15,
            columns = 5
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MuseColors.TextMuted,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelMedium,
                color = MuseColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun CompactStatTile(
    label: String,
    value: String,
    valueColor: Color,
    showMessageIcon: Boolean = false,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(MuseColors.SurfaceSoft)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 10.sp),
            color = MuseColors.TextMuted,
            maxLines = 1
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (showMessageIcon) {
                Icon(
                    imageVector = Icons.Rounded.MarkChatUnread,
                    contentDescription = null,
                    tint = valueColor,
                    modifier = Modifier.size(16.dp)
                )
            }
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = valueColor,
                maxLines = 1
            )
        }
    }
}
