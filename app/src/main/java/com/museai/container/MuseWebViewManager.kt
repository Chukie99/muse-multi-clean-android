package com.museai.container

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.RenderProcessGoneDetail
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.webkit.ProfileStore
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.museai.container.ui.MuseAccount
import com.museai.container.ui.MuseUsageQuota
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import java.net.HttpURLConnection
import java.net.URL
import java.io.InputStream
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MuseWebViewManager {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cachedWebViews = LinkedHashMap<String, WebView>(4, 0.75f, true)
    private val progressCallbacks = mutableMapOf<String, (Int) -> Unit>()
    private val usageCallbacks = mutableMapOf<String, (MuseUsageQuota, Boolean) -> Unit>()
    private val syncFailedCallbacks = mutableMapOf<String, () -> Unit>()
    private val rendererGoneCallbacks = mutableMapOf<String, () -> Unit>()
    private val identityCallbacks = mutableMapOf<String, (String) -> Unit>()
    private val sessionStatusCallbacks = mutableMapOf<String, (String?, String?, Boolean) -> Unit>()
    private val incomingMessageCallbacks = mutableMapOf<String, (String) -> Unit>()
    private val approvalsCallbacks = mutableMapOf<String, (Int) -> Unit>()
    private val scheduledTasksCallbacks = mutableMapOf<String, (List<String>) -> Unit>()
    private val workingCallbacks = mutableMapOf<String, (Boolean) -> Unit>()
    private class ChunkDownload(val tempFile: File, val out: FileOutputStream, val name: String, val mime: String, val finalName: String, var received: Long = 0)
    private data class SavedDownload(val uri: Uri?, val actualName: String)
    private val chunkDownloads = mutableMapOf<String, ChunkDownload>()
    private val chunkLock = Any()
    private val blankReloadedUrls = mutableSetOf<String>()
    private val regionScriptHandlers = mutableMapOf<String, ScriptHandler>()
    private val popupWebViews = mutableSetOf<WebView>()
    private val needsReloadOnThaw = mutableSetOf<WebView>()

    /**
     * Pasang profil region (zona waktu/bahasa negara IP VPN) ke WebView:
     * document-start script supaya jalan sebelum JS halaman, plus evaluasi
     * langsung untuk halaman yang sudah termuat. Handler lama dibuang dulu
     * supaya ganti negara VPN tidak meninggalkan script negara lama.
     */
    fun applyRegionScript(webView: WebView, context: Context, key: String) {
        val profile = RegionStore.current(context) ?: return
        val js = profile.toJs()
        runCatching { regionScriptHandlers.remove(key)?.remove() }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            runCatching {
                regionScriptHandlers[key] = WebViewCompat.addDocumentStartJavaScript(
                    webView, js, setOf("*")
                )
            }
        }
        webView.post { runCatching { webView.evaluateJavascript(js, null) } }
    }

    /** Sesudah Cek IP: terapkan region baru ke semua WebView hangat. */
    fun applyRegionToAll(context: Context, profileChanged: Boolean) {
        cachedWebViews.forEach { (id, webView) ->
            applyRegionScript(webView, context, id)
            val url = webView.url ?: ""
            if (!frozen && profileChanged && isTrustedMuseUrl(url)) {
                // Halaman lama sudah membaca zona/bahasa lama; muat ulang
                // supaya sesi berikutnya membaca region yang benar.
                webView.post { runCatching { webView.reload() } }
            }
        }
    }

    /**
     * KILL SWITCH (v39): VPN/proxy mati -> semua WebView akun dibekukan.
     * stopLoading + onPause per WebView + pauseTimers global, dan
     * shouldInterceptRequest menolak semua request http/https selama beku,
     * jadi polling/SSE latar tidak bisa bocor IP asli. Cair hanya lewat
     * thawAll() sesudah jalur aman + region terverifikasi (MainActivity).
     */
    fun freezeAll(reason: String) {
        val wasFrozen = frozen
        frozen = true
        frozenReason = reason
        (cachedWebViews.values + popupWebViews).forEach { webView ->
            runCatching { webView.stopLoading() }
            runCatching { webView.onPause() }
            runCatching { webView.pauseTimers() }
        }
        if (!wasFrozen) {
            android.util.Log.i("KillSwitch", "BEKU: $reason (${cachedWebViews.size} akun hangat)")
        }
    }

    fun thawAll() {
        if (!frozen) return
        frozen = false
        frozenReason = ""
        (cachedWebViews.values + popupWebViews).forEach { webView ->
            runCatching { webView.resumeTimers() }
            runCatching { webView.onResume() }
        }
        // Halaman yang sempat mencoba load saat beku (kena 403 intercept)
        // dimuat ulang sekarang jalurnya sudah aman.
        needsReloadOnThaw.forEach { webView -> runCatching { webView.reload() } }
        needsReloadOnThaw.clear()
        android.util.Log.i("KillSwitch", "CAIR: jalur aman + region terverifikasi")
    }

    private fun blockedResponse(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
        if (!frozen) return null
        val scheme = request?.url?.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        if (request?.isForMainFrame == true && view != null) {
            needsReloadOnThaw.add(view)
        }
        return WebResourceResponse(
            "text/plain", "utf-8", 403, "Frozen",
            mapOf("Cache-Control" to "no-store"),
            ByteArrayInputStream(ByteArray(0))
        )
    }

    /** Menu tes: halaman menampilkan zona/bahasa yang dibaca halaman. */
    fun testRegionPage(context: Context, accountId: String) {
        val webView = cachedWebViews[accountId]
        if (webView == null) {
            toastLong(context.applicationContext, "Buka akunnya dulu, baru tes region")
            return
        }
        val profile = RegionStore.current(context)
        val target = profile?.label ?: "belum dicek (Cek IP dulu)"
        val html = """
            <html><head><meta name='viewport' content='width=device-width,initial-scale=1'></head>
            <body style='font-family:sans-serif;background:#111;color:#fff;padding:24px;font-size:18px;line-height:1.7'>
            <h2>Tes region halaman</h2>
            <div>Target: $target</div>
            <div id='out'>membaca...</div>
            <script>
            function render(){
              var o=Intl.DateTimeFormat().resolvedOptions();
              document.getElementById('out').innerHTML=
                'Zona waktu: '+o.timeZone+'<br>'+
                'Locale: '+o.locale+'<br>'+
                'Bahasa: '+navigator.language+'<br>'+
                'Bahasa semua: '+navigator.languages.join(', ')+'<br>'+
                'Offset menit: '+new Date().getTimezoneOffset()+'<br>'+
                'Jam lokal halaman: '+new Date().toLocaleString();
            }
            render(); setInterval(render,500);
            </script></body></html>
        """.trimIndent()
        applyRegionScript(webView, context, accountId)
        webView.post {
            webView.loadDataWithBaseURL("https://muse.ai/", html, "text/html", "utf-8", null)
        }
    }


    /** Tes simpan dari menu: jalur simpan yang sama dengan unduhan blob. */
    fun testSaveToDownloads(context: Context) {
        val appContext = context.applicationContext
        Thread {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val name = "muse-tes-unduhan-$stamp.png"
            toastLong(appContext, "Menyimpan $name...")
            runCatching {
                // PNG 1x1
                val bytes = Base64.decode(
                    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8Xw8AAwMCAO+ip1sAAAAASUVORK5CYII=",
                    Base64.DEFAULT
                )
                val saved = saveBytesToDownloads(appContext, name, "image/png", bytes)
                showSaved(appContext, saved, "image/png")
            }.onFailure { err ->
                toastLong(appContext, "Gagal menyimpan $name: ${err.localizedMessage ?: "sebab tidak diketahui"}")
            }
        }.start()
    }

    /** Tes unduh https asli: jalur yang sama dengan tombol simpan hasil generate. */
    fun testHttpsDownload(context: Context, profileId: String) {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val name = "muse-tes-https-$stamp.png"
        toastLong(context.applicationContext, "Menyimpan $name...")
        downloadHttpsAsync(
            context.applicationContext, profileId,
            "https://www.google.com/images/branding/googlelogo/1x/googlelogo_color_272x92dp.png",
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36",
            "https://muse.ai/", name, "image/png"
        )
    }

    private fun toastLong(appContext: Context, message: String) {
        mainHandler.post { Toast.makeText(appContext, message, Toast.LENGTH_LONG).show() }
    }

    // Sukses WAJIB terlihat: toast nama file + notifikasi dengan tombol Buka.
    private fun showSaved(appContext: Context, saved: SavedDownload, mimeType: String) {
        toastLong(appContext, "Tersimpan di Download: ${saved.actualName}")
        MuseNotificationHelper.showDownloadSaved(appContext, saved.actualName, saved.uri, mimeType)
    }

    fun setAccountEventCallbacks(
        accountId: String,
        onIdentityDetected: (String) -> Unit,
        onSessionStatus: (vmState: String?, vmName: String?, expired: Boolean) -> Unit,
        onIncomingMessage: (String) -> Unit,
        onApprovalsUpdated: (Int) -> Unit,
        onScheduledTasksUpdated: (List<String>) -> Unit,
        onWorkingChanged: (Boolean) -> Unit = {}
    ) {
        identityCallbacks[accountId] = onIdentityDetected
        sessionStatusCallbacks[accountId] = onSessionStatus
        incomingMessageCallbacks[accountId] = onIncomingMessage
        approvalsCallbacks[accountId] = onApprovalsUpdated
        scheduledTasksCallbacks[accountId] = onScheduledTasksUpdated
        workingCallbacks[accountId] = onWorkingChanged
    }

    fun triggerWebAction(accountId: String, testId: String): Boolean {
        val webView = cachedWebViews[accountId] ?: return false
        val safeId = JSONObject.quote(testId)
        webView.post {
            webView.evaluateJavascript(
                "(function(){var el=document.querySelector('[data-testid='+$safeId+']');if(el){el.click();return true;}return false;})()",
                null
            )
        }
        return true
    }

    val isMultiProfileSupported: Boolean
        get() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    val warmAccountIds: Set<String>
        get() = cachedWebViews.keys.toSet()

    val warmCount: Int
        get() = cachedWebViews.size

    fun accountsWithCookies(accountIds: List<String>): Set<String> {
        if (!isMultiProfileSupported) return emptySet()
        val store = ProfileStore.getInstance()
        return buildSet {
            accountIds.forEach { id ->
                val hasCookie = runCatching {
                    store.getProfile(id)?.cookieManager?.hasCookies() == true
                }.getOrDefault(false)
                if (hasCookie) add(id)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun getOrCreateWebView(
        context: Context,
        account: MuseAccount,
        onProgressChanged: (Int) -> Unit,
        onUsageCaptured: (MuseUsageQuota, isManual: Boolean) -> Unit,
        onUsageSyncFailed: () -> Unit,
        onRendererGone: () -> Unit,
        onShowFileChooser: (
            filePathCallback: ValueCallback<Array<Uri>>,
            fileChooserParams: WebChromeClient.FileChooserParams
        ) -> Boolean,
        forBackground: Boolean = false
    ): WebView {
        progressCallbacks[account.id] = onProgressChanged
        usageCallbacks[account.id] = onUsageCaptured
        syncFailedCallbacks[account.id] = onUsageSyncFailed
        rendererGoneCallbacks[account.id] = onRendererGone

        cachedWebViews[account.id]?.let { existing ->
            val curUrl = existing.url
            val stuck = !forBackground && existing.progress == 0 &&
                !curUrl.isNullOrBlank() && curUrl != "about:blank" && !curUrl.startsWith("data:")
            if (stuck) {
                // WebView cache macet 0% (renderer mati diam): buang dan buat
                // segar. Cookie/login aman, tersimpan di profile, bukan di view.
                destroyWebView(account.id, clearCache = false)
            } else {
            if (!forBackground) {
                (existing.parent as? ViewGroup)?.removeView(existing)
                setWebViewFocusability(existing, allowFocus = true)
            } else {
                setWebViewFocusability(existing, allowFocus = false)
            }
            applyRegionScript(existing, context, account.id)
            existing.post {
                if (frozen) {
                    existing.stopLoading()
                    existing.onPause()
                    existing.pauseTimers()
                } else {
                    existing.resumeTimers()
                    existing.onResume()
                }
                if (!forBackground) {
                    setAccountBackgroundState(account.id, inBackground = false)
                }
                existing.requestLayout()
                existing.invalidate()
                // Load HANYA dari satu tempat (factory layar chat / prepare
                // background). Di sini tidak loadUrl lagi: load ganda +
                // stopLoading balapan bikin progress diam 0%.
                if (!forBackground && existing.progress == 100) {
                    existing.evaluateJavascript("window.__museSyncUsageNow && window.__museSyncUsageNow(false)", null)
                }
            }
            return existing
            }
        }

        evictOldestWarmIfNeeded(exceptId = account.id)

        if (isMultiProfileSupported) {
            ProfileStore.getInstance().getOrCreateProfile(account.id)
        }

        val webView = WebView(context).apply {
            // Assign isolated profile immediately before touching WebSettings or navigation
            configureIsolatedProfile(this, account.id)

            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(0xFF060A07.toInt())
            isVerticalScrollBarEnabled = true
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            setWebViewFocusability(this, allowFocus = !forBackground)

            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    val wv = v as? WebView ?: return
                    nudgeWebViewPaint(wv)
                }

                override fun onViewDetachedFromWindow(v: View) {
                    (v as? WebView)?.onPause()
                }
            })

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                cacheMode = WebSettings.LOAD_DEFAULT
                allowFileAccess = false
                allowContentAccess = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                useWideViewPort = true
                loadWithOverviewMode = true
                javaScriptCanOpenWindowsAutomatically = true
                setSupportMultipleWindows(true)
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
            }

            // Bridge terikat permanen ke WebView pemilik akun ini. Jangan
            // cari lewat cache/URL aktif: saat pratinjau media, URL cache bisa
            // kosong dan unduhan blob ikut tertolak.
            addJavascriptInterface(
                MuseUsageBridge(context.applicationContext, account.id, WeakReference(this)),
                "MuseContainerBridge"
            )

            applyRegionScript(this, context, account.id)

            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? = blockedResponse(view, request)

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return false
                    val scheme = uri.scheme?.lowercase() ?: return false
                    if (scheme == "https" || scheme == "http") {
                        return false
                    }
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                    }
                    return true
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    lastWebError = ""
                    lastLoadUrl = url ?: ""
                    // Cadangan document-start: pasang region sedini mungkin.
                    if (view != null) applyRegionScript(view, context, account.id)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    progressCallbacks[account.id]?.invoke(100)
                    if (view != null) applyRegionScript(view, context, account.id)
                    // Hook blob dipasang apa pun host-nya (pratinjau media).
                    view?.evaluateJavascript(BLOB_DOWNLOAD_HOOK_JS, null)
                    if (view != null && url != null && isTrustedMuseUrl(url)) {
                        saveLastMuseUrl(context, account.id, url)
                        view.evaluateJavascript(APP_STYLE_JS, null)
                        // Observer berat ditunda supaya load awal ringan dan tidak blank/lag
                        view.postDelayed({
                            if (cachedWebViews[account.id] === view) {
                                view.evaluateJavascript(USAGE_OBSERVER_JS, null)
                            }
                        }, 2500)
                        // Penjaga blank: halaman selesai tapi isi kosong -> muat ulang sekali
                        view.postDelayed({
                            if (cachedWebViews[account.id] !== view) return@postDelayed
                            view.evaluateJavascript(
                                "(document.body && document.body.innerText ? document.body.innerText.trim().length : 0)"
                            ) { result ->
                                val len = result?.trim()?.toIntOrNull() ?: -1
                                if (len == 0 && blankReloadedUrls.add(url)) {
                                    view.reload()
                                }
                            }
                        }, 5000)
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: android.webkit.WebResourceError?
                ) {
                    super.onReceivedError(view, request, error)
                    if (view == null || request?.isForMainFrame != true) return
                    val desc = error?.description?.toString() ?: "koneksi gagal"
                    lastWebError = desc + " (kode " + (error?.errorCode ?: 0) + ")" 
                    val html = "<html><body style='font-family:sans-serif;background:#fff;color:#111;padding:32px'>" +
                        "<h2>Halaman gagal dimuat</h2><p>" + desc + "</p>" +
                        "<p>Kalau pakai VPN, tunggu banner VPN CEPAT NYALA hijau dulu, lalu coba lagi.</p>" +
                        "<p><a href='" + account.targetUrl + "' style='font-size:20px'>Coba lagi</a></p></body></html>"
                    view.loadDataWithBaseURL(account.targetUrl, html, "text/html", "utf-8", null)
                }

                override fun onReceivedHttpAuthRequest(
                    view: WebView?,
                    handler: android.webkit.HttpAuthHandler?,
                    host: String?,
                    realm: String?
                ) {
                    val user = ProxyManager.activeProxyUsername
                    val pass = ProxyManager.activeProxyPassword
                    if (handler != null && user.isNotEmpty() &&
                        host != null && host.equals(ProxyManager.activeProxyHost, ignoreCase = true)
                    ) {
                        handler.proceed(user, pass)
                    } else {
                        handler?.cancel()
                    }
                }

                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?
                ): Boolean {
                    destroyWebView(account.id, clearCache = false)
                    rendererGoneCallbacks[account.id]?.invoke()
                    return true
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(consoleMessage: android.webkit.ConsoleMessage?): Boolean {
                    val msg = consoleMessage?.message() ?: return true
                    if (consoleMessage.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR) {
                        lastConsoleError = msg.take(300)
                    }
                    return true
                }

                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progressCallbacks[account.id]?.invoke(newProgress)
                }

                override fun onCreateWindow(view: WebView?, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message?): Boolean {
                    // Tombol simpan/pratinjau hasil generate sering membuka tab baru:
                    // tangkap URL-nya dan unduh, jangan biarkan tab hilang.
                    val ctx = view?.context ?: return false
                    val popup = WebView(ctx)
                    popupWebViews.add(popup)
                    if (frozen) { popup.onPause(); popup.pauseTimers() }
                    popup.settings.javaScriptEnabled = true
                    popup.settings.domStorageEnabled = true
                    configureIsolatedProfile(popup, account.id)
                    // Tab/pratinjau media adalah WebView anak akun yang sama.
                    // Bridge-nya terikat ke popup ini sendiri, jadi tombol
                    // Simpan di pratinjau tetap bisa mengirim blob/data
                    // walaupun WebView utama sedang tidak aktif/URL kosong.
                    popup.addJavascriptInterface(
                        MuseUsageBridge(ctx.applicationContext, account.id, WeakReference(popup)),
                        "MuseContainerBridge"
                    )
                    applyRegionScript(popup, ctx, account.id + "-popup")
                    popup.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
                        enqueueDownload(ctx, popup, account.id, url, userAgent, contentDisposition, mimetype)
                    }
                    popup.webViewClient = object : WebViewClient() {
                        override fun shouldInterceptRequest(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): WebResourceResponse? = blockedResponse(view, request)

                        override fun onPageFinished(v: WebView?, u: String?) {
                            super.onPageFinished(v, u)
                            if (v != null) applyRegionScript(v, ctx, account.id + "-popup")
                            v?.evaluateJavascript(BLOB_DOWNLOAD_HOOK_JS, null)
                        }
                        override fun shouldOverrideUrlLoading(v: WebView?, request: WebResourceRequest?): Boolean {
                            val u = request?.url?.toString() ?: return false
                            val lower = u.lowercase()
                            val media = listOf(".mp4", ".mov", ".webm", ".png", ".jpg", ".jpeg", ".gif", ".webp", ".mp3", ".wav")
                                .any { lower.contains(it) }
                            if (media || lower.startsWith("blob:") || lower.startsWith("data:")) {
                                enqueueDownload(ctx, popup, account.id, u, popup.settings.userAgentString ?: "", "", "")
                                return true
                            }
                            return false
                        }
                    }
                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                    transport.webView = popup
                    resultMsg.sendToTarget()
                    return true
                }

                override fun onCloseWindow(window: WebView?) {
                    if (window != null) popupWebViews.remove(window)
                    returnToMuseChat(context, account.id, account.targetUrl, showToast = true)
                }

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

            setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
                enqueueDownload(
                    context = context,
                    webView = this,
                    profileId = account.id,
                    url = url,
                    userAgent = userAgent,
                    contentDisposition = contentDisposition,
                    mimeType = mimetype
                )
            }
        }

        cachedWebViews[account.id] = webView
        if (frozen) {
            runCatching { webView.stopLoading() }
            runCatching { webView.onPause() }
            runCatching { webView.pauseTimers() }
        }
        return webView
    }

    private fun configureIsolatedProfile(webView: WebView, profileId: String) {
        if (isMultiProfileSupported) {
            bindIsolatedProfile(webView, profileId)
        } else {
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(webView, true)
        }
    }

    internal fun bindIsolatedProfile(webView: WebView, profileId: String) {
        check(isMultiProfileSupported)
        val profile = ProfileStore.getInstance().getOrCreateProfile(profileId)
        WebViewCompat.setProfile(webView, profileId)
        profile.cookieManager.setAcceptCookie(true)
        profile.cookieManager.setAcceptThirdPartyCookies(webView, true)
    }

    private fun enqueueDownload(
        context: Context,
        webView: WebView,
        profileId: String,
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimeType: String
    ) {
        if (frozen) {
            Toast.makeText(
                context,
                "Akun dibekukan: VPN/proxy mati, unduhan ditahan biar IP asli tidak bocor.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val uri = Uri.parse(url)
        val scheme = uri.scheme?.lowercase()

        if (scheme == "blob") {
            fetchBlobDownload(
                context = context,
                webView = webView,
                blobUrl = url,
                contentDisposition = contentDisposition,
                mimeType = mimeType,
                suggestedFileName = runCatching {
                    URLUtil.guessFileName(url, contentDisposition, mimeType)
                }.getOrDefault("")
            )
            return
        }

        if (scheme == "data") {
            val suggested = URLUtil.guessFileName(url, contentDisposition, mimeType)
            saveDataUrlAsync(
                appContext = context.applicationContext,
                dataUrl = url,
                suggestedFileName = suggested,
                fallbackMimeType = mimeType
            )
            return
        }

        if (scheme != "https" && scheme != "http") {
            Toast.makeText(
                context,
                "Gagal menyimpan: skema $scheme belum didukung langsung.",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val fileName = resolveSafeDownloadFileName(URLUtil.guessFileName(url, contentDisposition, mimeType), mimeType)
        toastLong(context.applicationContext, "Menyimpan $fileName...")
        downloadHttpsAsync(context.applicationContext, profileId, url, userAgent, webView.url, fileName, mimeType)
    }

    // Unduhan https diambil aplikasi sendiri dengan cookie sesi WebView + UA sama.
    // DownloadManager buta gagal diam-diam ("gagal mengunduh") pada URL CDN bertanda
    // tangan/butuh cookie; di sini sebab persisnya (kode HTTP) ditampilkan.
    private fun downloadHttpsAsync(
        appContext: Context, profileId: String, startUrl: String,
        userAgent: String, referer: String?, fileName: String, mimeType: String
    ) {
        Thread {
            var current = startUrl
            try {
                var hops = 0
                while (true) {
                    val conn = URL(current).openConnection() as HttpURLConnection
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = 30000
                    conn.readTimeout = 120000
                    if (userAgent.isNotBlank()) conn.setRequestProperty("User-Agent", userAgent)
                    if (!referer.isNullOrBlank()) conn.setRequestProperty("Referer", referer)
                    val cookie = if (isMultiProfileSupported) {
                        runCatching { ProfileStore.getInstance().getProfile(profileId) }
                            .getOrNull()?.cookieManager?.getCookie(current)
                    } else CookieManager.getInstance().getCookie(current)
                    if (!cookie.isNullOrBlank()) conn.setRequestProperty("Cookie", cookie)
                    val code = conn.responseCode
                    if (code in 301..308) {
                        val loc = conn.getHeaderField("Location")
                        conn.disconnect()
                        if (loc.isNullOrBlank() || ++hops > 8) error("Redirect unduhan buntu (HTTP $code)")
                        current = URL(URL(current), loc).toString()
                        continue
                    }
                    if (code !in 200..299) {
                        val host = runCatching { URL(current).host }.getOrDefault("")
                        conn.disconnect()
                        error("HTTP $code dari $host")
                    }
                    val serverMime = conn.contentType?.substringBefore(';')?.trim().orEmpty()
                    val finalMime = mimeType.ifBlank { serverMime }.ifBlank { "application/octet-stream" }
                    val cdName = conn.getHeaderField("Content-Disposition")
                        ?.let { URLUtil.guessFileName(current, it, finalMime) }
                    val finalName = if (!cdName.isNullOrBlank() && cdName.contains('.'))
                        resolveSafeDownloadFileName(cdName, finalMime) else fileName
                    conn.inputStream.use { input ->
                        val saved = saveStreamToDownloads(appContext, finalName, finalMime, input)
                        showSaved(appContext, saved, finalMime)
                    }
                    conn.disconnect()
                    break
                }
            } catch (err: Throwable) {
                toastLong(appContext, "Gagal menyimpan $fileName: ${err.localizedMessage ?: err.javaClass.simpleName}")
            }
        }.start()
    }

    private fun saveStreamToDownloads(
        appContext: Context, fileName: String, mimeType: String, input: InputStream
    ): SavedDownload {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = appContext.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Tidak bisa membuat file di folder Download")
            try {
                resolver.openOutputStream(itemUri)?.use { out -> input.copyTo(out, 64 * 1024); out.flush() }
                    ?: error("Gagal membuka aliran tulis file")
                values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0)
                check(resolver.update(itemUri, values, null, null) > 0) { "File tidak bisa ditampilkan di Download" }
                return SavedDownload(itemUri, queryDisplayName(appContext, itemUri) ?: fileName)
            } catch (t: Throwable) {
                runCatching { resolver.delete(itemUri, null, null) }; throw t
            }
        }
        @Suppress("DEPRECATION")
        val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            ?.takeIf { it.exists() || it.mkdirs() }
            ?: appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: appContext.filesDir
        var target = File(dir, fileName); var suffix = 1
        while (target.exists()) {
            val stem = fileName.substringBeforeLast('.', fileName)
            val ext = fileName.substringAfterLast('.', "")
            target = File(dir, if (ext.isNotEmpty() && fileName.contains('.')) "${stem}_$suffix.$ext" else "${stem}_$suffix")
            suffix++
        }
        FileOutputStream(target).use { out -> input.copyTo(out, 64 * 1024); out.flush() }
        runCatching { MediaScannerConnection.scanFile(appContext, arrayOf(target.absolutePath), arrayOf(mimeType), null) }
        return SavedDownload(fileProviderUri(appContext, target), target.name)
    }

    private fun fetchBlobDownload(
        context: Context,
        webView: WebView,
        blobUrl: String,
        contentDisposition: String,
        mimeType: String,
        suggestedFileName: String = ""
    ) {
        val guessed = suggestedFileName.ifBlank {
            runCatching {
                URLUtil.guessFileName(blobUrl, contentDisposition, mimeType)
            }.getOrDefault("")
        }
        val provisionalName = resolveSafeDownloadFileName(guessed, mimeType)
        Toast.makeText(context, "Menyimpan $provisionalName...", Toast.LENGTH_LONG).show()
        val qUrl = JSONObject.quote(blobUrl)
        val qName = JSONObject.quote(guessed)
        val qMime = JSONObject.quote(mimeType)
        val script = """
            (async function() {
              var dlId = '';
              try {
                var targetUrl = $qUrl;
                var cachedEntry = window.__museBlobCache && window.__museBlobCache[targetUrl];
                var blob = cachedEntry && cachedEntry.blob ? cachedEntry.blob : null;
                if (!blob) {
                  var res = await fetch(targetUrl);
                  if (!res.ok) throw new Error('HTTP ' + res.status);
                  blob = await res.blob();
                }
                var preferredName = (window.__museBlobNames && window.__museBlobNames[targetUrl]) || $qName || '';
                var resolvedMime = (blob && blob.type) || $qMime || 'application/octet-stream';
                var bridge = window.MuseContainerBridge;
                if (!bridge || !bridge.onBlobChunkStart) throw new Error('Jembatan unduhan tidak tersedia');
                dlId = 'dl' + Date.now() + Math.floor(Math.random()*100000);
                bridge.onBlobChunkStart(dlId, String(preferredName || ''), String(resolvedMime || ''), blob.size);
                var CHUNK = 512 * 1024;
                for (var off = 0; off < blob.size; off += CHUNK) {
                  var buf = new Uint8Array(await blob.slice(off, Math.min(off + CHUNK, blob.size)).arrayBuffer());
                  var bin = '';
                  for (var i = 0; i < buf.length; i += 32768) {
                    bin += String.fromCharCode.apply(null, buf.subarray(i, Math.min(i + 32768, buf.length)));
                  }
                  bridge.onBlobChunk(dlId, btoa(bin));
                  await new Promise(function(r){ setTimeout(r, 0); });
                }
                bridge.onBlobChunkDone(dlId);
            } catch (e) {
                if (window.MuseContainerBridge && window.MuseContainerBridge.onBlobDownloadFailed) {
                  window.MuseContainerBridge.onBlobDownloadFailed(dlId + '|' + String((e && e.message) || e || 'error'));
                }
              }
            })();
        """.trimIndent()
        webView.post {
            webView.evaluateJavascript(script, null)
        }
    }

    private fun saveDataUrlAsync(
        appContext: Context,
        dataUrl: String,
        suggestedFileName: String,
        fallbackMimeType: String
    ) {
        Thread {
            runCatching {
                val commaIdx = dataUrl.indexOf(',')
                require(commaIdx > 0) { "Format data unduhan tidak valid" }
                val meta = dataUrl.substring(5, commaIdx) // strip "data:"
                val payload = dataUrl.substring(commaIdx + 1)
                val isBase64 = meta.endsWith(";base64", ignoreCase = true)
                val extractedMime = meta.substringBefore(';').trim()
                val mimeType = extractedMime.ifBlank { fallbackMimeType.trim() }
                    .ifBlank { "application/octet-stream" }

                val bytes = if (isBase64) {
                    Base64.decode(payload, Base64.DEFAULT)
                } else {
                    URLDecoder.decode(payload, "UTF-8").toByteArray(Charsets.UTF_8)
                }
                require(bytes.isNotEmpty()) { "File kosong" }

                val finalName = resolveSafeDownloadFileName(suggestedFileName, mimeType)
                toastLong(appContext, "Menyimpan $finalName...")
                val saved = saveBytesToDownloads(appContext, finalName, mimeType, bytes)
                showSaved(appContext, saved, mimeType)
            }.onFailure { err ->
                val msg = err.localizedMessage?.takeIf { it.isNotBlank() } ?: "sebab tidak diketahui"
                toastLong(appContext, "Gagal menyimpan: $msg")
            }
        }.start()
    }

    private fun resolveSafeDownloadFileName(rawName: String, mimeType: String): String {
        val cleaned = rawName.trim()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[\\\\/:*?\"<>|]+"), "_")
            .trim()
        val extFromMime = MimeTypeMap.getSingleton()
            .getExtensionFromMimeType(mimeType.substringBefore(';').trim().lowercase())
            ?.takeIf { it.isNotBlank() }
            ?: when (mimeType.substringBefore(';').trim().lowercase()) {
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx"
                "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
                "text/markdown" -> "md"
                "text/csv" -> "csv"
                "application/json" -> "json"
                "application/pdf" -> "pdf"
                "application/zip" -> "zip"
                else -> null
            }

        val stem = cleaned.substringBeforeLast('.', cleaned)
        val isGeneric = cleaned.isBlank() ||
            stem.equals("downloadfile", ignoreCase = true) ||
            stem.equals("download", ignoreCase = true) ||
            stem.equals("file", ignoreCase = true) ||
            stem.equals("blob", ignoreCase = true) ||
            stem.matches(Regex("^[0-9a-f]{8}-[0-9a-f-]{20,}$", RegexOption.IGNORE_CASE))

        val baseName = if (isGeneric) {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            "muse-$stamp"
        } else {
            cleaned
        }

        if (baseName.endsWith(".bin", ignoreCase = true) && extFromMime != null && extFromMime != "bin") {
            return baseName.dropLast(4) + ".$extFromMime"
        }
        if (!baseName.contains('.') && extFromMime != null) {
            return "$baseName.$extFromMime"
        }
        return baseName
    }

    private fun abortChunkDownload(appContext: Context, dlId: String, message: String) {
        val dl = synchronized(chunkLock) { chunkDownloads.remove(dlId) }
        runCatching { dl?.out?.close() }
        runCatching { dl?.tempFile?.delete() }
        toastLong(appContext, message)
    }

    private fun saveFileToDownloads(appContext: Context, fileName: String, mimeType: String, source: File): SavedDownload {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = appContext.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Tidak bisa membuat file di folder Download")
            try {
                resolver.openOutputStream(itemUri)?.use { out ->
                    source.inputStream().use { it.copyTo(out, 64 * 1024) }
                    out.flush()
                } ?: error("Gagal membuka aliran tulis file")
                values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0)
                val updated = resolver.update(itemUri, values, null, null)
                check(updated > 0) { "File tersimpan tapi tidak bisa ditampilkan di Download" }
                return SavedDownload(itemUri, queryDisplayName(appContext, itemUri) ?: fileName)
            } catch (t: Throwable) {
                runCatching { resolver.delete(itemUri, null, null) }
                throw t
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                ?.takeIf { it.exists() || it.mkdirs() }
                ?: appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: appContext.filesDir
            var target = File(dir, fileName); var suffix = 1
            while (target.exists()) {
                val stem = fileName.substringBeforeLast('.', fileName)
                val ext = fileName.substringAfterLast('.', "")
                target = File(dir, if (ext.isNotEmpty() && fileName.contains('.')) "${stem}_$suffix.$ext" else "${stem}_$suffix")
                suffix++
            }
            source.inputStream().use { input -> FileOutputStream(target).use { input.copyTo(it, 64 * 1024) } }
            runCatching { MediaScannerConnection.scanFile(appContext, arrayOf(target.absolutePath), arrayOf(mimeType), null) }
            return SavedDownload(fileProviderUri(appContext, target), target.name)
        }
    }

    private fun queryDisplayName(appContext: Context, uri: Uri): String? =
        runCatching {
            appContext.contentResolver.query(
                uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
            }
        }.getOrNull()

    private fun fileProviderUri(appContext: Context, file: File): Uri? =
        runCatching {
            FileProvider.getUriForFile(appContext, appContext.packageName + ".fileprovider", file)
        }.getOrNull()

    private fun saveBytesToDownloads(
        appContext: Context,
        fileName: String,
        mimeType: String,
        bytes: ByteArray
    ): SavedDownload {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = appContext.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Tidak bisa membuat file di folder Download")
            try {
                resolver.openOutputStream(itemUri)?.use { out ->
                    out.write(bytes)
                    out.flush()
                } ?: error("Gagal membuka aliran tulis file")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                val updated = resolver.update(itemUri, values, null, null)
                check(updated > 0) { "File tersimpan tapi tidak bisa ditampilkan di Download" }
                return SavedDownload(itemUri, queryDisplayName(appContext, itemUri) ?: fileName)
            } catch (t: Throwable) {
                runCatching { resolver.delete(itemUri, null, null) }
                throw t
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                ?.takeIf { it.exists() || it.mkdirs() }
                ?: appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: appContext.filesDir
            var target = File(dir, fileName)
            var suffix = 1
            while (target.exists()) {
                val stem = fileName.substringBeforeLast('.', fileName)
                val ext = fileName.substringAfterLast('.', "")
                target = File(dir, if (ext.isNotEmpty() && fileName.contains('.')) "${stem}_$suffix.$ext" else "${stem}_$suffix")
                suffix++
            }
            FileOutputStream(target).use { out ->
                out.write(bytes)
                out.flush()
            }
            runCatching {
                MediaScannerConnection.scanFile(appContext, arrayOf(target.absolutePath), arrayOf(mimeType), null)
            }
            return SavedDownload(fileProviderUri(appContext, target), target.name)
        }
    }

    fun pauseOtherWebViews(exceptId: String? = null) {
        cachedWebViews.forEach { (id, webView) ->
            if (id != exceptId) {
                runCatching { webView.onPause() }
            }
        }
    }

    fun pauseAllWebViews(exceptIds: Set<String> = emptySet()) {
        cachedWebViews.forEach { (id, webView) ->
            if (id !in exceptIds) {
                runCatching { webView.onPause() }
            }
        }
    }

    fun nudgeWarmWebViews(accountIds: Set<String>) {
        if (frozen) return
        accountIds.forEach { id ->
            val webView = cachedWebViews[id] ?: return@forEach
            runCatching {
                webView.resumeTimers()
                webView.onResume()
                nudgeWebViewPaint(webView)
                webView.evaluateJavascript("window.dispatchEvent(new Event('focus'));", null)
            }
        }
    }

    fun resumeActiveWebView(accountId: String) {
        val webView = cachedWebViews[accountId] ?: return
        runCatching {
            setWebViewFocusability(webView, allowFocus = true)
            nudgeWebViewPaint(webView)
        }
    }

    fun resumeAllWarmWebViews() {
        if (frozen) return
        cachedWebViews.values.forEach { webView ->
            runCatching {
                webView.resumeTimers()
                webView.onResume()
            }
        }
    }

    private fun setWebViewFocusability(webView: WebView, allowFocus: Boolean) {
        if (!allowFocus) {
            webView.clearFocus()
        }
        webView.isFocusable = allowFocus
        webView.isFocusableInTouchMode = allowFocus
        webView.descendantFocusability = if (allowFocus) {
            ViewGroup.FOCUS_BEFORE_DESCENDANTS
        } else {
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
    }

    fun attachToBackgroundHost(accountId: String, host: ViewGroup) {
        val webView = cachedWebViews[accountId] ?: return
        runCatching {
            setWebViewFocusability(webView, allowFocus = false)
            val currentParent = webView.parent as? ViewGroup
            if (currentParent !== host) {
                currentParent?.removeView(webView)
                host.addView(
                    webView,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
            }
            webView.visibility = View.VISIBLE
            if (frozen) {
                webView.stopLoading()
                webView.onPause()
                webView.pauseTimers()
            } else {
                webView.resumeTimers()
                webView.onResume()
                nudgeWebViewPaint(webView)
            }
            setAccountBackgroundState(accountId, inBackground = true)
        }
    }

    fun setAccountBackgroundState(accountId: String, inBackground: Boolean) {
        val webView = cachedWebViews[accountId] ?: return
        runCatching {
            webView.evaluateJavascript(
                "window.__museSetBackground && window.__museSetBackground($inBackground);",
                null
            )
        }
    }

    fun resetUnreadBaseline(accountId: String) {
        val webView = cachedWebViews[accountId] ?: return
        runCatching {
            webView.post {
                webView.evaluateJavascript(
                    "window.__museResetUnreadBaseline && window.__museResetUnreadBaseline();",
                    null
                )
            }
        }
    }

    fun syncAccountUsageById(accountId: String): Boolean {
        val webView = cachedWebViews[accountId] ?: return false
        scanUsageNow(webView)
        return true
    }

    private fun nudgeWebViewPaint(webView: WebView) {
        if (frozen) return
        webView.resumeTimers()
        webView.onResume()
        webView.post {
            webView.requestLayout()
            webView.invalidate()
            webView.evaluateJavascript(
                "(function(){try{requestAnimationFrame(function(){if(document.documentElement){document.documentElement.style.opacity='0.999';requestAnimationFrame(function(){document.documentElement.style.opacity='';});}});}catch(e){}})()",
                null
            )
        }
    }

    private fun evictOldestWarmIfNeeded(exceptId: String) {
        while (cachedWebViews.size >= MAX_WARM_WEBVIEWS) {
            val victim = cachedWebViews.keys.firstOrNull { it != exceptId } ?: break
            destroyWebView(victim, clearCache = false)
        }
    }

    fun flushAllCookies() {
        if (isMultiProfileSupported) {
            val store = ProfileStore.getInstance()
            cachedWebViews.keys.forEach { id ->
                runCatching { store.getProfile(id)?.cookieManager?.flush() }
            }
        } else {
            runCatching { CookieManager.getInstance().flush() }
        }
    }

    fun destroyWebView(profileId: String, clearCache: Boolean = true) {
        progressCallbacks.remove(profileId)
        usageCallbacks.remove(profileId)
        syncFailedCallbacks.remove(profileId)
        rendererGoneCallbacks.remove(profileId)
        val webView = cachedWebViews.remove(profileId) ?: return
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.clearHistory()
        if (clearCache) {
            webView.clearCache(true)
        }
        webView.removeAllViews()
        webView.destroy()
    }

    fun resetOrDeleteProfile(profileId: String) {
        destroyWebView(profileId, clearCache = true)

        if (isMultiProfileSupported) {
            val profileStore = ProfileStore.getInstance()
            val profile = runCatching { profileStore.getProfile(profileId) }.getOrNull()
            if (profile != null) {
                profile.cookieManager.removeAllCookies(null)
                profile.cookieManager.flush()
                profile.webStorage.deleteAllData()
                runCatching { profileStore.deleteProfile(profileId) }
            }
        } else {
            val cookieManager = CookieManager.getInstance()
            cookieManager.removeAllCookies(null)
            cookieManager.flush()
            WebStorage.getInstance().deleteAllData()
        }
    }

    fun destroyAll() {
        val keys = cachedWebViews.keys.toList()
        keys.forEach { destroyWebView(it, clearCache = false) }
    }

    fun getSavedOrDefaultUrl(context: Context, account: MuseAccount): String =
        resolveInitialUrl(context, account)

    private fun saveLastMuseUrl(context: Context, accountId: String, rawUrl: String?) {
        val url = rawUrl?.trim() ?: return
        if (!isTrustedMuseUrl(url)) return
        if (isTransientMuseAuthOrCallbackUrl(url)) return
        context.applicationContext
            .getSharedPreferences(PREFS_LAST_URLS, Context.MODE_PRIVATE)
            .edit()
            .putString(accountId, url)
            .apply()
    }

    fun returnToMuseChat(
        context: Context,
        accountId: String,
        fallbackUrl: String = "https://muse.ai/",
        showToast: Boolean = false
    ) {
        val saved = context.applicationContext
            .getSharedPreferences(PREFS_LAST_URLS, Context.MODE_PRIVATE)
            .getString(accountId, null)
            ?.trim()
        val targetUrl = if (
            !saved.isNullOrBlank() &&
            isTrustedMuseUrl(saved) &&
            !isTransientMuseAuthOrCallbackUrl(saved)
        ) {
            saved
        } else {
            fallbackUrl
        }
        mainHandler.post {
            val webView = cachedWebViews[accountId] ?: return@post
            if (showToast) {
                Toast.makeText(context.applicationContext, "Terhubung, kembali ke chat Muse...", Toast.LENGTH_SHORT).show()
            }
            webView.loadUrl(targetUrl)
        }
    }

    fun clearSavedUrl(context: Context, accountId: String) {
        context.applicationContext
            .getSharedPreferences(PREFS_LAST_URLS, Context.MODE_PRIVATE)
            .edit()
            .remove(accountId)
            .apply()
    }

    fun scanUsageNow(webView: WebView) {
        webView.evaluateJavascript(USAGE_OBSERVER_JS) {
            webView.evaluateJavascript("window.__museSyncUsageNow && window.__museSyncUsageNow(true)", null)
        }
    }

    private inner class MuseUsageBridge(
        private val appContext: Context,
        private val accountId: String,
        private val ownerWebViewRef: WeakReference<WebView>
    ) {
        private fun ownerWebView(): WebView? = ownerWebViewRef.get()

        // CLEAN BUILD: data akun/usage hanya dijawab untuk halaman muse.ai.
        // URL dibaca dari WebView pemilik bridge ini, bukan cache akun.
        private fun trusted(): Boolean {
            val currentUrl = ownerWebView()?.url
            val host = runCatching { Uri.parse(currentUrl ?: "").host?.lowercase() }.getOrNull()
            return host == "muse.ai" || (host?.endsWith(".muse.ai") == true)
        }

        // Unduhan TIDAK disyaratkan halaman aktif, host terisi, atau host
        // muse.ai. Bridge hanya dipasang pada WebView akun ini dan popup
        // pratinjau/tab media anaknya; kepemilikan WebView itulah batasnya.
        // Saat pratinjau media dibuka, URL WebView utama/cache bisa kosong
        // (toast v35: host kosong), padahal tombol Simpan sah dari akun ini.
        // Karena itu blob/data/chunk dari bridge pemilik diterima langsung.
        @JavascriptInterface
        fun onUrlChanged(url: String) {
            if (!trusted()) return
            saveLastMuseUrl(appContext, accountId, url)
        }

        @JavascriptInterface
        fun onConnectorComplete(reason: String) {
            if (!trusted()) return
            returnToMuseChat(appContext, accountId, showToast = reason == "connected")
        }

        @JavascriptInterface
        fun onBlobDownloadData(dataUrl: String, suggestedFileName: String, mimeType: String) {
            saveDataUrlAsync(
                appContext = appContext,
                dataUrl = dataUrl,
                suggestedFileName = suggestedFileName,
                fallbackMimeType = mimeType
            )
        }

        @JavascriptInterface
        fun onBlobChunkStart(dlId: String, suggestedFileName: String, mimeType: String, totalBytes: Long) {
            val mime = mimeType.ifBlank { "application/octet-stream" }
            val finalName = resolveSafeDownloadFileName(suggestedFileName, mime)
            if (totalBytes <= 0) {
                toastLong(appContext, "Gagal menyimpan $finalName: file kosong")
                return
            }
            synchronized(chunkLock) {
                runCatching {
                    val temp = File.createTempFile("muse_dl_", ".part", appContext.cacheDir)
                    chunkDownloads[dlId] = ChunkDownload(temp, FileOutputStream(temp), suggestedFileName, mime, finalName)
                }.onFailure { err ->
                    toastLong(appContext, "Gagal menyimpan $finalName: ${err.localizedMessage ?: "tidak bisa mulai"}")
                }.onSuccess {
                    toastLong(appContext, "Menyimpan $finalName...")
                }
            }
        }

        @JavascriptInterface
        fun onBlobChunk(dlId: String, base64Chunk: String) {
            // Sesi dlId bukti start diterima; host tidak dicek ulang di tengah jalan.
            synchronized(chunkLock) {
                val dl = chunkDownloads[dlId] ?: return
                runCatching {
                    val bytes = Base64.decode(base64Chunk, Base64.DEFAULT)
                    dl.out.write(bytes)
                    dl.received += bytes.size
                }.onFailure { err -> abortChunkDownload(appContext, dlId, "Gagal menyimpan ${dl.finalName}: ${err.localizedMessage ?: "gagal menulis file"}") }
            }
        }

        @JavascriptInterface
        fun onBlobChunkDone(dlId: String) {
            val dl = synchronized(chunkLock) { chunkDownloads.remove(dlId) }
            if (dl == null) {
                toastLong(appContext, "Gagal menyimpan: sesi unduhan hilang, coba simpan lagi")
                return
            }
            Thread {
                runCatching {
                    dl.out.flush(); dl.out.close()
                    require(dl.received > 0) { "file kosong" }
                    val mime = dl.mime.ifBlank { "application/octet-stream" }
                    val saved = saveFileToDownloads(appContext, dl.finalName, mime, dl.tempFile)
                    showSaved(appContext, saved, mime)
                }.onFailure { err ->
                    toastLong(
                        appContext,
                        "Gagal menyimpan ${dl.finalName}: ${err.localizedMessage ?: "sebab tidak diketahui"}"
                    )
                }
                runCatching { dl.tempFile.delete() }
            }.start()
        }

        @JavascriptInterface
        fun onBlobUrl(blobUrl: String, suggestedFileName: String) {
            // Ambil blob dari WebView pemilik bridge (utama atau popup
            // pratinjau), bukan WebView cache yang mungkin URL-nya kosong.
            // Cache hanya cadangan bila pemilik sudah terlepas.
            val wv = ownerWebView() ?: cachedWebViews[accountId]
            if (wv == null) {
                toastLong(appContext, "Gagal menyimpan: jendela akun sudah tertutup, buka akunnya lalu coba lagi")
                return
            }
            mainHandler.post {
                // Nama asli dari halaman diteruskan; mime dibaca dari blob-nya,
                // tidak lagi dipaksa video/mp4.
                fetchBlobDownload(
                    context = appContext,
                    webView = wv,
                    blobUrl = blobUrl,
                    contentDisposition = "",
                    mimeType = "",
                    suggestedFileName = suggestedFileName
                )
            }
        }

        @JavascriptInterface
        fun onBlobDownloadFailed(reason: String) {
            val dlId = reason.substringBefore('|', "")
            val cause = reason.substringAfter('|', reason).ifBlank { "sebab tidak diketahui" }
            if (dlId.isNotBlank()) {
                val dl = synchronized(chunkLock) { chunkDownloads.remove(dlId) }
                if (dl != null) {
                    runCatching { dl.out.close() }
                    runCatching { dl.tempFile.delete() }
                    toastLong(appContext, "Gagal menyimpan ${dl.finalName}: $cause")
                    return
                }
            }
            toastLong(appContext, "Gagal menyimpan file dari Muse: $cause")
        }
        @JavascriptInterface
        fun onUsageParsed(jsonPayload: String, isManual: Boolean) {
            if (!trusted()) return
            val parsed = runCatching {
                val obj = JSONObject(jsonPayload)
                MuseUsageQuota(
                    planName = obj.optString("planName", "").trim(),
                    weeklyUsedPercent = if (obj.has("weeklyUsedPercent") && !obj.isNull("weeklyUsedPercent")) {
                        obj.optInt("weeklyUsedPercent").coerceIn(0, 100)
                    } else {
                        null
                    },
                    weeklyResetText = obj.optString("weeklyResetText", "").trim(),
                    additionalUsedPercent = if (obj.has("additionalUsedPercent") && !obj.isNull("additionalUsedPercent")) {
                        obj.optInt("additionalUsedPercent").coerceIn(0, 100)
                    } else {
                        null
                    },
                    additionalLeftText = obj.optString("additionalLeftText", "").trim(),
                    additionalPermanent = obj.optBoolean("additionalPermanent", false),
                    syncedAtEpochMs = System.currentTimeMillis()
                )
            }.getOrNull() ?: return

            if (parsed.weeklyUsedPercent == null && parsed.additionalUsedPercent == null) return

            mainHandler.post {
                usageCallbacks[accountId]?.invoke(parsed, isManual)
            }
        }

        @JavascriptInterface
        fun onSyncFailed() {
            if (!trusted()) return
            mainHandler.post {
                syncFailedCallbacks[accountId]?.invoke()
            }
        }

        @JavascriptInterface
        fun onIdentityDetected(name: String) {
            if (!trusted()) return
            val clean = name.trim()
            if (clean.isEmpty()) return
            postToWebView { identityCallbacks[accountId]?.invoke(clean) }
        }

        @JavascriptInterface
        fun onSessionStatus(vmState: String?, vmName: String?, expired: Boolean) {
            if (!trusted()) return
            val cleanState = vmState?.trim()?.takeIf { it.isNotEmpty() }
            val cleanName = vmName?.trim()?.takeIf { it.isNotEmpty() }
            postToWebView { sessionStatusCallbacks[accountId]?.invoke(cleanState, cleanName, expired) }
        }

        @JavascriptInterface
        fun onIncomingMessage(preview: String) {
            if (!trusted()) return
            val clean = preview.trim()
            postToWebView { incomingMessageCallbacks[accountId]?.invoke(clean) }
        }

        @JavascriptInterface
        fun onWorkingChanged(working: Boolean) {
            if (!trusted()) return
            postToWebView { workingCallbacks[accountId]?.invoke(working) }
        }

        @JavascriptInterface
        fun onApprovalsUpdated(count: Int) {
            if (!trusted()) return
            postToWebView { approvalsCallbacks[accountId]?.invoke(count.coerceAtLeast(0)) }
        }

        @JavascriptInterface
        fun onScheduledTasksUpdated(tasksJson: String) {
            if (!trusted()) return
            val list = runCatching {
                val arr = org.json.JSONArray(tasksJson)
                buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val item = arr.optString(i, "").trim()
                        if (item.isNotEmpty()) add(item)
                    }
                }
            }.getOrDefault(emptyList())
            postToWebView { scheduledTasksCallbacks[accountId]?.invoke(list) }
        }

        private fun postToWebView(block: () -> Unit) {
            mainHandler.post(block)
        }
    }

    companion object {
        /** Kill switch: true = semua WebView akun beku, request latar ditolak. */
        var frozen: Boolean by mutableStateOf(false)
        var frozenReason: String by mutableStateOf("")
        @Volatile var lastWebError: String = ""
        @Volatile var lastConsoleError: String = ""
        @Volatile var lastLoadUrl: String = ""

        private const val MAX_WARM_WEBVIEWS = 3
        private const val PREFS_LAST_URLS = "muse_last_urls"

        internal fun isTrustedMuseUrl(url: String): Boolean {
            val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
            val host = uri.host?.lowercase() ?: return false
            return uri.scheme.equals("https", ignoreCase = true) &&
                (host == "muse.ai" || host.endsWith(".muse.ai"))
        }

        private fun isTransientMuseAuthOrCallbackUrl(url: String): Boolean {
            val lower = url.lowercase()
            return lower.contains("/login") ||
                lower.contains("/signin") ||
                lower.contains("/auth") ||
                lower.contains("/oauth") ||
                lower.contains("/logout") ||
                lower.contains("/callback") ||
                lower.contains("/connected") ||
                lower.contains("/connector") ||
                lower.contains("/integration") ||
                (lower.contains("code=") && lower.contains("state="))
        }

        fun resolveInitialUrl(context: Context, account: MuseAccount): String {
            val saved = context.applicationContext
                .getSharedPreferences(PREFS_LAST_URLS, Context.MODE_PRIVATE)
                .getString(account.id, null)
                ?.trim()
            return if (
                !saved.isNullOrBlank() &&
                isTrustedMuseUrl(saved) &&
                !isTransientMuseAuthOrCallbackUrl(saved)
            ) {
                saved
            } else {
                account.targetUrl
            }
        }
        // Restyle muse.ai web chat to feel like the official app:
        // hide web chrome/sidebar, app-like background, rounded composer.
        // Mode aman v31: HANYA sembunyikan sidebar + link toko.
        // header/nav/main/form/button TIDAK disentuh lagi: aturan agresif
        // v26+ (header,nav display:none, main/form/button global) dicurigai
        // bikin halaman tampak blank di HP user.
        private val APP_STYLE_JS = """
            (function(){
              if (document.getElementById('muse-app-style')) return;
              var st = document.createElement('style');
              st.id = 'muse-app-style';
              st.textContent = [
                'aside, [data-testid*="sidebar" i] { display:none !important; }',
                'a[href*="play.google"], a[href*="apps.apple"] { display:none !important; }'
              ].join('\n');
              document.head.appendChild(st);
            })();
        """.trimIndent()

        // Hook unduhan blob TANPA syarat hostname: pratinjau media bisa
        // ber-host CDN/blob/kosong. Dipasang di WebView akun + popup anaknya;
        // bridge pemiliknya yang menerima, bukan halaman aktif/cache.
        private val BLOB_DOWNLOAD_HOOK_JS = """
            (function() {
              if (window.__museBlobHookInstalled) return;
              window.__museBlobHookInstalled = true;
              window.__museBlobCache = window.__museBlobCache || {};
              window.__museBlobNames = window.__museBlobNames || {};
              try {
                var origCreateObjUrl = URL.createObjectURL.bind(URL);
                var origRevokeObjUrl = URL.revokeObjectURL.bind(URL);
                URL.createObjectURL = function(obj) {
                  var resUrl = origCreateObjUrl(obj);
                  try {
                    if (obj instanceof Blob && typeof resUrl === 'string' && resUrl.indexOf('blob:') === 0) {
                      window.__museBlobCache[resUrl] = { blob: obj, createdAt: Date.now() };
                      var keys = Object.keys(window.__museBlobCache);
                      if (keys.length > 8) {
                        keys.sort(function(a, b) {
                          return (window.__museBlobCache[a].createdAt || 0) - (window.__museBlobCache[b].createdAt || 0);
                        });
                        while (keys.length > 8) {
                          var oldKey = keys.shift();
                          delete window.__museBlobCache[oldKey];
                          delete window.__museBlobNames[oldKey];
                        }
                      }
                    }
                  } catch (e) {}
                  return resUrl;
                };
                URL.revokeObjectURL = function(targetUrl) {
                  if (window.__museBlobCache && window.__museBlobCache[targetUrl]) {
                    setTimeout(function() {
                      try {
                        delete window.__museBlobCache[targetUrl];
                        delete window.__museBlobNames[targetUrl];
                        origRevokeObjUrl(targetUrl);
                      } catch (e) {}
                    }, 12000);
                    return;
                  }
                  origRevokeObjUrl(targetUrl);
                };
                var origAnchorClick = HTMLAnchorElement.prototype.click;
                HTMLAnchorElement.prototype.click = function() {
                  try {
                    if (this.href && this.href.indexOf('blob:') === 0) {
                      if (this.download) window.__museBlobNames[this.href] = String(this.download).trim();
                      if (window.MuseContainerBridge && window.MuseContainerBridge.onBlobUrl) {
                        window.MuseContainerBridge.onBlobUrl(this.href, String(this.download || ''));
                        return;
                      }
                    }
                  } catch (e) {}
                  return origAnchorClick.apply(this, arguments);
                };
                document.addEventListener('click', function(ev) {
                  try {
                    var a = ev.target && ev.target.closest ? ev.target.closest('a[href^="blob:"]') : null;
                    if (a && a.href) {
                      if (a.download) window.__museBlobNames[a.href] = String(a.download).trim();
                      if (window.MuseContainerBridge && window.MuseContainerBridge.onBlobUrl) {
                        ev.preventDefault(); ev.stopPropagation();
                        window.MuseContainerBridge.onBlobUrl(a.href, String(a.download || ''));
                      }
                    }
                  } catch (e) {}
                }, true);
              } catch (e) {}
            })();
        """.trimIndent()

        private val USAGE_OBSERVER_JS = """
            (function() {
              if (!location.hostname || !(location.hostname === 'muse.ai' || location.hostname.endsWith('.muse.ai'))) return;

              if (!window.__museVisibilityPatched) {
                window.__museVisibilityPatched = true;
                try {
                  Object.defineProperty(document, 'hidden', { configurable: true, get: function() { return false; } });
                  Object.defineProperty(document, 'visibilityState', { configurable: true, get: function() { return 'visible'; } });
                } catch (e) {}
              }

              if (!window.__museClosePatched) {
                window.__museClosePatched = true;
                try {
                  var origWinClose = typeof window.close === 'function' ? window.close.bind(window) : null;
                  window.close = function() {
                    try {
                      if (window.MuseContainerBridge && window.MuseContainerBridge.onConnectorComplete) {
                        window.MuseContainerBridge.onConnectorComplete('close');
                        return;
                      }
                    } catch (e) {}
                    if (origWinClose) {
                      try { origWinClose(); } catch (e) {}
                    }
                  };
                } catch (e) {}
              }

              if (!window.__museBlobHookInstalled) {
                window.__museBlobHookInstalled = true;
                window.__museBlobCache = {};
                window.__museBlobNames = {};
                try {
                  var origCreateObjUrl = URL.createObjectURL.bind(URL);
                  var origRevokeObjUrl = URL.revokeObjectURL.bind(URL);
                  URL.createObjectURL = function(obj) {
                    var resUrl = origCreateObjUrl(obj);
                    try {
                      if (obj instanceof Blob && typeof resUrl === 'string' && resUrl.indexOf('blob:') === 0) {
                        window.__museBlobCache[resUrl] = { blob: obj, createdAt: Date.now() };
                        var keys = Object.keys(window.__museBlobCache);
                        if (keys.length > 8) {
                          keys.sort(function(a, b) {
                            return (window.__museBlobCache[a].createdAt || 0) - (window.__museBlobCache[b].createdAt || 0);
                          });
                          while (keys.length > 8) {
                            var oldKey = keys.shift();
                            delete window.__museBlobCache[oldKey];
                            delete window.__museBlobNames[oldKey];
                          }
                        }
                      }
                    } catch (e) {}
                    return resUrl;
                  };
                  URL.revokeObjectURL = function(targetUrl) {
                    if (window.__museBlobCache && window.__museBlobCache[targetUrl]) {
                      setTimeout(function() {
                        try {
                          delete window.__museBlobCache[targetUrl];
                          delete window.__museBlobNames[targetUrl];
                          origRevokeObjUrl(targetUrl);
                        } catch (e) {}
                      }, 12000);
                      return;
                    }
                    origRevokeObjUrl(targetUrl);
                  };
                  var origAnchorClick = HTMLAnchorElement.prototype.click;
                  HTMLAnchorElement.prototype.click = function() {
                    try {
                      if (this.href && this.href.indexOf('blob:') === 0) {
                        if (this.download) window.__museBlobNames[this.href] = String(this.download).trim();
                        if (window.MuseContainerBridge && window.MuseContainerBridge.onBlobUrl) {
                          window.MuseContainerBridge.onBlobUrl(this.href, String(this.download || ''));
                          return;
                        }
                      }
                    } catch (e) {}
                    return origAnchorClick.apply(this, arguments);
                  };
                  document.addEventListener('click', function(ev) {
                    try {
                      var a = ev.target && ev.target.closest ? ev.target.closest('a[href^="blob:"]') : null;
                      if (a && a.href) {
                        if (a.download) window.__museBlobNames[a.href] = String(a.download).trim();
                        if (window.MuseContainerBridge && window.MuseContainerBridge.onBlobUrl) {
                          ev.preventDefault(); ev.stopPropagation();
                          window.MuseContainerBridge.onBlobUrl(a.href, String(a.download || ''));
                        }
                      }
                    } catch (e) {}
                  }, true);
                } catch (e) {}
              }

              if (!window.__museUrlTrackerInstalled) {
                window.__museUrlTrackerInstalled = true;
                var notifyUrl = function() {
                  try {
                    if (window.MuseContainerBridge && window.MuseContainerBridge.onUrlChanged) {
                      window.MuseContainerBridge.onUrlChanged(String(location.href || ''));
                    }
                  } catch (e) {}
                };
                var origPush = history.pushState;
                var origReplace = history.replaceState;
                if (origPush) {
                  history.pushState = function() {
                    var r = origPush.apply(this, arguments);
                    notifyUrl();
                    return r;
                  };
                }
                if (origReplace) {
                  history.replaceState = function() {
                    var r = origReplace.apply(this, arguments);
                    notifyUrl();
                    return r;
                  };
                }
                window.addEventListener('popstate', notifyUrl);
                notifyUrl();
              }

              var FALLBACK_SUB_ACTION_ID = '406cd44441421b58cea8309747129141947de9f499';

              function parseSubscriptionObject(sub) {
                if (!sub || typeof sub !== 'object') return null;
                var usage = sub.usage || {};
                var weeklyPct = typeof usage.percentUsed === 'number' ? Math.round(usage.percentUsed) : null;
                if (weeklyPct === null && typeof sub.usageRowValueLabel === 'string') {
                  var wm = sub.usageRowValueLabel.match(/(\d{1,3})\s*%/);
                  if (wm) weeklyPct = parseInt(wm[1], 10);
                }

                var resetText = '';
                if (typeof sub.statusSubtitle === 'string' && sub.statusSubtitle.trim()) {
                  resetText = sub.statusSubtitle
                    .replace(/^weekly\s+limit\s+resets?(?:\s+on)?\s+/i, '')
                    .replace(/^resets?(?:\s+on)?\s+/i, '')
                    .trim();
                } else if (typeof usage.resetsAt === 'number' && usage.resetsAt > 0) {
                  try {
                    var d = new Date(usage.resetsAt * 1000);
                    resetText = d.toLocaleDateString('en-US', { month: 'short', day: 'numeric' });
                  } catch (e) {}
                }

                var planName = '';
                if (typeof sub.usageRowLabel === 'string' && sub.usageRowLabel.trim()) {
                  planName = sub.usageRowLabel.trim();
                } else if (sub.tier && typeof sub.tier.name === 'string') {
                  planName = sub.tier.name.trim();
                }

                var addPct = null;
                var addLeft = '';
                if (typeof sub.topupRowValueLabel === 'string' && sub.topupRowValueLabel.trim()) {
                  var am = sub.topupRowValueLabel.match(/(\d{1,3})\s*%\s*used(?:\s*\(([^)]+)\))?/i);
                  if (am) {
                    addPct = parseInt(am[1], 10);
                    if (am[2]) addLeft = am[2].trim();
                  } else {
                    addLeft = sub.topupRowValueLabel.trim();
                  }
                }
                if (addPct === null && typeof sub.topupTotal === 'number' && sub.topupTotal > 0 && typeof sub.topupBalance === 'number') {
                  addPct = Math.max(0, Math.min(100, Math.round((1 - (sub.topupBalance / sub.topupTotal)) * 100)));
                }
                var addPermanent = !!(
                  (typeof sub.topupTotal === 'number' && sub.topupTotal > 0) ||
                  (typeof sub.topupBalance === 'number' && sub.topupBalance > 0) ||
                  (typeof sub.topupRowLabel === 'string' && sub.topupRowLabel.trim())
                );

                if (weeklyPct === null && addPct === null) return null;
                return {
                  planName: planName,
                  weeklyUsedPercent: weeklyPct,
                  weeklyResetText: resetText,
                  additionalUsedPercent: addPct,
                  additionalLeftText: addLeft,
                  additionalPermanent: addPermanent
                };
              }

              function parseRscText(text) {
                if (!text || text.indexOf('"subscription"') === -1) return null;
                var lines = text.split(/\r?\n/);
                for (var i = 0; i < lines.length; i++) {
                  var line = lines[i].trim();
                  var colonIdx = line.indexOf(':');
                  var jsonPart = colonIdx > 0 && colonIdx <= 4 ? line.slice(colonIdx + 1) : line;
                  if (jsonPart.charAt(0) !== '{') continue;
                  try {
                    var parsed = JSON.parse(jsonPart);
                    if (parsed && parsed.subscription) {
                      return parseSubscriptionObject(parsed.subscription);
                    }
                  } catch (e) {}
                }
                return null;
              }

              function extractDomUsage() {
                var body = document.body;
                if (!body) return null;
                var rawText = body.innerText || '';
                if (!rawText || (rawText.indexOf('% used') === -1 && rawText.indexOf('Weekly limit') === -1)) {
                  return null;
                }

                var lines = rawText.split(/\r?\n/).map(function(s) { return s.trim(); }).filter(Boolean);
                var usageIdx = -1;
                for (var i = 0; i < lines.length; i++) {
                  if (/^usage$/i.test(lines[i])) {
                    usageIdx = i;
                    break;
                  }
                }

                var slice = usageIdx >= 0 ? lines.slice(usageIdx + 1, usageIdx + 24) : lines;
                var endIdx = slice.length;
                for (var j = 0; j < slice.length; j++) {
                  if (/^(language|appearance|meta account|redeem invite code)$/i.test(slice[j])) {
                    endIdx = j;
                    break;
                  }
                }
                var block = slice.slice(0, endIdx);
                var addIdx = -1;
                for (var k = 0; k < block.length; k++) {
                  if (/additional\s+tokens/i.test(block[k])) {
                    addIdx = k;
                    break;
                  }
                }

                var weeklyLines = addIdx >= 0 ? block.slice(0, addIdx) : block;
                var addLines = addIdx >= 0 ? block.slice(addIdx) : [];

                var weeklyText = weeklyLines.join('\n');
                var addText = addLines.join('\n');

                var weeklyPctMatch = weeklyText.match(/(\d{1,3})\s*%\s*used/i);
                var weeklyResetMatch = weeklyText.match(/weekly\s+limit\s+resets?(?:\s+on)?\s+([^\n]+)/i);
                var planName = '';
                for (var p = 0; p < weeklyLines.length; p++) {
                  var line = weeklyLines[p];
                  if (/%|\bweekly\b|\bupgrade\b|\bnever expires\b/i.test(line)) continue;
                  if (line.length >= 2 && line.length <= 36) {
                    planName = line;
                    break;
                  }
                }

                var addPctMatch = addText.match(/(\d{1,3})\s*%\s*used(?:\s*\(([^)]+)\))?/i);
                var addLeftMatch = addText.match(/\(([^)]*(?:left|tokens)[^)]*)\)/i);
                var addPermanent = /never\s+expires/i.test(addText);

                var weeklyPct = weeklyPctMatch ? parseInt(weeklyPctMatch[1], 10) : null;
                var addPct = addPctMatch ? parseInt(addPctMatch[1], 10) : null;
                if (weeklyPct === null && addPct === null) return null;

                return {
                  planName: planName,
                  weeklyUsedPercent: weeklyPct,
                  weeklyResetText: weeklyResetMatch ? weeklyResetMatch[1].trim() : '',
                  additionalUsedPercent: addPct,
                  additionalLeftText: addPctMatch && addPctMatch[2]
                    ? addPctMatch[2].trim()
                    : (addLeftMatch ? addLeftMatch[1].trim() : ''),
                  additionalPermanent: addPermanent
                };
              }

              function emitQuota(parsed, isManual) {
                if (!parsed) return false;
                var key = JSON.stringify(parsed);
                if (isManual || window.__museLastUsagePayload !== key) {
                  window.__museLastUsagePayload = key;
                  if (window.MuseContainerBridge && window.MuseContainerBridge.onUsageParsed) {
                    window.MuseContainerBridge.onUsageParsed(key, !!isManual);
                  }
                }
                return true;
              }

              async function resolveSubscriptionActionId() {
                if (window.__museSubActionId) return window.__museSubActionId;
                try {
                  var scripts = document.querySelectorAll('script[src*="/_next/static/"]');
                  for (var i = 0; i < scripts.length; i++) {
                    var src = scripts[i].src;
                    if (!src) continue;
                    try {
                      var res = await window.__museRawFetch(src, { cache: 'force-cache' });
                      var txt = await res.text();
                      var m = txt.match(/["']([0-9a-f]{40,42})["'][^;\n]{0,120}"fetchSubscriptionAction"/);
                      if (m && m[1]) {
                        window.__museSubActionId = m[1];
                        return m[1];
                      }
                    } catch (e) {}
                  }
                } catch (e) {}
                return FALLBACK_SUB_ACTION_ID;
              }

              async function fetchQuotaDirect(isManual) {
                if (window.__museQuotaFetching) return false;
                window.__museQuotaFetching = true;
                try {
                  var actionId = await resolveSubscriptionActionId();
                  var endpoints = [location.pathname || '/', '/'];
                  for (var ei = 0; ei < endpoints.length; ei++) {
                    var res = await window.__museRawFetch(endpoints[ei], {
                      method: 'POST',
                      credentials: 'include',
                      headers: {
                        'Accept': 'text/x-component',
                        'Content-Type': 'text/plain;charset=UTF-8',
                        'Next-Action': actionId
                      },
                      body: JSON.stringify([{ includeAgreement: false }])
                    });
                    if (res && res.ok) {
                      var txt = await res.text();
                      var parsed = parseRscText(txt);
                      if (parsed) {
                        return emitQuota(parsed, isManual);
                      }
                    }
                  }
                } catch (e) {
                } finally {
                  window.__museQuotaFetching = false;
                }
                return false;
              }

              window.__museSyncUsageNow = async function(isManual) {
                var ok = await fetchQuotaDirect(isManual);
                if (!ok) {
                  var domParsed = extractDomUsage();
                  ok = emitQuota(domParsed, isManual);
                }
                if (!ok && isManual && window.MuseContainerBridge && window.MuseContainerBridge.onSyncFailed) {
                  window.MuseContainerBridge.onSyncFailed();
                }
                return ok;
              };

              if (!window.__museRawFetch) {
                window.__museRawFetch = window.fetch.bind(window);
                window.fetch = async function() {
                  var args = arguments;
                  var url = typeof args[0] === 'string' ? args[0] : (args[0] && args[0].url) || '';
                  var res = await window.__museRawFetch.apply(window, args);
                  try {
                    if (url && url.indexOf('/api/session') !== -1) {
                      var sClone = res.clone();
                      sClone.json().then(function(sData) {
                        if (window.MuseContainerBridge && window.MuseContainerBridge.onSessionStatus) {
                          window.MuseContainerBridge.onSessionStatus(
                            sData && (sData.vm_state || sData.status) ? String(sData.vm_state || sData.status) : '',
                            sData && sData.vm_name ? String(sData.vm_name) : '',
                            res.status === 401
                          );
                        }
                      }).catch(function() {
                        if (res.status === 401 && window.MuseContainerBridge && window.MuseContainerBridge.onSessionStatus) {
                          window.MuseContainerBridge.onSessionStatus('', '', true);
                        }
                      });
                    } else if (res.status === 401 && url && url.indexOf('muse.ai') !== -1) {
                      if (window.MuseContainerBridge && window.MuseContainerBridge.onSessionStatus) {
                        window.MuseContainerBridge.onSessionStatus('', '', true);
                      }
                    }
                    if (url && (url === '/' || url.indexOf('muse.ai/') !== -1) && url.indexOf('/api/falco') === -1) {
                      var clone = res.clone();
                      clone.text().then(function(txt) {
                        var subParsed = parseRscText(txt);
                        if (subParsed) {
                          emitQuota(subParsed, false);
                        } else if (/\/api\/hatch\/.*(chat|message|run|agent|stream)/i.test(url)) {
                          if (window.__musePostChatTimer) clearTimeout(window.__musePostChatTimer);
                          window.__musePostChatTimer = setTimeout(function() {
                            window.__museSyncUsageNow(false);
                          }, 2200);
                        }
                      }).catch(function() {});
                    }
                  } catch (e) {}
                  return res;
                };
              }

              if (!window.__museUsageObserverInstalled) {
                window.__museUsageObserverInstalled = true;
                var timer = null;
                var observer = new MutationObserver(function() {
                  if (timer) clearTimeout(timer);
                  timer = setTimeout(function() {
                    var domParsed = extractDomUsage();
                    if (domParsed) emitQuota(domParsed, false);
                  }, 500);
                });
                if (document.body) {
                  observer.observe(document.body, { childList: true, subtree: true, characterData: true });
                }
              }

              if (!window.__museExtendedObserversInstalled) {
                window.__museExtendedObserversInstalled = true;
                window.__musePageSettled = false;
                window.__museInBackground = false;
                window.__museBgBaselineText = '';
                window.__museBgLastEmittedText = '';
                window.__museBgPollTimer = null;
                window.__museLastAssistantCount = 0;
                window.__museLastAssistantText = '';
                window.__musePendingPreview = '';
                window.__museReplyDebounce = null;
                window.__museLastIdentity = '';
                window.__museLastApprovals = -1;
                window.__museLastTasksJson = '';
                window.__museLastWorking = false;
                setInterval(function() {
                  try {
                    var working = false;
                    var stopBtn = document.querySelector(
                      'button[aria-label*="stop" i], button[aria-label*="cancel" i], ' +
                      '[data-testid*="stop" i], [data-testid*="cancel-generation" i]');
                    if (stopBtn && stopBtn.offsetParent !== null) working = true;
                    if (!working) {
                      var main = document.querySelector('main');
                      var txt = main ? String(main.innerText || '').slice(-600) : '';
                      if (/generating|working\.\.\.|thinking\.\.\.|membuat gambar|membuat video/i.test(txt)) working = true;
                    }
                    if (working !== window.__museLastWorking) {
                      window.__museLastWorking = working;
                      if (window.MuseContainerBridge && window.MuseContainerBridge.onWorkingChanged) {
                        window.MuseContainerBridge.onWorkingChanged(working);
                      }
                    }
                  } catch (e) {}
                }, 1200);

                function queryAssistantNodes() {
                  var primary = document.querySelectorAll(
                    '[data-message-item][data-message-role="assistant"], ' +
                    '[data-message-author-role="assistant"], ' +
                    '[data-testid*="assistant-message" i], ' +
                    '[aria-label*="Assistant message" i], ' +
                    '[data-role="assistant"]'
                  );
                  if (primary && primary.length > 0) return primary;
                  return document.querySelectorAll('main [class*="prose"], main article');
                }

                function extractCleanText(el) {
                  if (!el) return '';
                  return String(el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim();
                }

                function getReadableBodyText() {
                  try {
                    var root = document.querySelector('main') || document.body;
                    if (!root) return '';
                    var raw = String(root.innerText || '').replace(/\b\d{1,2}:\d{2}(?::\d{2})?\b/g, '').replace(/\s+/g, ' ').trim();
                    return raw;
                  } catch (e) {
                    return '';
                  }
                }

                function checkBackgroundBodyDelta() {
                  try {
                    if (!window.__museInBackground || !window.__museBgReady || !window.__musePageSettled) return;
                    // When structured assistant message nodes exist, rely strictly on detectIncomingAssistant()
                    // so UI banners, hydration, status text, or modals never trigger false unread badges.
                    var structuredNodes = queryAssistantNodes();
                    if (structuredNodes && structuredNodes.length > 0) return;
                    var nowText = getReadableBodyText();
                    if (!nowText) return;
                    if (!window.__museBgBaselineText || window.__museBgBaselineText.length < 20) {
                      window.__museBgBaselineText = nowText;
                      window.__museBgLastEmittedText = nowText.slice(-140);
                      return;
                    }
                    // Only trigger when genuinely new reply text is added (length grows by >= 20 chars)
                    var grew = nowText.length - window.__museBgBaselineText.length >= 20;
                    var tailNow = nowText.slice(-140);
                    if (grew && tailNow !== window.__museBgLastEmittedText) {
                      window.__museBgBaselineText = nowText;
                      window.__museBgLastEmittedText = tailNow;
                      if (window.MuseContainerBridge && window.MuseContainerBridge.onIncomingMessage) {
                        window.MuseContainerBridge.onIncomingMessage(tailNow);
                      }
                    }
                  } catch (e) {}
                }

                window.__museResetUnreadBaseline = function() {
                  try {
                    if (window.__museReplyDebounce) {
                      clearTimeout(window.__museReplyDebounce);
                      window.__museReplyDebounce = null;
                    }
                    var msgs = queryAssistantNodes();
                    window.__museLastAssistantCount = msgs.length;
                    window.__museLastAssistantText = msgs.length > 0 ? extractCleanText(msgs[msgs.length - 1]) : '';
                    window.__museBgBaselineText = getReadableBodyText();
                    window.__museBgLastEmittedText = window.__museBgBaselineText.slice(-140);
                  } catch (e) {}
                };

                window.__museSetBackground = function(inBg) {
                  window.__museInBackground = !!inBg;
                  window.__museBgReady = false;
                  if (window.__museBgPollTimer) {
                    clearInterval(window.__museBgPollTimer);
                    window.__museBgPollTimer = null;
                  }
                  if (window.__museBgArmTimer) {
                    clearTimeout(window.__museBgArmTimer);
                    window.__museBgArmTimer = null;
                  }
                  if (window.__museReplyDebounce) {
                    clearTimeout(window.__museReplyDebounce);
                    window.__museReplyDebounce = null;
                  }
                  if (window.__museInBackground) {
                    // Snapshot baseline immediately and re-snapshot after settle so hydration/transitions are ignored
                    window.__museResetUnreadBaseline();
                    window.__museBgArmTimer = setTimeout(function() {
                      if (!window.__museInBackground) return;
                      window.__museResetUnreadBaseline();
                      window.__museBgReady = true;
                      window.__museBgPollTimer = setInterval(checkBackgroundBodyDelta, 1500);
                    }, 1200);
                  } else {
                    window.__museBgBaselineText = '';
                    window.__museBgLastEmittedText = '';
                    var msgs = queryAssistantNodes();
                    window.__museLastAssistantCount = msgs.length;
                    window.__museLastAssistantText = msgs.length > 0 ? extractCleanText(msgs[msgs.length - 1]) : '';
                  }
                };

                function probeSessionOnce() {
                  try {
                    if (window.__museSessionProbed) return;
                    window.__museSessionProbed = true;
                    window.__museRawFetch('/api/session', { credentials: 'include' }).then(function(r) {
                      if (!r.ok) {
                        if (r.status === 401 && window.MuseContainerBridge && window.MuseContainerBridge.onSessionStatus) {
                          window.MuseContainerBridge.onSessionStatus('', '', true);
                        }
                        return null;
                      }
                      return r.json();
                    }).then(function(sData) {
                      if (sData && window.MuseContainerBridge && window.MuseContainerBridge.onSessionStatus) {
                        var st = sData.vm_state || sData.status || (sData.vm && sData.vm.state) || '';
                        var nm = sData.vm_name || (sData.vm && sData.vm.name) || '';
                        if (st || nm) {
                          window.MuseContainerBridge.onSessionStatus(String(st), String(nm), false);
                        }
                      }
                    }).catch(function() {});
                  } catch (e) {}
                }

                function detectIdentity() {
                  try {
                    var t = document.title || '';
                    var m = t.match(/Chat\s*[—\-]\s*(.+)$/i);
                    var name = m && m[1] ? m[1].trim() : '';
                    if (!name) {
                      var idEl = document.querySelector('[data-testid="hatch-status-panel-sliding-surface"] [data-testid*="identity"], header [data-testid*="user"]');
                      if (idEl && idEl.textContent) name = idEl.textContent.trim().split('\n')[0].trim();
                    }
                    if (name && name !== window.__museLastIdentity && window.MuseContainerBridge && window.MuseContainerBridge.onIdentityDetected) {
                      window.__museLastIdentity = name;
                      window.MuseContainerBridge.onIdentityDetected(name);
                    }
                  } catch (e) {}
                }

                function detectPanelState() {
                  try {
                    var panel = document.querySelector('[data-testid="hatch-status-panel-sliding-surface"]');
                    if (!panel) return;
                    var text = panel.innerText || '';
                    var apprMatch = text.match(/Approvals?\s*\(?(\d+)\)?/i);
                    var apprCount = apprMatch ? parseInt(apprMatch[1], 10) : 0;
                    if (apprCount !== window.__museLastApprovals && window.MuseContainerBridge && window.MuseContainerBridge.onApprovalsUpdated) {
                      window.__museLastApprovals = apprCount;
                      window.MuseContainerBridge.onApprovalsUpdated(apprCount);
                    }
                    var tasks = [];
                    var headings = panel.querySelectorAll('h3');
                    for (var i = 0; i < headings.length; i++) {
                      var ht = (headings[i].textContent || '').trim();
                      if (/scheduled tasks?/i.test(ht)) {
                        tasks.push(ht);
                        var nextEl = headings[i].nextElementSibling;
                        if (nextEl) {
                          var items = nextEl.querySelectorAll('li, [role="listitem"], p');
                          for (var j = 0; j < items.length && tasks.length < 6; j++) {
                            var it = (items[j].textContent || '').trim();
                            if (it) tasks.push(it);
                          }
                        }
                      }
                    }
                    var tJson = JSON.stringify(tasks);
                    if (tJson !== window.__museLastTasksJson && window.MuseContainerBridge && window.MuseContainerBridge.onScheduledTasksUpdated) {
                      window.__museLastTasksJson = tJson;
                      window.MuseContainerBridge.onScheduledTasksUpdated(tJson);
                    }
                  } catch (e) {}
                }

                function detectIncomingAssistant() {
                  try {
                    if (!window.__museInBackground) return;
                    var msgs = queryAssistantNodes();
                    var count = msgs.length;
                    var last = count > 0 ? msgs[count - 1] : null;
                    var lastText = extractCleanText(last);

                    if (!window.__musePageSettled) {
                      window.__museLastAssistantCount = count;
                      window.__museLastAssistantText = lastText;
                      return;
                    }

                    var countIncreased = count > window.__museLastAssistantCount;
                    var textChangedSignificantly = count > 0 &&
                      lastText.length >= 6 &&
                      lastText !== window.__museLastAssistantText &&
                      (lastText.length - window.__museLastAssistantText.length >= 6 || countIncreased);

                    if (countIncreased || textChangedSignificantly) {
                      window.__museLastAssistantCount = count;
                      window.__musePendingPreview = lastText.slice(0, 140) || 'Pesan baru dari Muse';
                      if (window.__museReplyDebounce) clearTimeout(window.__museReplyDebounce);
                      window.__museReplyDebounce = setTimeout(function() {
                        var latestMsgs = queryAssistantNodes();
                        var latestEl = latestMsgs.length > 0 ? latestMsgs[latestMsgs.length - 1] : null;
                        var finalText = extractCleanText(latestEl) || window.__musePendingPreview;
                        if (finalText && finalText !== window.__museLastAssistantText) {
                          window.__museLastAssistantText = finalText;
                          if (window.MuseContainerBridge && window.MuseContainerBridge.onIncomingMessage) {
                            window.MuseContainerBridge.onIncomingMessage(finalText.slice(0, 140));
                          }
                        }
                      }, 1400);
                    }
                  } catch (e) {}
                }

                if (window.Notification && !window.__museNotifHooked) {
                  window.__museNotifHooked = true;
                  var OrigNotif = window.Notification;
                  window.Notification = function(title, opts) {
                    try {
                      var body = (opts && opts.body) ? String(opts.body) : String(title || '');
                      if (window.MuseContainerBridge && window.MuseContainerBridge.onIncomingMessage) {
                        window.MuseContainerBridge.onIncomingMessage(body.slice(0, 140));
                      }
                    } catch (e) {}
                    return new OrigNotif(title, opts);
                  };
                  window.Notification.permission = OrigNotif.permission;
                  window.Notification.requestPermission = OrigNotif.requestPermission ? OrigNotif.requestPermission.bind(OrigNotif) : undefined;
                }

                function detectConnectorComplete() {
                  try {
                    if (window.__museConnectorReturnScheduled) return;
                    if (document.querySelector('textarea, [contenteditable="true"]')) return;
                    var bodyText = String((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').trim();
                    if (!bodyText || bodyText.length > 420) return;
                    var lower = bodyText.toLowerCase();
                    var isConnectedId = lower.indexOf('terhubung') !== -1 && (
                      lower.indexOf('aplikasi terhubung') !== -1 ||
                      lower.indexOf('meminta muse') !== -1 ||
                      lower.indexOf('tutup jendela') !== -1 ||
                      lower.indexOf('tutup tab') !== -1
                    );
                    var isConnectedEn = lower.indexOf('connected') !== -1 && (
                      lower.indexOf('connected apps') !== -1 ||
                      lower.indexOf('ask muse') !== -1 ||
                      lower.indexOf('close this window') !== -1 ||
                      lower.indexOf('close this tab') !== -1
                    );
                    if (isConnectedId || isConnectedEn) {
                      window.__museConnectorReturnScheduled = true;
                      setTimeout(function() {
                        if (!document.querySelector('textarea, [contenteditable="true"]') &&
                            window.MuseContainerBridge && window.MuseContainerBridge.onConnectorComplete) {
                          window.MuseContainerBridge.onConnectorComplete('connected');
                        }
                      }, 1800);
                    }
                  } catch (e) {}
                }

                detectConnectorComplete();

                setTimeout(function() {
                  window.__musePageSettled = true;
                  detectIdentity();
                  detectPanelState();
                  detectConnectorComplete();
                  probeSessionOnce();
                  window.__museResetUnreadBaseline();
                }, 3200);

                var extTimer = null;
                var extObserver = new MutationObserver(function() {
                  if (extTimer) clearTimeout(extTimer);
                  extTimer = setTimeout(function() {
                    detectIdentity();
                    detectPanelState();
                    detectConnectorComplete();
                    detectIncomingAssistant();
                    checkBackgroundBodyDelta();
                  }, 600);
                });
                if (document.body) {
                  extObserver.observe(document.body, { childList: true, subtree: true, characterData: true });
                }
              }

              // Auto-sync once shortly after page load without needing to open General
              if (!window.__museInitialSyncScheduled) {
                window.__museInitialSyncScheduled = true;
                setTimeout(function() {
                  window.__museSyncUsageNow(false);
                }, 1400);
              }
            })();
        """.trimIndent()
    }
}
