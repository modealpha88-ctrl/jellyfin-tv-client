package com.modealpha88.jellyfintv

import android.app.Activity
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.JavascriptInterface
import androidx.webkit.WebViewCompat

class MainActivity : Activity() {
    companion object {
        private const val DEFAULT_SERVER_URL = ""
    }
    private lateinit var web: WebView
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        web = WebView(this)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            builtInZoomControls = false
            displayZoomControls = false
            userAgentString = "$userAgentString JellyfinTvClient/0.1"
        }
        web.addJavascriptInterface(ServerBridge(), "Android")
        WebViewCompat.setWebViewRenderProcessClient(web, null)
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest) = false
        }
        setContentView(web)
        val server = getPreferences(MODE_PRIVATE).getString("server", "") ?: ""
        if (server.isBlank()) showSetup() else web.loadUrl(server.trimEnd('/') + "/web/")
    }
    private fun showSetup() {
        val html = """
            <html><body style='background:#11131b;color:white;font:24px sans-serif;padding:8%'>
            <h1>Jellyfin TV Client</h1>
            <p>Server address</p>
            <input id='server' value='$DEFAULT_SERVER_URL' style='width:95%;padding:16px;font-size:22px;border-radius:8px;border:0'>
            <button onclick='Android.save(document.getElementById("server").value)' style='margin-top:24px;padding:16px 28px;font-size:22px'>Continue</button>
            </body></html>
        """.trimIndent()
        web.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
    }

    private inner class ServerBridge {
        @JavascriptInterface
        fun save(value: String) {
            val server = value.trim().trimEnd('/')
            if (server.isNotBlank()) {
                getPreferences(MODE_PRIVATE).edit().putString("server", server).apply()
                runOnUiThread { web.loadUrl("$server/web/") }
            }
        }
    }
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && web.canGoBack()) { web.goBack(); return true }
        return super.onKeyDown(keyCode, event)
    }
}
