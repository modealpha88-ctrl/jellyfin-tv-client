package org.phoenicx.nova.player

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.phoenicx.nova.NovaApp
import java.io.IOException
import java.security.MessageDigest

/** Opens the server's web player with its own Jellyfin login and plugin scripts. */
class WebPlaybackActivity : ComponentActivity() {
    private var browser: WebView? = null
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private lateinit var root: FrameLayout
    private lateinit var surface: RemotePointerSurface
    private lateinit var openEpisode: Button
    private lateinit var close: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = NovaApp.instance
        val server = app.api.server.toHttpUrlOrNull()
        val profile = app.prefs.activeKey
        val itemId = intent.getStringExtra(EXTRA_ITEM_ID)
        if (server == null || profile == null || itemId.isNullOrBlank()) {
            finish()
            return
        }

        val webHome = server.newBuilder()
            .addPathSegments("web/index.html")
            .username("")
            .password("")
            .query(null)
            .fragment(null)
            .build()
        val embeddedBrowser = createBrowser(profile)
        if (embeddedBrowser == null) {
            lifecycleScope.launch {
                val episode = episodeUrl(webHome, itemId)
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(episode.toString())))
                } catch (_: ActivityNotFoundException) {
                    message("Update Android System WebView or install a TV browser to open Jellyfin Web.")
                }
                finish()
            }
            return
        }
        browser = embeddedBrowser

        root = FrameLayout(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(18, 18, 18))
        }
        openEpisode = Button(this).apply { text = "Open episode" }
        close = Button(this).apply {
            text = "Close Jellyfin Web"
            setOnClickListener { finish() }
        }
        layout.addView(LinearLayout(this).apply {
            addView(openEpisode)
            addView(close)
        })
        surface = RemotePointerSurface(this).apply { addView(embeddedBrowser) }
        layout.addView(surface, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(layout, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)

        embeddedBrowser.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val target = request.url
                if (!request.isForMainFrame) {
                    return target.scheme !in setOf("https", "http", "about", "blob")
                }
                val url = target.toString().toHttpUrlOrNull() ?: return true
                return url.scheme != server.scheme || url.host != server.host || url.port != server.port
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                (view.parent as? FrameLayout)?.removeView(view)
                view.destroy()
                browser = null
                message("The Jellyfin Web player closed. Try opening it again.")
                finish()
                return true
            }
        }
        embeddedBrowser.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (fullscreenView != null) {
                    callback.onCustomViewHidden()
                    return
                }
                fullscreenView = view
                fullscreenCallback = callback
                surface.removeView(embeddedBrowser)
                surface.addView(view)
                layout.removeView(surface)
                root.addView(surface, FrameLayout.LayoutParams(-1, -1))
                view.requestFocus()
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }

            override fun onHideCustomView() = exitFullscreen(layout)
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (fullscreenView != null) exitFullscreen(layout) else finish()
            }
        })
        openEpisode.setOnClickListener {
            lifecycleScope.launch {
                embeddedBrowser.loadUrl(episodeUrl(webHome, itemId).toString())
                focusWebPage()
            }
        }
        if (savedInstanceState == null || embeddedBrowser.restoreState(savedInstanceState) == null) {
            lifecycleScope.launch {
                embeddedBrowser.loadUrl(episodeUrl(webHome, itemId).toString())
                focusWebPage()
            }
        }
    }

    private fun createBrowser(profile: String): WebView? {
        val webView = try {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return null
            WebView(this)
        } catch (_: RuntimeException) {
            return null
        }
        try {
            val digest = MessageDigest.getInstance("SHA-256").digest(profile.toByteArray(Charsets.UTF_8))
            WebViewCompat.setProfile(webView, "jellyfin-" + digest.joinToString("") { "%02x".format(it) })
        } catch (_: RuntimeException) {
            webView.destroy()
            return null
        }
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            mediaPlaybackRequiresUserGesture = false
        }
        return webView
    }

    private suspend fun episodeUrl(home: HttpUrl, itemId: String): HttpUrl {
        val serverId = try {
            NovaApp.instance.api.webServerId()
        } catch (_: IOException) {
            null
        } catch (_: org.json.JSONException) {
            null
        }
        val route = "/details?id=" + Uri.encode(itemId) +
            (serverId?.let { "&serverId=" + Uri.encode(it) } ?: "")
        return home.newBuilder().encodedFragment(route).build()
    }

    private fun focusWebPage() {
        browser?.requestFocus()
        surface.showPointer()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!::surface.isInitialized) return super.dispatchKeyEvent(event)
        val toolbarFocused = fullscreenView == null && (openEpisode.hasFocus() || close.hasFocus())
        if (toolbarFocused && event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (event.action == KeyEvent.ACTION_DOWN) focusWebPage()
            return true
        }
        if (!toolbarFocused && surface.handleRemote(event) {
                fullscreenView == null && openEpisode.requestFocus()
            }
        ) return true
        return super.dispatchKeyEvent(event)
    }

    private fun exitFullscreen(layout: LinearLayout) {
        val view = fullscreenView ?: return
        fullscreenView = null
        surface.removeView(view)
        browser?.let(surface::addView)
        root.removeView(surface)
        layout.addView(surface, LinearLayout.LayoutParams(-1, 0, 1f))
        val callback = fullscreenCallback
        fullscreenCallback = null
        callback?.onCustomViewHidden()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        focusWebPage()
    }

    private fun message(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        browser?.saveState(outState)
    }

    override fun onPause() {
        browser?.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        browser?.onResume()
    }

    override fun onDestroy() {
        val callback = fullscreenCallback
        fullscreenCallback = null
        fullscreenView = null
        callback?.onCustomViewHidden()
        browser?.let {
            (it.parent as? FrameLayout)?.removeView(it)
            it.destroy()
        }
        browser = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_ITEM_ID = "web_item_id"

        fun start(context: Context, itemId: String) {
            context.startActivity(
                Intent(context, WebPlaybackActivity::class.java).putExtra(EXTRA_ITEM_ID, itemId),
            )
        }
    }
}

/** Gives a TV remote a visible pointer for links and controls inside embedded web players. */
private class RemotePointerSurface(context: Context) : FrameLayout(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private var cursorX = 0f
    private var cursorY = 0f
    private var visible = false

    fun showPointer() {
        if (!visible) {
            cursorX = width / 2f
            cursorY = height / 2f
        }
        visible = true
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!visible) return
        paint.color = Color.BLACK
        canvas.drawCircle(cursorX, cursorY, 9f * density, paint)
        paint.color = Color.WHITE
        canvas.drawCircle(cursorX, cursorY, 6f * density, paint)
    }

    fun handleRemote(event: KeyEvent, focusToolbar: () -> Boolean): Boolean {
        val key = event.keyCode
        val direction = when (key) {
            KeyEvent.KEYCODE_DPAD_UP -> 0 to -1
            KeyEvent.KEYCODE_DPAD_DOWN -> 0 to 1
            KeyEvent.KEYCODE_DPAD_LEFT -> -1 to 0
            KeyEvent.KEYCODE_DPAD_RIGHT -> 1 to 0
            else -> null
        }
        val activate = key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
        if ((direction == null && !activate) || width < 2 || height < 2) return false
        if (event.action != KeyEvent.ACTION_DOWN) return true
        showPointer()
        cursorX = cursorX.coerceIn(0f, width - 1f)
        cursorY = cursorY.coerceIn(0f, height - 1f)
        if (activate) {
            if (event.repeatCount == 0) {
                val down = SystemClock.uptimeMillis()
                touch(MotionEvent.ACTION_DOWN, cursorY, down)
                touch(MotionEvent.ACTION_UP, cursorY, down)
            }
            return true
        }
        val (dx, dy) = requireNotNull(direction)
        val atTop = dy < 0 && cursorY == 0f
        if (atTop && event.repeatCount == 0 && focusToolbar()) {
            visible = false
            invalidate()
            return true
        }
        if (atTop || (dy > 0 && cursorY == height - 1f)) {
            val down = SystemClock.uptimeMillis()
            val center = height / 2f
            val end = center - dy * height / 4f
            touch(MotionEvent.ACTION_DOWN, center, down)
            touch(MotionEvent.ACTION_MOVE, end, down)
            touch(MotionEvent.ACTION_UP, end, down)
        } else {
            val step = density * if (event.repeatCount > 4) 42f else 16f
            cursorX = (cursorX + dx * step).coerceIn(0f, width - 1f)
            cursorY = (cursorY + dy * step).coerceIn(0f, height - 1f)
            invalidate()
        }
        return true
    }

    private fun touch(action: Int, yPosition: Float, down: Long) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, cursorX, yPosition, 0)
        try {
            dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }
}

