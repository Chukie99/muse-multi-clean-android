package com.museai.container.ui

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.view.ViewGroup
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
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
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MarkChatUnread
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer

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
    onTestDownload: () -> Unit = {},
    onTestHttpsDownload: () -> Unit = {},
    onTestRegion: () -> Unit = {},
    onShowFileChooser: (
        ValueCallback<Array<Uri>>,
        WebChromeClient.FileChooserParams
    ) -> Boolean = { callback, _ -> callback.onReceiveValue(null); false },
    vpnUp: Boolean = false,
    modifier: Modifier = Modifier
) {
    var loadProgress by remember(activeAccount.id) { mutableIntStateOf(0) }
    var loadTimedOut by remember(activeAccount.id) { mutableStateOf(false) }
    var retryTick by remember(activeAccount.id) { mutableIntStateOf(0) }
    // Timeout muat: 15 detik progress tetap 0 = koneksi/proxy/VPN bermasalah.
    // Tampilkan pesan + tombol Coba lagi, jangan hitam diam.
    LaunchedEffect(activeAccount.id, retryTick) {
        loadTimedOut = false
        kotlinx.coroutines.delay(15_000)
        if (loadProgress == 0) loadTimedOut = true
    }
    var currentWebView by remember(activeAccount.id) { mutableStateOf<WebView?>(null) }
    var detailDialogShown by remember(activeAccount.id) { mutableStateOf(false) }
    var moreMenuExpanded by remember(activeAccount.id) { mutableStateOf(false) }
    var uploadTestDialogShown by remember(activeAccount.id) { mutableStateOf(false) }
    var uploadTestWebView by remember(activeAccount.id) { mutableStateOf<WebView?>(null) }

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

    val enterAnim = remember(activeAccount.id) { Animatable(0f) }
    LaunchedEffect(activeAccount.id) { enterAnim.animateTo(1f, tween(durationMillis = 280)) }
    Column(
        modifier = modifier
            .graphicsLayer {
                translationX = (1f - enterAnim.value) * 64f
                alpha = enterAnim.value
            }
            .fillMaxSize()
            .background(MuseColors.ObsidianBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        // Header native ramping ala aplikasi chat (WhatsApp/Telegram):
        // kembali + avatar pixel + nama/status VPN + menu titik tiga.
        // Tidak ada bar alamat/link; WebView full-height di bawahnya.
        val avatarIndex = if (activeAccount.pixelAvatarIndex >= 0) activeAccount.pixelAvatarIndex
            else allAccounts.indexOfFirst { it.id == activeAccount.id }.coerceAtLeast(0)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MuseColors.SurfaceGlass)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box {
                IconButton(onClick = { latestOnBackToAccounts() }, modifier = Modifier.size(42.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.ArrowBack,
                        contentDescription = "Kembali ke daftar akun",
                        tint = MuseColors.WorkspaceTextPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }
                if (otherUnreadCount > 0) {
                    Surface(
                        shape = CircleShape,
                        color = MuseColors.StatusDanger,
                        modifier = Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 2.dp)
                    ) {
                        Text(
                            text = "$otherUnreadCount",
                            style = MaterialTheme.typography.labelSmall,
                            color = androidx.compose.ui.graphics.Color.White,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                }
            }
            PixelAvatar(index = avatarIndex, size = 38.dp)
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = activeAccount.label,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = MuseColors.WorkspaceTextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .background(
                                if (vpnUp) MuseColors.Accent else MuseColors.StatusDanger,
                                CircleShape
                            )
                    )
                    Text(
                        text = if (vpnUp) "VPN nyala" else "VPN mati",
                        style = MaterialTheme.typography.bodySmall,
                        color = MuseColors.WorkspaceTextSecondary,
                        maxLines = 1
                    )
                }
            }
            Box {
                IconButton(onClick = { moreMenuExpanded = true }, modifier = Modifier.size(42.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Menu",
                        tint = MuseColors.WorkspaceTextPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }
                DropdownMenu(
                    expanded = moreMenuExpanded,
                    onDismissRequest = { moreMenuExpanded = false },
                    containerColor = MuseColors.SurfaceElevated
                ) {
                    DropdownMenuItem(
                        text = { Text("Muat ulang", color = MuseColors.WorkspaceTextPrimary) },
                        leadingIcon = { Icon(Icons.Rounded.Refresh, null, tint = MuseColors.Accent) },
                        onClick = { moreMenuExpanded = false; currentWebView?.reload() }
                    )
                    DropdownMenuItem(
                        text = { Text("Tes simpan ke Download", color = MuseColors.WorkspaceTextPrimary) },
                        leadingIcon = { Icon(Icons.Rounded.Download, null, tint = MuseColors.Accent) },
                        onClick = { moreMenuExpanded = false; onTestDownload() }
                    )
                    DropdownMenuItem(
                        text = { Text("Tes unduh https", color = MuseColors.WorkspaceTextPrimary) },
                        leadingIcon = { Icon(Icons.Rounded.Download, null, tint = MuseColors.Accent) },
                        onClick = { moreMenuExpanded = false; onTestHttpsDownload() }
                    )
                    DropdownMenuItem(
                        text = { Text("Tes region halaman", color = MuseColors.WorkspaceTextPrimary) },
                        leadingIcon = { Icon(Icons.Rounded.Info, null, tint = MuseColors.Accent) },
                        onClick = { moreMenuExpanded = false; onTestRegion() }
                    )
                    DropdownMenuItem(
                        text = { Text("Tes upload dari HP", color = MuseColors.WorkspaceTextPrimary) },
                        leadingIcon = { Icon(Icons.Rounded.Upload, null, tint = MuseColors.Accent) },
                        onClick = { moreMenuExpanded = false; uploadTestDialogShown = true }
                    )
                    DropdownMenuItem(
                        text = { Text("Detail", color = MuseColors.WorkspaceTextPrimary) },
                        leadingIcon = { Icon(Icons.Rounded.Info, null, tint = MuseColors.Accent) },
                        onClick = { moreMenuExpanded = false; detailDialogShown = true }
                    )
                    HorizontalDivider(color = MuseColors.WorkspaceBorder, thickness = 1.dp)
                    DropdownMenuItem(
                        text = { Text("Chats", color = MuseColors.WorkspaceTextPrimary) },
                        leadingIcon = { Icon(Icons.Rounded.ChatBubbleOutline, null, tint = MuseColors.Accent) },
                        onClick = { moreMenuExpanded = false; latestOnWebAction("hatch-chat-switcher-trigger") }
                    )
                    DropdownMenuItem(
                        text = { Text("Search", color = MuseColors.WorkspaceTextPrimary) },
                        leadingIcon = { Icon(Icons.Rounded.Search, null, tint = MuseColors.Accent) },
                        onClick = { moreMenuExpanded = false; latestOnWebAction("hatch-nav-search") }
                    )
                    DropdownMenuItem(
                        text = { Text("Settings", color = MuseColors.WorkspaceTextPrimary) },
                        leadingIcon = { Icon(Icons.Rounded.Settings, null, tint = MuseColors.Accent) },
                        onClick = { moreMenuExpanded = false; latestOnWebAction("hatch-dock-more") }
                    )
                    DropdownMenuItem(
                        text = { Text("Sinkronkan kuota", color = MuseColors.WorkspaceTextPrimary) },
                        leadingIcon = { Icon(Icons.Rounded.QueryStats, null, tint = MuseColors.Accent) },
                        onClick = { moreMenuExpanded = false; currentWebView?.let { latestOnSyncUsage(it) } }
                    )
                    DropdownMenuItem(
                        text = { Text("Sesi Grup", color = MuseColors.WorkspaceTextPrimary) },
                        leadingIcon = { Icon(Icons.Rounded.Groups, null, tint = MuseColors.Accent) },
                        onClick = { moreMenuExpanded = false; latestOnOpenGroupRoom() }
                    )
                }
            }
        }
        if (detailDialogShown) {
            val q = activeAccount.usageQuota
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { detailDialogShown = false },
                title = { Text(activeAccount.label) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(if (vpnUp) "VPN nyala" else "VPN mati")
                        Text(
                            q?.weeklyUsedPercent?.let { "Kuota mingguan sisa ${(100 - it).coerceIn(0, 100)}%" }
                                ?: "Kuota mingguan belum terbaca"
                        )
                        Text(
                            q?.additionalUsedPercent?.let { "Kuota token sisa ${(100 - it).coerceIn(0, 100)}%" }
                                ?: "Kuota token belum terbaca"
                        )
                        Text("Terakhir dibuka: ${activeAccount.lastOpenedText}")
                    }
                },
                confirmButton = {
                    Button(onClick = { detailDialogShown = false }) { Text("Tutup") }
                }
            )
        }

        if (uploadTestDialogShown) {
            // Dialog tes upload: WebView LOKAL terpisah (halaman data HTML,
            // tanpa jaringan), memakai onShowFileChooser yang sama persis
            // dengan chat akun. Menutup dialog menghancurkan WebView tes
            // ini saja, chat akun di belakang tidak disentuh.
            val closeUploadTest = {
                uploadTestWebView?.apply {
                    stopLoading()
                    destroy()
                }
                uploadTestWebView = null
                uploadTestDialogShown = false
            }
            androidx.compose.material3.AlertDialog(
                onDismissRequest = closeUploadTest,
                title = { Text("Tes upload dari HP") },
                text = {
                    AndroidView(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(300.dp),
                        factory = { ctx ->
                            @SuppressLint("SetJavaScriptEnabled")
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = false
                                webChromeClient = object : WebChromeClient() {
                                    override fun onShowFileChooser(
                                        webView: WebView?,
                                        filePathCallback: ValueCallback<Array<Uri>>?,
                                        fileChooserParams: FileChooserParams?
                                    ): Boolean {
                                        if (filePathCallback == null || fileChooserParams == null) {
                                            return false
                                        }
                                        return onShowFileChooser(filePathCallback, fileChooserParams)
                                    }
                                }
                                loadDataWithBaseURL(
                                    null,
                                    UPLOAD_TEST_HTML,
                                    "text/html",
                                    "UTF-8",
                                    null
                                )
                                uploadTestWebView = this
                            }
                        }
                    )
                },
                confirmButton = {
                    Button(onClick = closeUploadTest) { Text("Tutup") }
                }
            )
        }

        if (loadProgress in 0..99) {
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
                            if (progress == 100 && !url.isNullOrBlank() && url != "about:blank") {
                                // Halaman cache sudah termuat: jangan tampilkan
                                // overlay 0% di atas halaman yang sehat.
                                loadProgress = 100
                            } else if (url.isNullOrBlank() || url == "about:blank" || url?.startsWith("data:") == true || progress == 0) {
                                // Satu-satunya loadUrl jalur buka akun.
                                loadUrl(com.museai.container.MuseWebViewManager.resolveInitialUrl(ctx, activeAccount))
                            }
                            currentWebView = this
                        }
                    },
                    update = { webView ->
                        currentWebView = webView
                        if (!com.museai.container.MuseWebViewManager.frozen) {
                            webView.resumeTimers()
                            webView.onResume()
                        }
                    },
                    onRelease = { webView ->
                        // Move warm WebView into hidden always-attached host so Chromium keeps JS/SSE running
                        (webView.parent as? ViewGroup)?.removeView(webView)
                        latestOnWebViewDetached(activeAccount.id)
                    }
                )
            }
            if (loadTimedOut) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MuseColors.ObsidianBg)
                        .padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = "Halaman tidak termuat",
                        style = MaterialTheme.typography.titleMedium,
                        color = MuseColors.WorkspaceTextPrimary
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Koneksi macet di 0%.\n" +
                            "VPN WireGuard: " + (if (vpnUp) "nyala" else "mati") + "\n" +
                            "Proxy WebView: " + com.museai.container.ProxyManager.activeProxyRule.ifBlank { "belum diatur" } + "\n" +
                            "Error terakhir: " + com.museai.container.MuseWebViewManager.lastWebError.ifBlank { "belum ada" } + "\n" +
                            "URL dimuat: " + (currentWebView?.url ?: "kosong") + "\n" +
                            "Console error: " + com.museai.container.MuseWebViewManager.lastConsoleError.ifBlank { "belum ada" } + "\n" +
                            "Screenshot layar ini kalau masih macet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MuseColors.WorkspaceTextPrimary
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                    Button(onClick = {
                        loadProgress = 0
                        retryTick++
                        // Muat URL segar, bukan reload halaman kosong/mati
                        currentWebView?.stopLoading()
                        currentWebView?.loadUrl(activeAccount.targetUrl)
                    }) { Text("Coba lagi") }
                }
            } else if (loadProgress in 0..99) {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(color = MuseColors.Accent)
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Memuat Muse... $loadProgress%",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MuseColors.WorkspaceTextPrimary
                    )
                }
            }
        }
    }
}

// Halaman lokal tes upload: input file yang sama seperti di web Muse,
// hasilnya (nama + ukuran file terpilih) ditampilkan di halaman ini.
private const val UPLOAD_TEST_HTML = """
<!DOCTYPE html>
<html>
<head>
<meta name="viewport" content="width=device-width, initial-scale=1">
<style>
  body { font-family: sans-serif; margin: 16px; color: #111; background: #fff; }
  p { font-size: 15px; line-height: 1.45; }
  input[type=file] { font-size: 16px; width: 100%; padding: 14px 0; }
  #hasil { margin-top: 14px; font-size: 15px; line-height: 1.5; word-break: break-all; }
  .ok { color: #0a6b2d; font-weight: bold; }
</style>
</head>
<body>
<p>Ketuk tombol di bawah, lalu pilih gambar/video dari HP.
Kalau nama file muncul di sini, jalur upload dari HP berfungsi.</p>
<input id="pilih" type="file" accept="image/*,video/*" multiple>
<div id="hasil">Belum ada file terpilih.</div>
<script>
  document.getElementById('pilih').addEventListener('change', function (e) {
    var files = e.target.files;
    var hasil = document.getElementById('hasil');
    if (!files || files.length === 0) {
      hasil.textContent = 'Belum ada file terpilih.';
      return;
    }
    var lines = ['<span class="ok">' + files.length + ' file terpilih:</span>'];
    for (var i = 0; i < files.length; i++) {
      lines.push((i + 1) + '. ' + files[i].name + ' (' + files[i].size + ' byte)');
    }
    hasil.innerHTML = lines.join('<br>');
  });
</script>
</body>
</html>
"""
