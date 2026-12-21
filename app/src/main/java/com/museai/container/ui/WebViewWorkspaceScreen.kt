package com.museai.container.ui

import android.content.Context
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MarkChatUnread
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

@Composable
fun WebViewWorkspaceScreen(
    activeAccount: MuseAccount,
    allAccounts: List<MuseAccount>,
    renderEpoch: Int,
    webViewFactory: (Context, MuseAccount, (Int) -> Unit) -> WebView,
    onBackToAccounts: () -> Unit,
    onOpenGroupRoom: () -> Unit,
    onSwitchAccount: (MuseAccount) -> Unit,
    onSyncUsage: (WebView) -> Unit,
    onWebAction: (String) -> Unit,
    onWebViewDetached: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    var loadProgress by remember(activeAccount.id) { mutableIntStateOf(0) }
    var currentWebView by remember(activeAccount.id) { mutableStateOf<WebView?>(null) }
    var switcherMenuExpanded by remember(activeAccount.id) { mutableStateOf(false) }
    var moreMenuExpanded by remember(activeAccount.id) { mutableStateOf(false) }

    val latestOnBackToAccounts by rememberUpdatedState(onBackToAccounts)
    val latestOnOpenGroupRoom by rememberUpdatedState(onOpenGroupRoom)
    val latestOnSwitchAccount by rememberUpdatedState(onSwitchAccount)
    val latestOnSyncUsage by rememberUpdatedState(onSyncUsage)
    val latestOnWebAction by rememberUpdatedState(onWebAction)
    val latestOnWebViewDetached by rememberUpdatedState(onWebViewDetached)
    val otherUnreadCount = remember(allAccounts, activeAccount.id) {
        allAccounts.filter { it.id != activeAccount.id }.sumOf { it.unreadCount }
    }

    BackHandler {
        val webView = currentWebView
        if (webView != null && webView.canGoBack()) {
            webView.goBack()
        } else {
            latestOnBackToAccounts()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MuseColors.ObsidianBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        // Fixed top workspace toolbar for instant Home & Account switching
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MuseColors.SurfaceGlass)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Home button
            Surface(
                onClick = { latestOnBackToAccounts() },
                shape = CircleShape,
                color = MuseColors.SurfaceElevated,
                border = BorderStroke(1.dp, MuseColors.WorkspaceBorder)
            ) {
                Box(
                    modifier = Modifier.size(40.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Home,
                        contentDescription = "Kembali ke Home",
                        tint = MuseColors.WorkspaceTextPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // Account Switcher pill dropdown
            Box(modifier = Modifier.weight(1f)) {
                Surface(
                    onClick = { switcherMenuExpanded = true },
                    shape = CircleShape,
                    color = MuseColors.SurfaceElevated,
                    border = BorderStroke(1.dp, MuseColors.WorkspaceBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(40.dp)
                            .padding(start = 6.dp, end = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AccountAvatar(account = activeAccount, size = 28.dp)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = activeAccount.label,
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = MuseColors.WorkspaceTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (otherUnreadCount > 0) {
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
                                        contentDescription = "$otherUnreadCount pesan baru di akun lain",
                                        tint = androidx.compose.ui.graphics.Color.White,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Text(
                                        text = "$otherUnreadCount",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = androidx.compose.ui.graphics.Color.White
                                    )
                                }
                            }
                        } else {
                            activeAccount.usageQuota?.weeklyUsedPercent?.let { pct ->
                                val leftPct = (100 - pct).coerceIn(0, 100)
                                Text(
                                    text = "$leftPct%",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MuseColors.Accent
                                )
                            }
                        }
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "Ganti akun",
                            tint = MuseColors.WorkspaceTextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                DropdownMenu(
                    expanded = switcherMenuExpanded,
                    onDismissRequest = { switcherMenuExpanded = false },
                    containerColor = MuseColors.SurfaceElevated
                ) {
                    DropdownMenuItem(
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = MuseColors.Accent.copy(alpha = 0.16f),
                                    border = BorderStroke(1.dp, MuseColors.Accent.copy(alpha = 0.45f)),
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Rounded.Groups,
                                            contentDescription = "Sesi Grup",
                                            tint = MuseColors.Accent,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Sesi Grup",
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                        color = MuseColors.Accent
                                    )
                                    Text(
                                        text = "Masuk ke grup chat",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MuseColors.WorkspaceTextSecondary
                                    )
                                }
                            }
                        },
                        onClick = {
                            switcherMenuExpanded = false
                            latestOnOpenGroupRoom()
                        }
                    )
                    HorizontalDivider(
                        color = MuseColors.WorkspaceBorder,
                        thickness = 1.dp,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                    allAccounts.forEach { account ->
                        val isCurrent = account.id == activeAccount.id
                        DropdownMenuItem(
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    AccountAvatar(account = account, size = 28.dp)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (isCurrent) "${account.label} (Aktif)" else account.label,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = if (isCurrent) MuseColors.Accent else MuseColors.WorkspaceTextPrimary
                                        )
                                        account.usageQuota?.weeklyUsedPercent?.let { used ->
                                            Text(
                                                text = "Sisa weekly ${(100 - used).coerceIn(0, 100)}%",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MuseColors.WorkspaceTextSecondary
                                            )
                                        }
                                    }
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
                                                    tint = androidx.compose.ui.graphics.Color.White,
                                                    modifier = Modifier.size(11.dp)
                                                )
                                                Text(
                                                    text = "${account.unreadCount}",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = androidx.compose.ui.graphics.Color.White
                                                )
                                            }
                                        }
                                    }
                                }
                            },
                            onClick = {
                                switcherMenuExpanded = false
                                if (!isCurrent) {
                                    latestOnSwitchAccount(account)
                                }
                            }
                        )
                    }
                }
            }

            // Sync quota button
            IconButton(
                onClick = { currentWebView?.let { latestOnSyncUsage(it) } },
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.QueryStats,
                    contentDescription = "Sinkronkan kuota Muse",
                    tint = MuseColors.Accent,
                    modifier = Modifier.size(20.dp)
                )
            }

            // Reload button
            IconButton(
                onClick = { currentWebView?.reload() },
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "Muat ulang halaman",
                    tint = MuseColors.WorkspaceTextPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }

            // Web shortcuts menu (Chats, Search, Settings)
            Box {
                IconButton(
                    onClick = { moreMenuExpanded = true },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Pintasan Muse",
                        tint = MuseColors.WorkspaceTextSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }

                DropdownMenu(
                    expanded = moreMenuExpanded,
                    onDismissRequest = { moreMenuExpanded = false },
                    containerColor = MuseColors.SurfaceElevated
                ) {
                    DropdownMenuItem(
                        text = { Text("Kembali ke Chat Muse", color = MuseColors.Accent) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.ChatBubbleOutline,
                                contentDescription = null,
                                tint = MuseColors.Accent
                            )
                        },
                        onClick = {
                            moreMenuExpanded = false
                            currentWebView?.let { wv ->
                                wv.loadUrl(
                                    com.museai.container.MuseWebViewManager.resolveInitialUrl(wv.context, activeAccount)
                                )
                            }
                        }
                    )
                    HorizontalDivider(color = MuseColors.WorkspaceBorder, thickness = 1.dp)
                    DropdownMenuItem(
                        text = { Text("Chats", color = MuseColors.WorkspaceTextPrimary) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.ChatBubbleOutline,
                                contentDescription = null,
                                tint = MuseColors.Accent
                            )
                        },
                        onClick = {
                            moreMenuExpanded = false
                            latestOnWebAction("hatch-chat-switcher-trigger")
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Search", color = MuseColors.WorkspaceTextPrimary) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = MuseColors.Accent
                            )
                        },
                        onClick = {
                            moreMenuExpanded = false
                            latestOnWebAction("hatch-nav-search")
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Settings", color = MuseColors.WorkspaceTextPrimary) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Settings,
                                contentDescription = null,
                                tint = MuseColors.Accent
                            )
                        },
                        onClick = {
                            moreMenuExpanded = false
                            latestOnWebAction("hatch-dock-more")
                        }
                    )
                }
            }
        }

        if (loadProgress in 0..99) {
            Text(
                text = "Memuat halaman... $loadProgress%",
                style = MaterialTheme.typography.bodySmall,
                color = MuseColors.Accent,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
            LinearProgressIndicator(
                progress = { loadProgress / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = MuseColors.Accent,
                trackColor = MuseColors.ObsidianBg
            )
        } else {
            HorizontalDivider(color = MuseColors.WorkspaceBorder, thickness = 1.dp)
        }

        // Full WebView content below toolbar (zero overlap)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            key(activeAccount.id, renderEpoch) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        webViewFactory(ctx, activeAccount) { newProgress ->
                            loadProgress = newProgress
                        }.apply {
                            if (url.isNullOrBlank() || url == "about:blank") {
                                loadUrl(com.museai.container.MuseWebViewManager.resolveInitialUrl(ctx, activeAccount))
                            }
                            currentWebView = this
                        }
                    },
                    update = { webView ->
                        currentWebView = webView
                        webView.resumeTimers()
                        webView.onResume()
                    },
                    onRelease = { webView ->
                        // Move warm WebView into hidden always-attached host so Chromium keeps JS/SSE running
                        (webView.parent as? ViewGroup)?.removeView(webView)
                        latestOnWebViewDetached(activeAccount.id)
                    }
                )
            }
        }
    }
}
