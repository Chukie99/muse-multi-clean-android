package com.museai.container

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.Display
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.museai.container.ui.AccountFilter
import com.museai.container.ui.AccountStatus
import com.museai.container.ui.AccountSwitcherScreen
import com.museai.container.ui.AddAccountSheet
import com.museai.container.ui.CardSoundEffects
import com.museai.container.ui.DailyActivityPoint
import com.museai.container.ui.GroupRoomPage
import com.museai.container.ui.TeamMessage
import com.museai.container.ui.TeamRoomPage
import com.museai.container.ui.HomeTab
import com.museai.container.ui.HomeTelemetry
import com.museai.container.ui.MuseAccount
import com.museai.container.ui.MuseUsageQuota
import com.museai.container.ui.MuseVaultTheme
import com.museai.container.ui.WebViewWorkspaceScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    private lateinit var accountRepository: AccountRepository
    private lateinit var telemetryCollector: TelemetryCollector
    private lateinit var backgroundWebViewHost: FrameLayout
    private lateinit var groupRoom: GroupRoom
    private val webViewManager = MuseWebViewManager()

    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null
    private var pendingAvatarAccountId: String? = null

    private val avatarPickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        val targetId = pendingAvatarAccountId
        pendingAvatarAccountId = null
        if (targetId == null || uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val savedPath = withContext(Dispatchers.IO) {
                accountRepository.saveAvatarImage(targetId, uri)
            }
            if (savedPath != null) {
                updateAccountField(targetId) { it.copy(avatarPath = savedPath) }
                Toast.makeText(this@MainActivity, "Avatar diperbarui", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this@MainActivity, "Gagal memuat gambar", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val config = pendingWgConfig
        pendingWgConfig = null
        if (result.resultCode == RESULT_OK && config != null) {
            WgManager.start(this, config) { msg ->
                if (WgManager.isUp) {
                    ProxyManager.applyForAccount(this, accounts.firstOrNull { it.id == activeAccountId }, wgUp = true) {
                        evaluateKillSwitch(forceRegionCheck = true)
                    }
                } else {
                    evaluateKillSwitch()
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        } else {
            evaluateKillSwitch()
            Toast.makeText(this, "Izin VPN ditolak, VPN cepat tidak nyala.", Toast.LENGTH_LONG).show()
        }
    }

    private val protonLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val config = result.data?.getStringExtra("config")
        if (result.resultCode == RESULT_OK && !config.isNullOrBlank()) {
            startWgVpn(config)
        }
    }

    private fun startWgVpn(config: String) {
        val prepareIntent = android.net.VpnService.prepare(this)
        if (prepareIntent != null) {
            pendingWgConfig = config
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            WgManager.start(this, config) { msg ->
                if (WgManager.isUp) {
                    ProxyManager.applyForAccount(this, accounts.firstOrNull { it.id == activeAccountId }, wgUp = true) {
                        evaluateKillSwitch(forceRegionCheck = true)
                    }
                } else {
                    evaluateKillSwitch()
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** VPN baru nyala: cek negara IP otomatis, region halaman mengikuti. */
    private fun refreshRegionFromIp(account: MuseAccount? = null, timeoutMs: Int = 12000, done: ((Boolean) -> Unit)? = null) {
        val before = RegionStore.current(this)
        IpChecker.check(this, account, timeoutMs) { result ->
            val success = result.startsWith("IP:")
            val after = RegionStore.current(this)
            if (success && after != null) {
                webViewManager.applyRegionToAll(this, profileChanged = before != after)
                Toast.makeText(this, "Region halaman: ${after.label}", Toast.LENGTH_LONG).show()
            }
            done?.invoke(success)
        }
    }

    // ---- KILL SWITCH (v39) ----
    // Akun terkunci di dashboard saja tidak cukup: WebView hangat tetap
    // jalan di belakang layar dan polling-nya bisa bocor IP asli begitu
    // VPN mati. Jalur tidak aman -> semua WebView akun dibekukan.
    // Cair hanya sesudah jalur aman DAN region IP terverifikasi ulang.
    private fun validProxyRoute(account: MuseAccount): Boolean =
        account.proxyEnabled &&
            account.proxyScheme.lowercase() in listOf("http", "socks5") &&
            account.proxyHost.isNotBlank() &&
            account.proxyPort in 1..65535

    private fun routeSafe(): Boolean {
        if (WgManager.isUp) return true
        val rule = ProxyManager.activeProxyRule
        return accounts.any { account ->
            validProxyRoute(account) &&
                rule == "${account.proxyScheme.lowercase()}://${account.proxyHost.trim()}:${account.proxyPort}"
        }
    }

    private fun evaluateKillSwitch(forceRegionCheck: Boolean = false) {
        if (!routeSafe()) {
            val wasFrozen = MuseWebViewManager.frozen
            webViewManager.freezeAll(
                if (WgManager.isUp) "proxy tidak valid" else "VPN/proxy mati"
            )
            if (!wasFrozen && activeAccountId != null) {
                Toast.makeText(
                    this,
                    "VPN/proxy mati: akun dibekukan, halaman latar berhenti biar IP asli tidak bocor.",
                    Toast.LENGTH_LONG
                ).show()
                returnToHome()
            }
            return
        }
        if (!MuseWebViewManager.frozen) return
        val now = SystemClock.elapsedRealtime()
        if (thawCheckPending) return
        if (!forceRegionCheck && now - lastThawAttemptMs < 15_000L) return
        thawCheckPending = true
        lastThawAttemptMs = now
        val account = accounts.firstOrNull { it.id == activeAccountId }
            ?: accounts.firstOrNull { validProxyRoute(it) }
        refreshRegionFromIp(account) { success ->
            thawCheckPending = false
            if (success && routeSafe()) {
                webViewManager.thawAll()
                Toast.makeText(
                    this,
                    "Region terverifikasi, akun dicairkan.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = pendingFileCallback
        pendingFileCallback = null
        if (callback == null) return@registerForActivityResult

        val data = result.data
        val uris = parseFileChooserResult(result.resultCode, data)
        // Hasil pilih file WAJIB terlihat, jangan diam: sukses tampilkan
        // nama/jumlah file, batal/gagal tampilkan alasannya.
        if (!uris.isNullOrEmpty()) {
            val names = uris.map { displayNameForUri(it) }
            val message = if (names.size == 1) {
                "File terpilih: ${names.first()}"
            } else {
                "${names.size} file terpilih: ${names.joinToString(", ")}"
            }
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        } else if (result.resultCode != Activity.RESULT_OK) {
            Toast.makeText(this, "Pilih file dibatalkan", Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(
                this,
                "Gagal memilih file, tidak ada file yang diterima. Coba lagi.",
                Toast.LENGTH_LONG
            ).show()
        }
        callback.onReceiveValue(uris)
    }

    private fun displayNameForUri(uri: Uri): String {
        val queried = runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) cursor.getString(idx) else null
                    } else null
                }
        }.getOrNull()
        return queried?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: uri.toString()
    }

    private var accounts by mutableStateOf<List<MuseAccount>>(emptyList())
    private var selectedHomeTab by mutableStateOf(HomeTab.ACCOUNTS)
    private var selectedFilter by mutableStateOf(AccountFilter.ALL)
    private var activeAccountId by mutableStateOf<String?>(null)
    private var showAddSheet by mutableStateOf(false)
    private var pendingWgConfig: String? = null
    // Grup Tim lokal (v40): pesan, peserta terpilih, status giliran
    private var teamMessages by mutableStateOf<List<TeamMessage>>(emptyList())
    private var teamSelectedIds by mutableStateOf<Set<String>>(emptySet())
    private var teamRunning by mutableStateOf(false)
    private var teamStatus by mutableStateOf("")
    private var teamJob: Job? = null
    private var teamMessageSeq = 0L
    private var thawCheckPending = false
    private var lastThawAttemptMs = 0L
    private var telemetry by mutableStateOf(HomeTelemetry())
    private var dailyActivity by mutableStateOf<List<DailyActivityPoint>>(emptyList())
    private var cookieAccountIds by mutableStateOf<Set<String>>(emptySet())
    private var warmAccountIds by mutableStateOf<Set<String>>(emptySet())
    private var webViewRenderEpoch by mutableIntStateOf(0)
    private var sessionStartElapsedMs: Long = 0L
    private var lastHomeBackPressedMs: Long = 0L
    private var lastUpdateCheckElapsedMs: Long = 0L
    private lateinit var spaceWebViewBridge: SpaceWebViewBridge

    private var installedVersion by mutableStateOf("1.3.3")
    private var availableUpdate by mutableStateOf<AppUpdateInfo?>(null)
    private var showUpdateDialog by mutableStateOf(false)
    private var isCheckingUpdate by mutableStateOf(false)
    private var updateStatusMessage by mutableStateOf<String?>(null)
    private var isDownloadingUpdate by mutableStateOf(false)
    private var downloadProgress by mutableIntStateOf(0)
    private var downloadError by mutableStateOf<String?>(null)
    private var downloadedApkFile by mutableStateOf<File?>(null)
    private var cardSoundEnabled by mutableStateOf(true)
    private var hasUndoRestore by mutableStateOf(false)
    private var backgroundMonitorEnabled by mutableStateOf(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableHighRefreshRate()
        configureSystemBars(isHome = true)

        accountRepository = AccountRepository(this)
        telemetryCollector = TelemetryCollector(this)
        backgroundWebViewHost = object : FrameLayout(this) {
            override fun dispatchTouchEvent(ev: android.view.MotionEvent?): Boolean = false
        }.apply {
            isClickable = false
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        spaceWebViewBridge = SpaceWebViewBridge(::prepareAccountWebViewForSpace)
        groupRoom = GroupRoom(
            scope = lifecycleScope,
            spaceClient = CloudflareSpaceClient(this),
            webBridge = spaceWebViewBridge,
            onAccountTurnFinished = { accountId ->
                webViewManager.resetUnreadBaseline(accountId)
            }
        )
        accounts = accountRepository.loadAccounts()
        teamSelectedIds = accounts.map { it.id }.toSet()
        WgManager.onStateChanged = { evaluateKillSwitch(forceRegionCheck = true) }
        if (!routeSafe()) {
            webViewManager.freezeAll("VPN/proxy belum nyala")
        }
        lifecycleScope.launch {
            while (true) {
                delay(2000L)
                evaluateKillSwitch()
            }
        }
        dailyActivity = accountRepository.loadRecentDailyActivity()
        installedVersion = GitHubUpdateManager.getInstalledVersionName(this)
        val appPrefs = getSharedPreferences("muse_app_prefs", MODE_PRIVATE)
        cardSoundEnabled = appPrefs.getBoolean("card_sound_enabled", true)
        backgroundMonitorEnabled = appPrefs.getBoolean("bg_monitor_enabled", false)
        CardSoundEffects.enabled = cardSoundEnabled
        MuseNotificationHelper.ensureChannels(this)
        requestNotificationPermissionIfNeeded()
        handleNotificationIntent(intent)
        hasUndoRestore = BackupManager.hasUndo(this)
        checkForAppUpdate(manual = false)

        if (!webViewManager.isMultiProfileSupported) {
            Toast.makeText(
                this,
                "WebView perangkat tidak mendukung Multi-Profile terisolasi.",
                Toast.LENGTH_LONG
            ).show()
        }

        setContent {
            MuseVaultTheme {
                val activeAccount = accounts.firstOrNull { it.id == activeAccountId }

                LaunchedEffect(activeAccountId, selectedHomeTab) {
                    configureSystemBars(isHome = activeAccountId == null, homeTab = selectedHomeTab)
                    if (activeAccountId == null) {
                        val isTelemetryTab = selectedHomeTab == HomeTab.MONITOR
                        refreshTelemetry(probeNetwork = telemetry.museOnline == null, checkCookies = true)
                        if (selectedHomeTab == HomeTab.GROUP_ROOM) {
                            refreshGroupRoom()
                            // CLEAN BUILD: group Space server disabled, no agent warm-up.
                        }
                        if (isTelemetryTab) {
                            while (activeAccountId == null && selectedHomeTab == HomeTab.MONITOR) {
                                delay(5000L)
                                refreshTelemetry(probeNetwork = false, checkCookies = false)
                            }
                        }
                    }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    // Full-size 1%-alpha host behind opaque Home UI keeps Chromium compositing & SSE streams awake at full speed
                    AndroidView(
                        factory = { backgroundWebViewHost },
                        modifier = Modifier
                            .fillMaxSize()
                            .alpha(0.01f)
                    )

                    if (activeAccount == null) {
                    BackHandler {
                        when {
                            showAddSheet -> showAddSheet = false
                            selectedHomeTab == HomeTab.GROUP_ROOM && groupRoom.replyingTo != null -> {
                                groupRoom.clearReplyTarget()
                            }
                            selectedHomeTab == HomeTab.GROUP_ROOM && groupRoom.activeMentionQuery() != null -> {
                                groupRoom.dismissMentionQuery()
                            }
                            selectedHomeTab != HomeTab.ACCOUNTS -> {
                                selectedHomeTab = HomeTab.ACCOUNTS
                            }
                            groupRoom.activeDispatchAccountIds.isNotEmpty() -> {
                                Toast.makeText(
                                    this@MainActivity,
                                    "Berjalan di latar agar balasan Muse tetap masuk",
                                    Toast.LENGTH_SHORT
                                ).show()
                                moveTaskToBack(true)
                            }
                            else -> {
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastHomeBackPressedMs <= 2000L) {
                                    moveTaskToBack(true)
                                } else {
                                    lastHomeBackPressedMs = now
                                    Toast.makeText(
                                        this@MainActivity,
                                        "Tekan kembali sekali lagi untuk keluar",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        }
                    }

                    AccountSwitcherScreen(
                        accounts = accounts,
                        groupRoomContent = {
                            TeamRoomPage(
                                accounts = accounts,
                                messages = teamMessages,
                                selectedIds = teamSelectedIds,
                                running = teamRunning,
                                statusText = teamStatus,
                                onToggleParticipant = { target ->
                                    teamSelectedIds = if (target.id in teamSelectedIds) {
                                        teamSelectedIds - target.id
                                    } else {
                                        teamSelectedIds + target.id
                                    }
                                },
                                onRoleChange = { target, role ->
                                    updateAccountField(target.id) { it.copy(teamRole = role) }
                                    Toast.makeText(
                                        this@MainActivity,
                                        "Peran ${target.label}: ${role.ifBlank { "dikosongkan" }}",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                },
                                onSendTask = { task -> runTeamTask(task) },
                                onStop = { stopTeamTask() },
                                onClearMessages = {
                                    teamMessages = emptyList()
                                    teamStatus = ""
                                }
                            )
                        },
                        selectedHomeTab = selectedHomeTab,
                        selectedFilter = selectedFilter,
                        telemetry = telemetry,
                        warmAccountIds = warmAccountIds,
                        cookieAccountIds = cookieAccountIds,
                        onHomeTabSelected = { selectedHomeTab = it },
                        onFilterSelected = { selectedFilter = it },
                        onRefreshTelemetry = { refreshTelemetry(probeNetwork = true, checkCookies = true) },
                        onOpenAccount = { target -> openAccount(target) },
                        onAddAccountClick = { showAddSheet = true },
                        onRenameAccount = { target, newLabel -> renameAccount(target, newLabel) },
                        onPickPixelAvatar = { target, idx ->
                            updateAccountField(target.id) { it.copy(pixelAvatarIndex = idx) }
                        },
                        onUpdateProxy = { target, enabled, scheme, country, host, port, username, password ->
                            updateAccountProxy(target, enabled, scheme, country, host, port, username, password)
                        },
                        onBroadcast = { prompt, targets -> runBroadcast(prompt, targets) },
                        onCheckIp = { account, callback ->
                            val before = RegionStore.current(this@MainActivity)
                            IpChecker.check(this@MainActivity, account) { result ->
                                val after = RegionStore.current(this@MainActivity)
                                if (result.startsWith("IP:") && after != null) {
                                    webViewManager.applyRegionToAll(this@MainActivity, profileChanged = before != after)
                                    if (routeSafe() && MuseWebViewManager.frozen) {
                                        webViewManager.thawAll()
                                    }
                                }
                                callback(result)
                            }
                        },
                        onWgStart = { config -> if (config == "__proton_login__") protonLauncher.launch(Intent(this@MainActivity, ProtonActivity::class.java)) else startWgVpn(config) },
                        onWgStop = {
                            webViewManager.freezeAll("VPN dimatikan")
                            WgManager.stop(this@MainActivity) { msg ->
                                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                            }
                        },
                        onPickAvatarPhoto = { target ->
                            pendingAvatarAccountId = target.id
                            avatarPickerLauncher.launch("image/*")
                        },
                        onUpdateAvatarStyle = { target, accentId, iconId, clearPhoto ->
                            if (clearPhoto) {
                                accountRepository.deleteAvatarImage(target.avatarPath)
                            }
                            updateAccountField(target.id) {
                                it.copy(
                                    accentId = accentId,
                                    avatarIconId = iconId,
                                    avatarPath = if (clearPhoto) null else it.avatarPath
                                )
                            }
                        },
                        onResetSession = { target -> resetAccountSession(target) },
                        onDeleteAccount = { target -> deleteAccount(target) },
                        onCloseWarmTab = { target -> closeWarmTab(target) },
                        onCloseAllWarmTabs = { closeAllWarmTabs() },
                        onSyncAccountQuota = { target ->
                            val synced = webViewManager.syncAccountUsageById(target.id)
                            if (!synced) {
                                openAccount(target)
                            }
                        },
                        installedVersion = installedVersion,
                        availableUpdate = availableUpdate,
                        showUpdateDialog = showUpdateDialog,
                        isCheckingUpdate = isCheckingUpdate,
                        updateStatusMessage = updateStatusMessage,
                        isDownloadingUpdate = isDownloadingUpdate,
                        downloadProgress = downloadProgress,
                        downloadError = downloadError,
                        hasDownloadedApk = downloadedApkFile?.exists() == true,
                        cardSoundEnabled = cardSoundEnabled,
                        backgroundMonitorEnabled = backgroundMonitorEnabled,
                        onCheckUpdateClick = { checkForAppUpdate(manual = true) },
                        onOpenUpdateDialog = { showUpdateDialog = true },
                        onDismissUpdateDialog = {
                            if (!isDownloadingUpdate) showUpdateDialog = false
                        },
                        onStartUpdateDownload = { startOrInstallUpdate() },
                        onToggleCardSound = { enabled ->
                            cardSoundEnabled = enabled
                            CardSoundEffects.enabled = enabled
                            getSharedPreferences("muse_app_prefs", MODE_PRIVATE)
                                .edit().putBoolean("card_sound_enabled", enabled).apply()
                        },
                        onSkipUpdateVersion = {
                            availableUpdate?.let { info ->
                                getSharedPreferences("muse_app_prefs", MODE_PRIVATE).edit()
                                    .putString("skipped_update_version", info.latestVersion).apply()
                                Toast.makeText(this@MainActivity, "Versi ${info.latestVersion} dilewati", Toast.LENGTH_SHORT).show()
                            }
                            showUpdateDialog = false
                            availableUpdate = null
                        },
                        onExportBackup = { password, uri, callback ->
                            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                val msg = runCatching { BackupManager.exportEncrypted(this@MainActivity, accounts, password, uri) }
                                    .getOrElse { "Gagal buat backup: ${it.message}" }
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                    callback(msg); Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                                }
                            }
                        },
                        onImportBackup = { password, uri, callback ->
                            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                val result = runCatching { BackupManager.importEncrypted(this@MainActivity, password, uri) }
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                    result.onSuccess { (msg, restored) ->
                                        accounts = restored
                                        teamSelectedIds = restored.map { it.id }.toSet()
                                        hasUndoRestore = BackupManager.hasUndo(this@MainActivity)
                                        evaluateKillSwitch(forceRegionCheck = true)
                                        callback(msg); Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                                    }.onFailure { err ->
                                        val msg = err.message ?: "Restore gagal, data lama tidak berubah"
                                        callback(msg); Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                        },
                        onUndoRestore = { callback ->
                            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                val result = runCatching { BackupManager.undoLastRestore(this@MainActivity) }
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                    result.onSuccess { (msg, restored) ->
                                        accounts = restored
                                        teamSelectedIds = restored.map { it.id }.toSet()
                                        hasUndoRestore = BackupManager.hasUndo(this@MainActivity)
                                        callback(msg); Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                                    }.onFailure { err ->
                                        val msg = err.message ?: "Gagal membatalkan restore"
                                        callback(msg); Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                        },
                        hasUndoRestore = hasUndoRestore,
                        onToggleBackgroundMonitor = { enabled ->
                            backgroundMonitorEnabled = enabled
                            getSharedPreferences("muse_app_prefs", MODE_PRIVATE)
                                .edit().putBoolean("bg_monitor_enabled", enabled).apply()
                            if (!enabled) {
                                webViewManager.pauseOtherWebViews(exceptId = activeAccountId)
                            } else {
                                webViewManager.resumeAllWarmWebViews()
                            }
                        }
                    )

                    if (showAddSheet) {
                        AddAccountSheet(
                            suggestedLabel = accountRepository.nextSuggestedLabel(accounts),
                            onDismiss = { showAddSheet = false },
                            onCreateAndOpen = { label, accentId, iconId ->
                                showAddSheet = false
                                createAndOpenAccount(label, accentId, iconId)
                            }
                        )
                    }
                } else {
                    WebViewWorkspaceScreen(
                        activeAccount = activeAccount,
                        allAccounts = accounts,
                        renderEpoch = webViewRenderEpoch,
                        webViewFactory = { context, account, onProgressChanged ->
                            webViewManager.setAccountEventCallbacks(
                                accountId = account.id,
                                onIdentityDetected = { name ->
                                    updateAccountField(account.id) { it.copy(detectedName = name) }
                                },
                                onSessionStatus = { vmState, vmName, expired ->
                                    updateAccountField(account.id) {
                                        it.copy(
                                            vmState = vmState ?: it.vmState,
                                            vmName = vmName ?: it.vmName,
                                            sessionExpired = expired
                                        )
                                    }
                                },
                                onIncomingMessage = { _ ->
                                    val isForegroundAccount = activeAccountId == account.id
                                    if (!isForegroundAccount && !groupRoom.shouldSuppressUnread(account.id)) {
                                        // Show in-app message icon badge only (no OS status-bar notification)
                                        updateAccountField(account.id) { it.copy(unreadCount = it.unreadCount + 1) }
                                    }
                                },
                                onApprovalsUpdated = { count ->
                                    updateAccountField(account.id) { it.copy(pendingApprovalsCount = count) }
                                },
                                onScheduledTasksUpdated = { tasks ->
                                    updateAccountField(account.id) { it.copy(scheduledTasks = tasks) }
                                },
                                onWorkingChanged = { working ->
                                    updateAccountField(account.id) { it.copy(isWorking = working) }
                                }
                            )
                            webViewManager.getOrCreateWebView(
                                context = context,
                                account = account,
                                onProgressChanged = onProgressChanged,
                                onUsageCaptured = { captured, isManual ->
                                    handleUsageCaptured(account.id, captured, showToast = isManual)
                                },
                                onUsageSyncFailed = {
                                    Toast.makeText(
                                        this@MainActivity,
                                        "Pastikan akun sudah login di muse.ai untuk sync kuota.",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                },
                                onRendererGone = {
                                    warmAccountIds = webViewManager.warmAccountIds
                                    if (activeAccountId == account.id) {
                                        webViewRenderEpoch++
                                    }
                                },
                                onShowFileChooser = ::launchFileChooser
                            ).also {
                                warmAccountIds = webViewManager.warmAccountIds
                            }
                        },
                        onBackToAccounts = { returnToHome() },
                        onTestDownload = { webViewManager.testSaveToDownloads(this@MainActivity) },
                        onTestHttpsDownload = { webViewManager.testHttpsDownload(this@MainActivity, activeAccountId ?: "") },
                        onTestRegion = { webViewManager.testRegionPage(this@MainActivity, activeAccountId ?: "") },
                        onShowFileChooser = ::launchFileChooser,
                        onOpenGroupRoom = {
                            selectedHomeTab = HomeTab.GROUP_ROOM
                            returnToHome()
                        },
                        onSwitchAccount = { nextAccount -> openAccount(nextAccount) },
                        onSyncUsage = { webView ->
                            webViewManager.scanUsageNow(webView)
                        },
                        onWebAction = { testId ->
                            webViewManager.triggerWebAction(activeAccount.id, testId)
                        },
                        vpnUp = WgManager.isUp,
                        onWebViewDetached = { detachedAccountId ->
                            if (backgroundMonitorEnabled) {
                                webViewManager.attachToBackgroundHost(detachedAccountId, backgroundWebViewHost)
                            } else {
                                webViewManager.pauseOtherWebViews(exceptId = activeAccountId)
                            }
                        }
                    )
                }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        evaluateKillSwitch()
        val currentId = activeAccountId
        if (!MuseWebViewManager.frozen) {
            webViewManager.resumeAllWarmWebViews()
        }
        if (groupRoom.activeDispatchAccountIds.isNotEmpty()) {
            webViewManager.nudgeWarmWebViews(groupRoom.activeDispatchAccountIds)
            groupRoom.refreshNow()
        }
        if (currentId != null) {
            if (sessionStartElapsedMs == 0L) {
                sessionStartElapsedMs = SystemClock.elapsedRealtime()
            }
            webViewManager.resumeActiveWebView(currentId)
        } else {
            refreshTelemetry(probeNetwork = false, checkCookies = true)
            if (SystemClock.elapsedRealtime() - lastUpdateCheckElapsedMs >= 30L * 60L * 1000L) {
                checkForAppUpdate(manual = false)
            }
        }
    }

    override fun onPause() {
        flushActiveSessionDuration()
        webViewManager.flushAllCookies()
        // Keep active Muse Space dispatch WebViews running across brief minimizes,
        // kecuali kill switch beku / jalur tidak aman: semua berhenti.
        if (MuseWebViewManager.frozen || !routeSafe()) {
            evaluateKillSwitch()
            webViewManager.pauseAllWebViews()
        } else {
            webViewManager.pauseAllWebViews(exceptIds = groupRoom.activeDispatchAccountIds)
        }
        super.onPause()
    }

    private fun refreshGroupRoom() {
        val cookies = webViewManager.accountsWithCookies(accounts.map { it.id })
        cookieAccountIds = cookies
        groupRoom.syncAccounts(accounts, cookies)
    }

    private fun warmGroupRoomAgents() {
        if (MuseWebViewManager.frozen || !routeSafe()) {
            evaluateKillSwitch()
            return
        }
        val toWarm = groupRoom.members.filter { it.hasSavedCookie }.take(6)
        toWarm.forEach { groupRoom.markUnreadSuppressed(it.account.id, 10_000L) }
        lifecycleScope.launch {
            spaceWebViewBridge.warmAccounts(toWarm)
            toWarm.forEach {
                groupRoom.markUnreadSuppressed(it.account.id, 4_000L)
                webViewManager.resetUnreadBaseline(it.account.id)
            }
            warmAccountIds = webViewManager.warmAccountIds
        }
    }

    private fun warmGroupRoomAgent(account: MuseAccount) {
        if (MuseWebViewManager.frozen || !entryAllowed(account)) {
            evaluateKillSwitch()
            Toast.makeText(this, "Akun dibekukan: nyalakan VPN/proxy aman dulu.", Toast.LENGTH_LONG).show()
            return
        }
        val member = groupRoom.members.firstOrNull { it.account.id == account.id } ?: return
        if (!member.hasSavedCookie) return
        groupRoom.markUnreadSuppressed(member.account.id, 10_000L)
        lifecycleScope.launch {
            spaceWebViewBridge.warmAccounts(listOf(member))
            groupRoom.markUnreadSuppressed(member.account.id, 4_000L)
            webViewManager.resetUnreadBaseline(member.account.id)
            warmAccountIds = webViewManager.warmAccountIds
        }
    }

    private fun runBroadcast(prompt: String, targets: List<MuseAccount>) {
        if (prompt.isBlank() || targets.isEmpty()) return
        if (targets.any { !entryAllowed(it) }) {
            Toast.makeText(
                this,
                "Broadcast ditahan: ada akun tanpa VPN/proxy aman. Nyalakan VPN dulu.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        Toast.makeText(this, "Broadcast mulai ke ${targets.size} akun...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            if (MuseWebViewManager.frozen) {
                // Proxy target pertama dipasang dulu supaya jalur terbukti aman,
                // lalu tunggu region terverifikasi + cair sebelum kirim.
                ProxyManager.applyForAccount(this@MainActivity, targets.first(), wgUp = WgManager.isUp)
                evaluateKillSwitch(forceRegionCheck = true)
                var waitedMs = 0L
                while (MuseWebViewManager.frozen && waitedMs < 20_000L) {
                    delay(500L)
                    waitedMs += 500L
                }
                if (MuseWebViewManager.frozen) {
                    Toast.makeText(
                        this@MainActivity,
                        "Broadcast batal: akun masih dibekukan, region belum terverifikasi.",
                        Toast.LENGTH_LONG
                    ).show()
                    return@launch
                }
            }
            var ok = 0
            val failed = mutableListOf<String>()
            for (target in targets) {
                // Proxy mengikuti akun tujuan sebelum WebView-nya dibangunkan
                val proxyStatus = ProxyManager.applyForAccount(this@MainActivity, target, wgUp = WgManager.isUp)
                val result = spaceWebViewBridge.broadcastPrompt(target, prompt) { progress ->
                    Toast.makeText(this@MainActivity, progress, Toast.LENGTH_SHORT).show()
                }
                if (result.isSuccess) ok++ else failed += target.label
                warmAccountIds = webViewManager.warmAccountIds
                delay(1500)
            }
            // Kembalikan proxy ke akun yang sedang dibuka sesudah broadcast,
            // jangan tinggalkan proxy akun tujuan terakhir (halaman macet 0%).
            accounts.firstOrNull { it.id == activeAccountId }?.let {
                ProxyManager.applyForAccount(this@MainActivity, it, wgUp = WgManager.isUp)
            }
            val msg = if (failed.isEmpty()) {
                "Broadcast terkirim ke $ok akun."
            } else {
                "Broadcast terkirim ke $ok akun. Gagal: ${failed.joinToString(", ")}. Cek login akun itu."
            }
            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun addTeamMessage(accountId: String?, label: String, role: String, text: String, isError: Boolean = false) {
        teamMessages = teamMessages + TeamMessage(
            id = ++teamMessageSeq,
            accountId = accountId,
            senderLabel = label,
            role = role,
            text = text,
            isError = isError
        )
    }

    private fun stopTeamTask() {
        teamJob?.cancel()
        teamJob = null
        teamRunning = false
        teamStatus = "Tim dihentikan."
    }

    /**
     * Grup Tim lokal: tugas diteruskan bergantian ke peserta terpilih.
     * Tiap akun menerima konteks peran + jawaban peserta sebelumnya.
     * Semua jalan di HP ini, tanpa server luar. Gate VPN/beku dihormati.
     */
    private fun runTeamTask(task: String) {
        if (teamRunning) return
        val participants = accounts.filter { it.id in teamSelectedIds }
        if (participants.isEmpty()) {
            Toast.makeText(this, "Centang dulu peserta timnya.", Toast.LENGTH_LONG).show()
            return
        }
        if (participants.any { !entryAllowed(it) }) {
            Toast.makeText(
                this,
                "Grup Tim ditahan: ada akun tanpa VPN/proxy aman. Nyalakan VPN dulu.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        addTeamMessage(null, "Bos", "", task)
        teamRunning = true
        teamStatus = "Tim mulai kerja..."
        teamJob = lifecycleScope.launch {
            try {
                if (MuseWebViewManager.frozen) {
                    ProxyManager.applyForAccount(this@MainActivity, participants.first(), wgUp = WgManager.isUp)
                    evaluateKillSwitch(forceRegionCheck = true)
                    var waitedMs = 0L
                    while (MuseWebViewManager.frozen && waitedMs < 20_000L) {
                        delay(500L)
                        waitedMs += 500L
                    }
                    if (MuseWebViewManager.frozen) {
                        addTeamMessage(null, "Sistem", "", "Tim batal: akun masih dibekukan, region belum terverifikasi. Nyalakan VPN lalu coba lagi.", isError = true)
                        return@launch
                    }
                }
                val roster = participants.joinToString("\n") {
                    "- ${it.label}: ${it.teamRole.ifBlank { "anggota tim" }}"
                }
                val previousAnswers = mutableListOf<String>()
                for (member in participants) {
                    if (!routeSafe()) {
                        addTeamMessage(null, "Sistem", "", "Tim berhenti: VPN/proxy mati di tengah jalan, akun dibekukan.", isError = true)
                        break
                    }
                    val role = member.teamRole.ifBlank { "anggota tim" }
                    teamStatus = "Giliran ${member.label} ($role)..."
                    val contextBlock = if (previousAnswers.isEmpty()) {
                        "Kamu peserta pertama yang kerja."
                    } else {
                        "Hasil kerja peserta sebelumnya:\n" + previousAnswers.joinToString("\n\n")
                    }
                    val prompt = """
                        Kamu anggota tim kerja lokal. Peranmu: $role. Namamu di tim: ${member.label}.
                        Susunan tim:
                        $roster

                        Tugas dari bos:
                        $task

                        $contextBlock

                        Kerjakan bagian sesuai peranmu ($role) saja, jangan ambil jobdesk peran lain.
                        Jawab langsung hasil kerjamu dalam Bahasa Indonesia, jelas dan bisa dipakai peserta berikutnya.
                    """.trimIndent()
                    ProxyManager.applyForAccount(this@MainActivity, member, wgUp = WgManager.isUp)
                    val result = spaceWebViewBridge.dispatchTeamTurn(member, prompt) { progress ->
                        teamStatus = progress
                    }
                    result.fold(
                        onSuccess = { reply ->
                            addTeamMessage(member.id, member.label, role, reply)
                            previousAnswers += "[${member.label} - $role]\n$reply"
                        },
                        onFailure = { error ->
                            if (error is kotlinx.coroutines.CancellationException) throw error
                            addTeamMessage(
                                member.id, member.label, role,
                                error.message ?: "Gagal menjawab.",
                                isError = true
                            )
                        }
                    )
                    warmAccountIds = webViewManager.warmAccountIds
                    delay(1200L)
                }
                teamStatus = "Tim selesai. Lo bisa kirim tugas lanjutan."
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                teamStatus = "Tim dihentikan."
                throw cancelled
            } finally {
                teamRunning = false
                teamJob = null
                accounts.firstOrNull { it.id == activeAccountId }?.let {
                    ProxyManager.applyForAccount(this@MainActivity, it, wgUp = WgManager.isUp)
                }
            }
        }
    }

    private fun prepareAccountWebViewForSpace(account: MuseAccount): android.webkit.WebView {
        webViewManager.setAccountEventCallbacks(
            accountId = account.id,
            onIdentityDetected = { name ->
                updateAccountField(account.id) { it.copy(detectedName = name) }
            },
            onSessionStatus = { vmState, vmName, expired ->
                updateAccountField(account.id) {
                    it.copy(
                        vmState = vmState ?: it.vmState,
                        vmName = vmName ?: it.vmName,
                        sessionExpired = expired
                    )
                }
            },
            onIncomingMessage = { _ ->
                if (activeAccountId != account.id && !groupRoom.shouldSuppressUnread(account.id)) {
                    updateAccountField(account.id) { it.copy(unreadCount = it.unreadCount + 1) }
                }
            },
            onApprovalsUpdated = { count ->
                updateAccountField(account.id) { it.copy(pendingApprovalsCount = count) }
            },
            onScheduledTasksUpdated = { tasks ->
                updateAccountField(account.id) { it.copy(scheduledTasks = tasks) }
            },
            onWorkingChanged = { working ->
                updateAccountField(account.id) { it.copy(isWorking = working) }
            }
        )

        val webView = webViewManager.getOrCreateWebView(
            context = this,
            account = account,
            onProgressChanged = {},
            onUsageCaptured = { captured, isManual ->
                handleUsageCaptured(account.id, captured, showToast = isManual)
            },
            onUsageSyncFailed = {},
            onRendererGone = {
                warmAccountIds = webViewManager.warmAccountIds
            },
            onShowFileChooser = ::launchFileChooser,
            forBackground = activeAccountId != account.id
        )
        warmAccountIds = webViewManager.warmAccountIds

        if (activeAccountId != account.id) {
            webViewManager.attachToBackgroundHost(account.id, backgroundWebViewHost)
        }
        if (!MuseWebViewManager.frozen) {
            webView.resumeTimers()
            webView.onResume()
            if (webView.url.isNullOrBlank() || webView.url == "about:blank") {
                webView.loadUrl(webViewManager.getSavedOrDefaultUrl(this, account))
            }
        }
        return webView
    }

    private fun refreshTelemetry(probeNetwork: Boolean, checkCookies: Boolean = true) {
        lifecycleScope.launch {
            warmAccountIds = webViewManager.warmAccountIds
            val detectedCookies = if (checkCookies) {
                webViewManager.accountsWithCookies(accounts.map { it.id }).also {
                    cookieAccountIds = it
                }
            } else {
                cookieAccountIds
            }
            groupRoom.syncAccounts(accounts, detectedCookies)
            if (checkCookies) {
                dailyActivity = accountRepository.loadRecentDailyActivity()
            }

            val snapshot = withContext(Dispatchers.IO) {
                telemetryCollector.collectLocalSnapshot(
                    multiProfileSupported = webViewManager.isMultiProfileSupported,
                    warmWebViewCount = webViewManager.warmCount,
                    cookieProfileCount = detectedCookies.size,
                    previous = telemetry
                )
            }
            telemetry = if (probeNetwork) snapshot.copy(isProbing = true) else snapshot

            if (probeNetwork) {
                telemetry = telemetryCollector.probeMuseEndpoint(telemetry)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun enableHighRefreshRate() {
        runCatching {
            val currentDisplay: Display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display ?: windowManager.defaultDisplay
            } else {
                windowManager.defaultDisplay
            } ?: return

            val currentMode = currentDisplay.mode ?: return
            val bestMode = currentDisplay.supportedModes
                .filter {
                    it.physicalWidth == currentMode.physicalWidth &&
                        it.physicalHeight == currentMode.physicalHeight
                }
                .maxByOrNull { it.refreshRate }
                ?: return

            if (bestMode.modeId != currentMode.modeId) {
                window.attributes = window.attributes.apply {
                    preferredDisplayModeId = bestMode.modeId
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun configureSystemBars(isHome: Boolean, homeTab: HomeTab = HomeTab.ACCOUNTS) {
        if (isHome) {
            window.statusBarColor = 0xFFF4F6FA.toInt()
            window.navigationBarColor = 0xFFFFFFFF.toInt()
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = true
                isAppearanceLightNavigationBars = true
            }
        } else {
            val obsidian = 0xFF0B0D0F.toInt()
            window.statusBarColor = obsidian
            window.navigationBarColor = obsidian
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }
    }

    private fun returnToHome() {
        val leavingId = activeAccountId
        flushActiveSessionDuration()
        webViewManager.flushAllCookies()
        if (leavingId != null) {
            updateAccountField(leavingId) { if (it.unreadCount > 0) it.copy(unreadCount = 0) else it }
        }
        // Keep warm WebViews running while inside the app so incoming messages trigger in-app badges,
        // kecuali jalur sudah tidak aman: kill switch membekukan semuanya.
        activeAccountId = null
        evaluateKillSwitch()
        refreshTelemetry(probeNetwork = true, checkCookies = true)
    }

    private fun flushActiveSessionDuration() {
        val currentId = activeAccountId ?: return
        if (sessionStartElapsedMs <= 0L) return

        val elapsedSeconds = ((SystemClock.elapsedRealtime() - sessionStartElapsedMs) / 1000L)
            .coerceAtLeast(0L)
        sessionStartElapsedMs = 0L
        if (elapsedSeconds == 0L) return

        val updated = accounts.map { item ->
            if (item.id == currentId) {
                item.copy(totalSessionSeconds = item.totalSessionSeconds + elapsedSeconds)
            } else {
                item
            }
        }
        accounts = updated
        accountRepository.saveAccounts(updated)
    }


    // Gate rule (user, 2026-12-20): never enter Muse before proxy/VPN is
    // actually on, including already-installed/logged-in accounts. Central
    // check so every entry path (card, popup, mini tile, group room,
    // notification, account switch) is covered, not just the Tor card button.
    // Turning Tor off on the card (the Proton VPN steps) must NOT unlock entry
    // while the VPN itself is still off.
    private fun entryAllowed(account: MuseAccount): Boolean {
        if (WgManager.isUp) return true
        if (!account.proxyEnabled) return false
        return when (account.proxyScheme.lowercase()) {
            "socks5", "http" -> account.proxyHost.isNotBlank() &&
                account.proxyPort in 1..65535
            else -> false
        }
    }

    private fun showEntryBlocked() {
        Toast.makeText(
            this,
            "Belum aman masuk: nyalakan VPN Cepat sampai banner hijau dulu",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun openAccount(account: MuseAccount) {
        if (!entryAllowed(account)) {
            showEntryBlocked()
            return
        }
        if (MuseWebViewManager.frozen && WgManager.isUp) {
            evaluateKillSwitch(forceRegionCheck = true)
            Toast.makeText(
                this,
                "Akun masih dibekukan: cek region VPN dulu, tunggu banner cair.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        // Region halaman wajib mengikuti IP VPN saat ini: kalau negara
        // terverifikasi sudah basi (>10 menit) atau belum pernah dicek,
        // cek dulu sebelum halaman dimuat. Gagal cek = pakai tersimpan.
        val regionStale = System.currentTimeMillis() - RegionStore.verifiedAtMs(this) > 10 * 60 * 1000L
        if (WgManager.isUp && regionStale) {
            Toast.makeText(this, "Cek region VPN dulu...", Toast.LENGTH_SHORT).show()
            refreshRegionFromIp(account, timeoutMs = 6000) { success ->
                if (success && routeSafe() && MuseWebViewManager.frozen) {
                    webViewManager.thawAll()
                }
                if (MuseWebViewManager.frozen && WgManager.isUp) {
                    Toast.makeText(
                        this,
                        "Akun masih dibekukan: region belum terverifikasi, coba lagi sebentar.",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    proceedOpenAccount(account)
                }
            }
            return
        }
        proceedOpenAccount(account)
    }

    private fun proceedOpenAccount(account: MuseAccount) {
        if (activeAccountId != null && activeAccountId != account.id) {
            flushActiveSessionDuration()
        }

        val nowMs = System.currentTimeMillis()
        val updated = accounts.map { item ->
            if (item.id == account.id) {
                item.copy(
                    status = AccountStatus.ACTIVE,
                    lastOpenedText = accountRepository.formatOpenedTimestamp(),
                    openCount = item.openCount + 1,
                    lastOpenedEpochMs = nowMs,
                    unreadCount = 0
                )
            } else {
                item
            }
        }
        accounts = updated
        accountRepository.saveAccounts(updated)
        accountRepository.recordDailyOpen()
        dailyActivity = accountRepository.loadRecentDailyActivity()
        sessionStartElapsedMs = SystemClock.elapsedRealtime()
        // Proxy akun ini diterapkan SEBELUM layar chat dibuka, supaya
        // WebView tidak memuat halaman dengan proxy akun/broadcast terakhir.
        // Tunggu proxy benar-benar terpasang/terbersihkan sebelum layar
        // chat dibuka dan WebView load (clear/set itu async).
        ProxyManager.applyForAccount(this, account, wgUp = WgManager.isUp) {
            activeAccountId = account.id
            webViewManager.setAccountBackgroundState(account.id, inBackground = false)
            evaluateKillSwitch(forceRegionCheck = true)
        }?.let { msg ->
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun createAndOpenAccount(label: String, accentId: String, avatarIconId: String) {
        // New accounts obey the same gate: VPN up, or Tor ready (the new card
        // then inherits that Tor country so its proxy is not cleared to direct).
        if (!WgManager.isUp) {
            showEntryBlocked()
            return
        }
        val nowMs = System.currentTimeMillis()
        val newAccount = MuseAccount(
            id = accountRepository.newProfileId(),
            label = label,
            status = AccountStatus.ACTIVE,
            accentId = accentId,
            avatarIconId = avatarIconId,
            lastOpenedText = accountRepository.formatOpenedTimestamp(),
            openCount = 1,
            lastOpenedEpochMs = nowMs,
            proxyScheme = "http"
        )
        val updated = accounts + newAccount
        accounts = updated
        accountRepository.saveAccounts(updated)
        accountRepository.recordDailyOpen()
        dailyActivity = accountRepository.loadRecentDailyActivity()
        sessionStartElapsedMs = SystemClock.elapsedRealtime()
        // Akun baru tanpa proxy: bersihkan proxy akun sebelumnya dulu,
        // baru buka layar chat sesudah clear selesai.
        ProxyManager.applyForAccount(this, newAccount, wgUp = WgManager.isUp) {
            activeAccountId = newAccount.id
            evaluateKillSwitch(forceRegionCheck = true)
        }
    }

    private fun updateAccountProxy(
        account: MuseAccount,
        enabled: Boolean,
        scheme: String,
        country: String,
        host: String,
        port: Int,
        username: String,
        password: String
    ) {
        updateAccountField(account.id) {
            it.copy(
                proxyEnabled = enabled,
                proxyScheme = scheme,
                proxyCountry = country,
                proxyHost = host.trim(),
                proxyPort = port,
                proxyUsername = username,
                proxyPassword = password
            )
        }
        val updatedAccount = accounts.firstOrNull { it.id == account.id }
        if (activeAccountId == account.id && updatedAccount != null) {
            ProxyManager.applyForAccount(this, updatedAccount, wgUp = WgManager.isUp) {
                evaluateKillSwitch(forceRegionCheck = true)
            }
        } else {
            evaluateKillSwitch()
        }
        Toast.makeText(
            this,
            if (enabled) "Proxy disimpan untuk ${account.label}" else "Proxy dimatikan untuk ${account.label}",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun renameAccount(account: MuseAccount, newLabel: String) {
        val updated = accounts.map { item ->
            if (item.id == account.id) item.copy(label = newLabel) else item
        }
        accounts = updated
        accountRepository.saveAccounts(updated)
    }

    private fun resetAccountSession(account: MuseAccount) {
        groupRoom.invalidate(account.id)
        if (activeAccountId == account.id) {
            flushActiveSessionDuration()
            activeAccountId = null
        }
        webViewManager.clearSavedUrl(this, account.id)
        webViewManager.resetOrDeleteProfile(account.id)
        warmAccountIds = webViewManager.warmAccountIds
        val updated = accounts.map { item ->
            if (item.id == account.id) {
                item.copy(
                    status = AccountStatus.NEW,
                    lastOpenedText = "Sesi direset",
                    usageQuota = null
                )
            } else {
                item
            }
        }
        accounts = updated
        accountRepository.saveAccounts(updated)
        refreshTelemetry(probeNetwork = false, checkCookies = true)
    }

    private fun handleUsageCaptured(
        accountId: String,
        captured: MuseUsageQuota,
        showToast: Boolean
    ) {
        val target = accounts.firstOrNull { it.id == accountId } ?: return
        val normalized = captured.copy(syncedAtText = accountRepository.formatSyncTimestamp())
        val previous = target.usageQuota
        val valuesChanged = previous == null ||
            previous.planName != normalized.planName ||
            previous.weeklyUsedPercent != normalized.weeklyUsedPercent ||
            previous.weeklyResetText != normalized.weeklyResetText ||
            previous.additionalUsedPercent != normalized.additionalUsedPercent ||
            previous.additionalLeftText != normalized.additionalLeftText ||
            previous.additionalPermanent != normalized.additionalPermanent

        val updated = accounts.map { item ->
            if (item.id == accountId) item.copy(usageQuota = normalized) else item
        }
        accounts = updated
        accountRepository.saveAccounts(updated)

        if (showToast) {
            val parts = buildList {
                normalized.weeklyUsedPercent?.let { add("Weekly $it%") }
                normalized.additionalUsedPercent?.let { add("Extra $it%") }
            }.joinToString(" • ")
            val suffix = if (parts.isNotEmpty()) ": $parts" else ""
            Toast.makeText(
                this,
                "Kuota ${target.label} tersimpan$suffix",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun deleteAccount(account: MuseAccount) {
        groupRoom.invalidate(account.id)
        if (activeAccountId == account.id) {
            sessionStartElapsedMs = 0L
            activeAccountId = null
        }
        accountRepository.deleteAvatarImage(account.avatarPath)
        webViewManager.clearSavedUrl(this, account.id)
        webViewManager.resetOrDeleteProfile(account.id)
        warmAccountIds = webViewManager.warmAccountIds
        val updated = accounts.filterNot { it.id == account.id }
        accounts = updated
        accountRepository.saveAccounts(updated)
        refreshTelemetry(probeNetwork = false, checkCookies = true)
    }

    private fun closeWarmTab(account: MuseAccount) {
        webViewManager.destroyWebView(account.id, clearCache = false)
        warmAccountIds = webViewManager.warmAccountIds
        refreshTelemetry(probeNetwork = false, checkCookies = false)
    }

    private fun closeAllWarmTabs() {
        webViewManager.destroyAll()
        warmAccountIds = webViewManager.warmAccountIds
        refreshTelemetry(probeNetwork = false, checkCookies = false)
    }

    private fun launchFileChooser(
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: WebChromeClient.FileChooserParams
    ): Boolean {
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = filePathCallback

        val intent = runCatching {
            fileChooserParams.createIntent().apply {
                // Izin baca URI hasil pilihan diteruskan eksplisit, supaya
                // WebView bisa membaca file yang dipilih dari picker sistem.
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (fileChooserParams.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                }
            }
        }.getOrElse { err ->
            pendingFileCallback = null
            Toast.makeText(
                this,
                "Gagal membuka pemilih file: ${err.localizedMessage ?: "sebab tidak diketahui"}",
                Toast.LENGTH_LONG
            ).show()
            filePathCallback.onReceiveValue(null)
            return false
        }

        return runCatching {
            fileChooserLauncher.launch(intent)
            true
        }.getOrElse { err ->
            pendingFileCallback = null
            Toast.makeText(
                this,
                "Gagal membuka pemilih file: ${err.localizedMessage ?: "sebab tidak diketahui"}",
                Toast.LENGTH_LONG
            ).show()
            filePathCallback.onReceiveValue(null)
            false
        }
    }

    private fun parseFileChooserResult(resultCode: Int, data: Intent?): Array<Uri>? {
        if (resultCode != Activity.RESULT_OK || data == null) return null

        val clipData = data.clipData
        if (clipData != null && clipData.itemCount > 0) {
            val uris = (0 until clipData.itemCount)
                .mapNotNull { index -> clipData.getItemAt(index).uri }
                .toTypedArray()
            if (uris.isNotEmpty()) return uris
        }
        return WebChromeClient.FileChooserParams.parseResult(resultCode, data)
            ?.filterNotNull()?.toTypedArray()?.takeIf { it.isNotEmpty() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotificationIntent(intent)
    }

    private fun handleNotificationIntent(intent: Intent?) {
        val targetAccountId = intent?.getStringExtra(MuseNotificationHelper.EXTRA_ACCOUNT_ID) ?: return
        val target = accounts.firstOrNull { it.id == targetAccountId } ?: return
        openAccount(target)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val prefs = getSharedPreferences("app_prefs", MODE_PRIVATE)
        if (prefs.getBoolean("notif_asked", false)) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            prefs.edit().putBoolean("notif_asked", true).apply()
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun checkForAppUpdate(manual: Boolean) {
        if (isCheckingUpdate) return
        val prefs = getSharedPreferences("muse_app_prefs", MODE_PRIVATE)
        if (!manual) {
            val last = prefs.getLong("last_update_check_ms", 0L)
            if (System.currentTimeMillis() - last < 24L * 60L * 60L * 1000L) return
        }
        prefs.edit().putLong("last_update_check_ms", System.currentTimeMillis()).apply()
        isCheckingUpdate = true
        lastUpdateCheckElapsedMs = SystemClock.elapsedRealtime()
        if (manual) {
            updateStatusMessage = "Memeriksa rilis terbaru di GitHub..."
        }
        lifecycleScope.launch {
            when (val result = GitHubUpdateManager.checkForUpdate(this@MainActivity, installedVersion)) {
                is UpdateCheckResult.Available -> {
                    val skipped = prefs.getString("skipped_update_version", "")
                    if (!manual && skipped == result.info.latestVersion) {
                        availableUpdate = null
                        updateStatusMessage = "Versi ${result.info.latestVersion} dilewati"
                    } else {
                        availableUpdate = result.info
                        updateStatusMessage = "Versi ${result.info.latestVersion} tersedia"
                        showUpdateDialog = true
                    }
                }
                is UpdateCheckResult.UpToDate -> {
                    availableUpdate = null
                    updateStatusMessage = "Sudah versi terbaru (v${result.currentVersion})"
                    if (manual) {
                        Toast.makeText(
                            this@MainActivity,
                            "Muse Multi sudah versi terbaru (v${result.currentVersion})",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                is UpdateCheckResult.Error -> {
                    if (manual) {
                        updateStatusMessage = result.message
                        Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            isCheckingUpdate = false
        }
    }

    private fun startOrInstallUpdate() {
        val info = availableUpdate ?: return
        val existingFile = downloadedApkFile
        if (existingFile != null && existingFile.exists()) {
            GitHubUpdateManager.installApk(this, existingFile)
            return
        }
        if (isDownloadingUpdate) return

        isDownloadingUpdate = true
        downloadProgress = 0
        downloadError = null

        lifecycleScope.launch {
            val result = GitHubUpdateManager.downloadApk(
                context = this@MainActivity,
                info = info,
                onProgress = { pct -> downloadProgress = pct }
            )
            isDownloadingUpdate = false
            result.onSuccess { apkFile ->
                downloadedApkFile = apkFile
                GitHubUpdateManager.installApk(this@MainActivity, apkFile)
            }.onFailure { err ->
                downloadError = err.localizedMessage ?: "Gagal mengunduh file APK"
            }
        }
    }

    private fun updateAccountField(accountId: String, transform: (MuseAccount) -> MuseAccount) {
        val updated = accounts.map { if (it.id == accountId) transform(it) else it }
        accounts = updated
        accountRepository.saveAccounts(updated)
    }

    override fun onDestroy() {
        flushActiveSessionDuration()
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = null
        webViewManager.destroyAll()
        super.onDestroy()
    }
}
