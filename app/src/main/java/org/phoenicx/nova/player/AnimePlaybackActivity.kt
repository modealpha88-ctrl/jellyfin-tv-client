package org.phoenicx.nova.player

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.phoenicx.nova.ImmersiveActivity
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.IOException
import java.math.BigDecimal
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.phoenicx.nova.NovaApp
import org.phoenicx.nova.data.AnimeRoute
import org.phoenicx.nova.data.forRoute
import org.phoenicx.nova.data.AnimePlaybackException
import org.phoenicx.nova.data.AnimePlaybackLaunch
import org.phoenicx.nova.data.AnimePlaybackPreferences
import org.phoenicx.nova.data.MegaPlayAnimePlaybackApi

/** App-owned playback surface for an authenticated Anime Hub launch. */
class AnimePlaybackActivity : ImmersiveActivity() {
    private val app get() = NovaApp.instance
    private lateinit var playbackApi: MegaPlayAnimePlaybackApi
    private lateinit var root: FrameLayout
    private lateinit var controls: LinearLayout
    private lateinit var surface: RemotePointerSurface
    private lateinit var status: TextView
    private lateinit var back: Button
    private lateinit var syncButton: Button
    private lateinit var serverButton: Button
    private var video: InAppVideo? = null
    private val failures = java.util.ArrayDeque<String>()
    private var manual: AnimeRoute? = null
    private var attempt = 0
    private lateinit var order: List<AnimeRoute>
    private lateinit var history: ServerHistory
    private lateinit var panel: SourcePanel
    private var openedAt = 0L
    private var firstPosition: BigDecimal? = null
    private var measured = false
    private var panelJob: Job? = null

    private fun observePlayback(position: BigDecimal) {
        if (measured || closing || position.signum() <= 0) return
        panel.visibility = View.GONE
        val previous = firstPosition
        if (previous == null) {
            firstPosition = position
        } else if (position > previous) {
            measured = true
            history.record(route, true, SystemClock.elapsedRealtime() - openedAt)
        }
    }
    private val route get() = manual ?: order[attempt]
    private val attempts = mutableListOf<String>()
    private var recoveryJob: Job? = null
    private lateinit var retry: Button
    private lateinit var restart: Button
    private var player: WebView? = null
    private var reporter: AnimeProfileProgressReporter? = null
    private var fullscreenView: View? = null
    private var fullscreenSurface: RemotePointerSurface? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private var launchJob: Job? = null
    private var startupJob: Job? = null
    private var generation = 0
    private var closing = false
    private var series = 0
    private lateinit var episode: BigDecimal
    private lateinit var language: String
    private var resumeSeconds: BigDecimal? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        series = intent.getIntExtra(EXTRA_SERIES, 0)
        val selectedEpisode = intent.getStringExtra(EXTRA_EPISODE)?.toBigDecimalOrNull()
        val selectedLanguage = intent.getStringExtra(EXTRA_LANGUAGE)
        val profile = app.prefs.activeKey
        if (series <= 0 || selectedEpisode == null || selectedLanguage !in setOf("sub", "dub") ||
            profile == null || profile != intent.getStringExtra(EXTRA_PROFILE)) {
            finish()
            return
        }
        episode = selectedEpisode
        language = requireNotNull(selectedLanguage)
        history = ServerHistory(getSharedPreferences("anime_server_history", MODE_PRIVATE), profile, language, series)
        resumeSeconds = intent.getStringExtra(EXTRA_RESUME)?.toBigDecimalOrNull()?.takeIf { it.signum() > 0 }
        playbackApi = MegaPlayAnimePlaybackApi(app.api)
        buildView(intent.getStringExtra(EXTRA_TITLE).orEmpty())
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (video?.active == true) video?.returnToPage(false) else if (fullscreenView != null) exitFullscreen() else closePlayer()
            }
        })
        if (isSupported(this)) resolvePlayback()
        else showError("Update Android System WebView to play and sync Anime Hub episodes.", canRetry = false)
    }

    private fun buildView(title: String) {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        val actions = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        back = Button(this).apply {
            text = "Back"
            setOnClickListener { closePlayer() }
        }
        retry = Button(this).apply {
            text = "Retry"
            visibility = View.GONE
            setOnClickListener { resolvePlayback() }
        }
        restart = Button(this).apply {
            text = "Start over"
            visibility = View.GONE
            setOnClickListener {
                reporter?.allowRestartFromBeginning()
                resumeSeconds = null
                video?.restartEpisode()
                showStatus("Play from the beginning in the iframe to replace the saved position.")
                visibility = View.GONE
                focusPlayer()
            }
        }
        syncButton = Button(this).apply {
            text = "Audio Sync"
            visibility = View.GONE
            setOnClickListener {
                android.app.AlertDialog.Builder(this@AnimePlaybackActivity)
                    .setTitle("Audio Sync")
                    .setMessage("This embedded player controls both tracks. Reload to restart playback, then seek to the saved time shown in the player.")
                    .setPositiveButton("Reload") { _, _ -> resolvePlayback() }
                    .setNegativeButton("Cancel", null).show()
            }
        }
        serverButton = Button(this).apply {
            text = "Servers"
            visibility = View.GONE
            setOnClickListener { chooseServer() }
        }
        actions.addView(back)
        actions.addView(serverButton)
        actions.addView(syncButton)
        actions.addView(retry)
        actions.addView(restart)
        controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(5), dp(12), dp(5))
            setBackgroundColor(0xff151515.toInt())
            addView(TextView(this@AnimePlaybackActivity).apply {
                text = listOf(title, "Episode ${episode.stripTrailingZeros().toPlainString()}",
                    if (language == "dub") "Dub" else "Sub").filter { it.isNotBlank() }.joinToString(" · ")
                setTextColor(Color.WHITE)
                textSize = 18f
                maxLines = 2
            })
            if (app.isTv) addView(actions) else addView(android.widget.HorizontalScrollView(this@AnimePlaybackActivity).apply { addView(actions) })
        }
        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(dp(12), dp(8), dp(12), dp(8))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        surface = RemotePointerSurface(this, autoHide = true).apply {
            isFocusableInTouchMode = true
        }
        content.addView(controls)
        content.addView(status)
        panel = SourcePanel(this)
        content.addView(FrameLayout(this).apply {
            addView(surface, FrameLayout.LayoutParams(-1, -1))
            addView(panel, FrameLayout.LayoutParams(-1, -1))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        root = FrameLayout(this).apply { addView(content, FrameLayout.LayoutParams(-1, -1)) }
        setContentView(root)
        if (app.isTv) back.requestFocus()
    }

    private fun chooseServer() {
        if (closing || !serverButton.isEnabled || serverButton.visibility != View.VISIBLE) return
        val choices = order + listOf(AnimeRoute.SORA, AnimeRoute.ZOZO)
        val labels = listOf("Automatic · AniFlow first") + choices.map { it.label } + "Playback details"
        android.app.AlertDialog.Builder(this)
            .setTitle("Server · ${route.label}")
            .setItems(labels.toTypedArray()) { _, index ->
                if (index == labels.lastIndex) {
                    showDetails()
                    return@setItems
                }
                manual = choices.getOrNull(index - 1)
                resolvePlayback()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun recordFailure(code: String) {
        if (failures.size >= 5) failures.removeFirst()
        failures.addLast(code)
    }

    private fun showDetails() {
        val version = WebViewCompat.getCurrentWebViewPackage(this)?.versionName ?: "Unknown"
        val recent = failures.joinToString("\n").ifEmpty { "No resource errors reported" }
        android.app.AlertDialog.Builder(this)
            .setTitle("Playback details")
            .setMessage("${route.label} · WebView $version\n${video?.mode ?: "Provider player"}\nMode: ${if (manual == null) "Automatic" else "Manual"}\n" +
                "v1.0.29 · Server attempts\n" + (attempts + route.label).joinToString("\n") + "\n\n" +
                "Recent request errors (may include unrelated resources)\n$recent")
            .setPositiveButton("Reload") { _, _ -> resolvePlayback() }
            .setNegativeButton("Close", null).show()
    }

    private fun tryNext(reason: String): Boolean {
        if (closing || !playbackApi.isCurrentSession()) return false
        panel.visibility = View.GONE
        if (!measured && openedAt > 0L && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            history.record(route, false, SystemClock.elapsedRealtime() - openedAt)
            measured = true
        }
        if (manual != null || attempt >= order.lastIndex) return false
        reporter?.protectForFailover()
        attempts.add("${route.label} · $reason")
        attempt++
        resolvePlayback(advance = true)
        return true
    }

    private fun resolvePlayback(advance: Boolean = false) {
        if (!advance) {
            attempt = 0
            attempts.clear()
            order = history.order()
        }
        if (closing) return
        if (!playbackApi.isCurrentSession()) {
            showError("The Jellyfin session changed. Reopen the episode from Anime Hub.", canRetry = false)
            return
        }
        serverButton.isEnabled = false
        launchJob?.cancel()
        val previous = reporter
        previous?.finish()
        disposePlayer()
        retry.visibility = View.GONE
        retry.isEnabled = true
        restart.visibility = View.GONE
        status.visibility = View.GONE
        panel.show(manual?.let { listOf(it) } ?: order.drop(attempt), language)
        val device = when {
            app.isTv -> "android-tv"
            app.isTablet -> "android-tablet"
            else -> "android-phone"
        }
        launchJob = lifecycleScope.launch {
            try {
                if (previous != null && withTimeoutOrNull(4000L) { previous.awaitFinished(); true } != true) {
                    previous.cancel()
                }
                if (reporter === previous) reporter = null
                val launch = playbackApi.launch(series, episode, language, device,
                    AnimePlaybackPreferences(source = route.preference)).forRoute(route, resumeSeconds)
                if (closing || !playbackApi.isCurrentSession()) return@launch
                if (launch.expiresAt <= System.currentTimeMillis()) {
                    showError("The launch expired. Try again.")
                } else if (!openPlayer(launch)) {
                    showError("The WebView player could not open. Try again after updating Android System WebView.")
                }
            } catch (error: AnimePlaybackException) {
                val canRetry = error.errorCode != "HandoffDisabled" && (error.errorCode == "NetworkUnavailable" ||
                    error.status in setOf(410, 429, 502, 503, 504))
                val cooldown = if (error.status == 429) error.retryAfterSeconds ?: 120L else 0L
                retry.isEnabled = cooldown == 0L
                serverButton.isEnabled = canRetry && cooldown == 0L
                showError(launchError(error), canRetry)
                if (canRetry && cooldown > 0) {
                    delay(cooldown * 1000L)
                    retry.isEnabled = true
                    serverButton.isEnabled = true
                }
            } catch (_: IOException) {
                serverButton.isEnabled = true
                showError("Jellyfin could not be reached. Try again.")
            }
        }
    }

    private fun openPlayer(launch: AnimePlaybackLaunch): Boolean {
        val browser = try {
            WebView(this)
        } catch (_: RuntimeException) {
            return false
        }
        openedAt = SystemClock.elapsedRealtime()
        measured = false
        firstPosition = null
        player = browser
        failures.clear()
        if (app.isTv && applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            browser.post { android.util.Log.d("TVAudioSync", "engine=anime hardwareAccelerated=${browser.isHardwareAccelerated}") }
        }
        if (app.isTv) syncButton.visibility = View.VISIBLE
        serverButton.text = route.label
        serverButton.visibility = View.VISIBLE
        serverButton.isEnabled = true
        val activeGeneration = ++generation
        reporter = AnimeProfileProgressReporter(playbackApi, launch, resumeSeconds) {
            if (!closing && activeGeneration == generation) showStatus("Jellyfin could not save the latest progress.")
        }
        browser.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            // Anixo creates a replacement media element asynchronously after a server tap.
            // A TV remote gesture may no longer be active when that element starts.
            mediaPlaybackRequiresUserGesture = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
        }
        browser.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.isForMainFrame || request.url.scheme !in setOf("https", "about", "blob")

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (view === player) recordFailure("WebView error ${error.errorCode}")
                if (view === player && request.url.toString() == launch.embedUrl) {
                    failPlayer("${route.label} could not be reached. Try again.")
                }
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (view === player) recordFailure("HTTP ${response.statusCode}")
                if (view === player && request.url.toString() == launch.embedUrl) {
                    failPlayer("${route.label} could not open this episode. Try again.")
                }
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (view === player) failPlayer("The web player closed. Try again.")
                return true
            }
        }
        browser.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (fullscreenView != null || closing || video?.active == true) {
                    callback.onCustomViewHidden()
                    return
                }
                fullscreenView = view
                fullscreenCallback = callback
                surface.visibility = View.GONE
                fullscreenSurface = RemotePointerSurface(this@AnimePlaybackActivity, autoHide = true).also { overlay ->
                    overlay.addView(view, FrameLayout.LayoutParams(-1, -1))
                    root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
                }
                view.requestFocus()
                restoreImmersiveMode()
            }

            override fun onHideCustomView() = exitFullscreen()
        }
        try {
            WebViewCompat.addWebMessageListener(browser, BRIDGE, setOf(BRIDGE_ORIGIN)) { view, message, origin, main, _ ->
                val active = reporter
                if (view === player && active != null && main && origin.toString().trimEnd('/') == BRIDGE_ORIGIN &&
                    !closing && activeGeneration == generation) {
                    if (playbackApi.isCurrentSession()) {
                        receiveMessage(message.data, activeGeneration, active)
                    } else {
                        closePlayer()
                    }
                }
            }
        } catch (_: RuntimeException) {
            reporter?.cancel()
            reporter = null
            disposePlayer()
            return false
        }
        surface.addView(browser, FrameLayout.LayoutParams(-1, -1))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (app.isTv) {
            video = InAppVideo(root, browser, launch.expectedOrigin, "anime-player", { show ->
                controls.visibility = if (show) View.VISIBLE else View.GONE
                if (!show) {
                    panel.visibility = View.GONE
                    surface.hidePointer()
                    status.visibility = View.GONE
                    startupJob?.cancel()
                    recoveryJob?.cancel()
                    recoveryJob = null
                } else if (!closing && player === browser) {
                    serverButton.requestFocus()
                }
            }) { ms, paused, ended ->
                if (!closing && activeGeneration == generation && playbackApi.isCurrentSession()) {
                    if (!paused && !ended) observePlayback(BigDecimal.valueOf(ms, 3))
                    val type = if (ended) "aniembed:ended" else if (paused) "aniembed:pause" else "aniembed:timeupdate"
                    val event = JSONObject().put("type", type).put("currentTime", ms / 1000.0).put("paused", paused)
                    reporter?.acceptTrustedMessage(event.toString(), SystemClock.elapsedRealtime())?.let {
                        resumeSeconds = it.positionSeconds
                    }
                }
            }.also { it.install(resumeSeconds?.movePointRight(3)?.toLong() ?: 0L) }
        }
        browser.loadDataWithBaseURL("$BRIDGE_ORIGIN/anime-player/", iframePage(launch, activeGeneration), "text/html", "UTF-8", null)
        browser.requestFocus()
        panelJob = lifecycleScope.launch {
            delay(5000)
            if (activeGeneration == generation && !closing && panel.visibility == View.VISIBLE) {
                panel.visibility = View.GONE
                showResumeHint()
            }
        }
        startupJob = lifecycleScope.launch {
            delay(if (app.isTv) 20_000L else 30_000L)
            while (activeGeneration == generation && !closing &&
                !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) delay(1000L)
            if (activeGeneration == generation && !closing) {
                if (video?.ownsPlayback == true || reporter?.hasPlayback == true) return@launch
                if (tryNext("startup timeout")) return@launch
                showStatus("The player has not confirmed playback yet. Use the iframe’s Play control or retry.")
                retry.visibility = View.VISIBLE
            }
        }
        return true
    }

    private fun receiveMessage(data: String?, activeGeneration: Int, active: AnimeProfileProgressReporter) {
        if (data == null || data.length > MAX_MESSAGE) return
        val envelope = runCatching { JSONObject(data) }.getOrNull() ?: return
        if (envelope.optInt("generation", -1) != activeGeneration) return
        val event = envelope.optJSONObject("event") ?: return
        if (event.has("novaVideo")) {
            if (fullscreenView == null) video?.receive(event)
            return
        }
        if (video?.ownsPlayback == true) return
        val type = event.optString("type")
        if (type == "aniembed:error" || type == "error" || type == "CONTENT_UNAVAILABLE" ||
            event.optString("code") == "CONTENT_UNAVAILABLE") {
            if (tryNext("player error")) return
            if (!app.isTv) {
                failPlayer("${route.label} could not play this episode. Try again.")
                return
            }
            // An error from one upstream is not terminal. Keep the iframe, its menu
            // and fullscreen view alive while Anixo tries another stream.
            active.protectForFailover()
            if (recoveryJob == null) recoveryJob = lifecycleScope.launch {
                delay(5000)
                if (activeGeneration == generation && !closing) {
                    showStatus("Playback stalled. Choose another server to retry or view playback details.")
                    retry.visibility = View.VISIBLE
                }
            }
            return
        }
        val update = active.acceptTrustedMessage(event.toString(), SystemClock.elapsedRealtime())
        if (update != null && (update.playing || update.ended)) {
            recoveryJob?.cancel()
            recoveryJob = null
        }
        if (update != null && update.playing && !update.ended) observePlayback(update.positionSeconds)
        if (active.hasPlayback) {
            panel.visibility = View.GONE
            startupJob?.cancel()
            retry.visibility = View.GONE
            if (update == null && active.awaitingResume) showResumeHint()
        }
        if (update == null) return
        if (update.ended) {
            showStatus("Episode finished.")
        } else {
            resumeSeconds = update.positionSeconds
            status.visibility = View.GONE
        }
        restart.visibility = View.GONE
    }

    private fun showResumeHint() {
        val saved = resumeSeconds?.toLong()
        if (saved != null && saved > 0 && saved <= 86_400) {
            val time = "%d:%02d".format(java.util.Locale.ROOT, saved / 60, saved % 60)
            showStatus("Saved at $time. If playback starts earlier, seek to $time to resume.")
            restart.visibility = View.VISIBLE
        } else {
            showStatus("Use Play in the iframe to start the episode.")
        }
    }

    private fun failPlayer(message: String) {
        if (tryNext("load failure")) return
        reporter?.finish()
        disposePlayer()
        showError(message)
    }

    private fun showError(message: String, canRetry: Boolean = true) {
        panel.visibility = View.GONE
        showStatus(message)
        retry.visibility = if (canRetry) View.VISIBLE else View.GONE
        restart.visibility = View.GONE
        if (app.isTv) (if (canRetry && retry.isEnabled) retry else back).requestFocus()
    }

    private fun showStatus(message: String) {
        status.text = message
        status.visibility = View.VISIBLE
    }

    private fun exitFullscreen() {
        val view = fullscreenView ?: return
        fullscreenView = null
        fullscreenSurface?.let { overlay ->
            overlay.removeView(view)
            root.removeView(overlay)
        }
        fullscreenSurface = null
        fullscreenCallback?.onCustomViewHidden()
        fullscreenCallback = null
        surface.visibility = View.VISIBLE
        restoreImmersiveMode()
        focusPlayer()
    }

    private fun focusPlayer() {
        player?.requestFocus()
        if (app.isTv) surface.showPointer()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (app.isTv && !closing && event.keyCode == KeyEvent.KEYCODE_MENU && video?.ownsPlayback == true) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) chooseServer()
            return true
        }
        if (video?.key(event) == true) return true
        if (video?.ownsPlayback == true) return super.dispatchKeyEvent(event)
        if (app.isTv && fullscreenView != null && !closing && event.keyCode == KeyEvent.KEYCODE_MENU) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) chooseServer()
            return true
        }
        if (app.isTv && fullscreenSurface?.handleRemote(event) { false } == true) return true
        if (app.isTv && player != null && fullscreenView == null && !closing) {
            if (event.keyCode == KeyEvent.KEYCODE_MENU) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (event.repeatCount == 0) {
                        if (controls.hasFocus()) focusPlayer() else serverButton.requestFocus()
                    }
                }
                return true
            }
            if (controls.hasFocus() && event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (event.action == KeyEvent.ACTION_DOWN) focusPlayer()
                return true
            }
            if (!controls.hasFocus() && surface.handleRemote(event) { back.requestFocus() }) return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun disposePlayer() {
        if (::syncButton.isInitialized) syncButton.visibility = View.GONE
        generation++
        panelJob?.cancel()
        panel.visibility = View.GONE
        video?.release()
        video = null
        recoveryJob?.cancel()
        recoveryJob = null
        startupJob?.cancel()
        exitFullscreen()
        player?.let { browser ->
            player = null
            surface.removeView(browser)
            browser.stopLoading()
            browser.destroy()
        }
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun closePlayer() {
        if (closing) return
        closing = true
        launchJob?.cancel()
        val active = reporter
        disposePlayer()
        if (playbackApi.isCurrentSession()) active?.finish() else active?.cancel()
        lifecycleScope.launch {
            // A slow final PUT can finish in the account-bound writer after the screen closes.
            if (active != null) withTimeoutOrNull(4000L) { active.awaitFinished() }
            finish()
        }
    }

    override fun onPause() {
        video?.pause()
        reporter?.flushOnPause()
        player?.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (::playbackApi.isInitialized && !playbackApi.isCurrentSession()) closePlayer()
        else player?.onResume()
    }

    override fun onDestroy() {
        reporter?.let {
            if (playbackApi.isCurrentSession()) it.finish() else it.cancel()
        }
        if (::surface.isInitialized) disposePlayer()
        super.onDestroy()
    }

    private fun dp(px: Int) = (resources.displayMetrics.density * px).toInt()

    private fun launchError(error: AnimePlaybackException): String = when (error.errorCode) {
        "NetworkUnavailable" -> "Jellyfin could not be reached. Try again."
        "HandoffDisabled" -> "Anime Hub playback is disabled on this Jellyfin server."
        "CatalogPlaybackRestricted", "PlaybackForbidden", "UserRequired" -> "This Jellyfin account cannot play this anime."
        "EpisodeFormatUnsupported" -> "This provider can play whole episode numbers only."
        "TrackUnavailable" -> "The selected audio track is unavailable."
        "ProviderIdentityUnavailable", "EpisodeUnavailable", "SeriesNotFound" -> "This episode is unavailable."
        "CatalogRateLimited" -> "The catalog is busy. Try again in ${error.retryAfterSeconds ?: 120} seconds."
        "HandoffExpiredOrInvalid" -> "The launch expired. Try again."
        else -> when (error.status) {
            401 -> "Sign in to Jellyfin again to play this episode."
            404 -> "This Jellyfin server does not offer Anime Hub playback."
            else -> "Jellyfin could not prepare this episode."
        }
    }

    companion object {
        private const val EXTRA_SERIES = "anime.series"
        private const val EXTRA_EPISODE = "anime.episode"
        private const val EXTRA_LANGUAGE = "anime.language"
        private const val EXTRA_TITLE = "anime.title"
        private const val EXTRA_RESUME = "anime.resume"
        private const val EXTRA_PROFILE = "anime.profile"
        private const val BRIDGE_ORIGIN = "https://appassets.androidplatform.net"
        private const val BRIDGE = "NovaAnimeProgress"
        private const val MAX_MESSAGE = 4096

        fun isSupported(context: Context): Boolean = runCatching {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_WEBVIEW) &&
                WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
        }.getOrDefault(false)

        fun start(context: Context, series: Int, episode: BigDecimal, language: String, title: String, resumeSeconds: BigDecimal?) {
            val profile = NovaApp.instance.prefs.activeKey ?: return
            context.startActivity(Intent(context, AnimePlaybackActivity::class.java)
                .putExtra(EXTRA_SERIES, series)
                .putExtra(EXTRA_EPISODE, episode.toPlainString())
                .putExtra(EXTRA_LANGUAGE, language)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_PROFILE, profile)
                .putExtra(EXTRA_RESUME, resumeSeconds?.toPlainString()))
        }

        // This document is app-owned. The remote iframe never receives the Jellyfin session
        // or a bridge object; it can only send events to the checked parent listener.
        // The documented Anixo iframe requires its regular iframe permissions. Restrict
        // navigation and bridge access in the WebView and parent document.
        private fun iframePage(launch: AnimePlaybackLaunch, generation: Int): String {
            val url = TextUtils.htmlEncode(launch.embedUrl.toString())
            val origin = JSONObject.quote(launch.expectedOrigin)
            return """
                <!doctype html>
                <html><head>
                  <meta name="viewport" content="width=device-width,initial-scale=1">
                  <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; frame-src ${launch.expectedOrigin}">
                  <style>html,body{margin:0;background:#000;height:100%}iframe{display:block;border:0;width:100%;height:100%}</style>
                  <script>
                  window.addEventListener('message', function(e) {
                    const frame = document.getElementById('anime-player');
                    if (!frame || e.source !== frame.contentWindow || e.origin !== $origin) return;
                    let event = e.data;
                    if (typeof event === 'string') {
                      if (event.length > $MAX_MESSAGE) return;
                      try { event = JSON.parse(event); } catch (_) { return; }
                    }
                    if (!event || typeof event !== 'object' || Array.isArray(event)) return;
                    if ($origin !== "https://anixo.buzz" && !event.novaVideo && !event.novaSample) {
                      const body = event.data && typeof event.data === 'object' ? event.data : event;
                      const kind = String(event.event || event.type || '').replace(/^(aniflow|aniembed):/, '');
                      if (kind === 'error' || kind === 'CONTENT_UNAVAILABLE' || body.code === 'CONTENT_UNAVAILABLE') {
                        event = {type:'error'};
                      } else if (kind === 'complete' || kind === 'ended') {
                        event = {type:'aniembed:ended'};
                      } else if (['progress','watching-log','time','timeupdate','play','pause','playing'].includes(kind)) {
                        const t = body.currentTime != null ? body.currentTime : (body.time != null ? body.time : body.position);
                        if (typeof t !== 'number' || !Number.isFinite(t)) return;
                        event = {type:kind === 'pause' ? 'aniembed:pause' : 'aniembed:timeupdate',
                          currentTime:t, duration:body.duration, paused:body.paused};
                      } else return;
                    }
                    try {
                      const payload = JSON.stringify({generation: $generation, event});
                      if (payload.length <= $MAX_MESSAGE) window.$BRIDGE.postMessage(payload);
                    } catch (_) {}
                  });
                  </script>
                </head><body>
                  <iframe id="anime-player" title="Anime player" src="$url"
                    allow="autoplay; fullscreen; picture-in-picture" allowfullscreen referrerpolicy="no-referrer"></iframe>
                </body></html>
            """.trimIndent()
        }
    }
}
