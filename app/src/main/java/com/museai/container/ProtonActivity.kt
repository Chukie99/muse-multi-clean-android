package com.museai.container

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebChromeClient
import android.webkit.WebViewClient
import android.widget.Toast

/** Login Proton di dalam aplikasi, tangkap config WireGuard otomatis. */
class ProtonActivity : Activity() {
    private var protonWebView: WebView? = null

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val wv = protonWebView
        if (wv != null && wv.canGoBack()) wv.goBack() else super.onBackPressed()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val webView = WebView(this)
        // Kill switch memakai pauseTimers global; halaman login Proton harus
        // tetap jalan. WebView akun tetap onPause + request-nya ditolak
        // shouldInterceptRequest selama beku, jadi tidak bocor.
        webView.resumeTimers()
        protonWebView = webView
        webView.webChromeClient = WebChromeClient()
        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
        }
        val bar = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            setPadding(8, 8, 8, 8)
        }
        fun barButton(label: String, action: () -> Unit) =
            android.widget.Button(this).apply {
                text = label
                textSize = 16f
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { action() }
            }
        bar.addView(barButton("Kembali") { if (webView.canGoBack()) webView.goBack() })
        bar.addView(barButton("Muat Ulang") { webView.reload() })
        bar.addView(barButton("Tutup") { finish() })
        root.addView(bar)
        root.addView(webView, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.builtInZoomControls = true
        webView.settings.displayZoomControls = false
        webView.settings.loadWithOverviewMode = true
        webView.settings.useWideViewPort = true
        webView.addJavascriptInterface(object {
            @JavascriptInterface
            fun onConfig(text: String) {
                if (text.contains("[Interface]") && text.contains("[Peer]")) {
                    getSharedPreferences("wg_vpn", MODE_PRIVATE).edit()
                        .putString("config", text).apply()
                    runOnUiThread {
                        Toast.makeText(this@ProtonActivity,
                            "Config Proton ketangkap, VPN dinyalakan", Toast.LENGTH_LONG).show()
                        setResult(RESULT_OK, Intent().putExtra("config", text))
                        finish()
                    }
                }
            }
        }, "ProtonBridge")
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                view.evaluateJavascript(
                    """
                    (function(){
                      if (window.__protonHook) return; window.__protonHook = true;
                      var origCreate = URL.createObjectURL.bind(URL);
                      URL.createObjectURL = function(blob){
                        try {
                          if (blob && blob.text) blob.text().then(function(t){
                            if (t.indexOf('[Interface]') >= 0) ProtonBridge.onConfig(t);
                          });
                        } catch(e) {}
                        return origCreate(blob);
                      };
                      document.addEventListener('click', function(e){
                        var a = e.target.closest && e.target.closest('a');
                        if (a && a.href && a.href.indexOf('blob:') === 0) {
                          fetch(a.href).then(function(r){ return r.text(); }).then(function(t){
                            if (t.indexOf('[Interface]') >= 0) ProtonBridge.onConfig(t);
                          }).catch(function(){});
                        }
                      }, true);
                    })();
                    """.trimIndent(), null
                )
            }
        }
        Toast.makeText(this,
            "Login Proton, buat config WireGuard Jepang, tap Unduh. Sisanya otomatis.",
            Toast.LENGTH_LONG).show()
        webView.loadUrl("https://account.protonvpn.com/downloads")
    }
}
