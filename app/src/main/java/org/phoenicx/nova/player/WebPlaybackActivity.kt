package org.phoenicx.nova.player

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.text.TextUtils
import android.view.KeyEvent
import android.view.Gravity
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
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.Toast
import org.phoenicx.nova.ImmersiveActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.json.JSONObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.phoenicx.nova.NovaApp
import org.phoenicx.nova.syncplay.SyncPlay
import org.phoenicx.nova.syncplay.SyncTarget
import org.phoenicx.nova.data.CatalogEmbeds
import org.phoenicx.nova.data.MegaPlayEmbedSource
import org.phoenicx.nova.data.MegaPlayPlaybackException
import java.io.IOException
import java.security.MessageDigest

private const val CONTROLS_IDLE_MS = 3500L

/** Hosts either a MegaPlay embed or the server's Jellyfin Web client. */
class WebPlaybackActivity : ImmersiveActivity(), SyncTarget {
    private val openedAt = SystemClock.elapsedRealtime()
    private var embedStarted = 0L
    private var embedMode = false
    private var groupMode = false
    private var groupSample: EmbedSyncSample? = null
    private var groupSampleAt = 0L
    private var groupMeasuredMs = 0L
    private var groupStartMs = 0L
    private var groupRuntimeMs = 0L
    private var groupPendingMs: Long? = null
    private var groupLastSeekAt = 0L
    private var groupWantPlay = false
    private var groupEnded = false
    private var removePictureDefault: (() -> Unit)? = null
    private var groupScriptRemoved: (() -> Unit)? = null
    private var groupOrigin: String? = null
    private var groupButton: Button? = null
    private var groupSourceAt = 0L
    private var groupWarned = false
    private var groupLoading = false
    private var groupToolbarHost: HorizontalScrollView? = null
    private var groupTouchActive = false
    private var embedLoaded = false
    private var availableSources = emptyList<MegaPlayEmbedSource>()
    private var activeSource: MegaPlayEmbedSource? = null
    private var startTicks = 0L
    private var latestTicks = 0L
    private var libraryId = ""
    private var lastVideoSample = -1L
    private var movieDuration: Double? = null
    private var progressReporter: EmbedProgressReporter? = null
    private var resumeGate = EmbedResumeGate(0)
    private var progressGeneration = 0
    private var lastProgressSentAt = 0L
    private var lastReportedPaused = false
    private var bridgeAvailable = false
    private var resumeConfirmed = false
    private var closing = false
    private var nativeFallback: Intent? = null
    private var browser: WebView? = null
    private var video: InAppVideo? = null
    private var nativeProgress: ((EmbedProgress) -> Unit)? = null
    private var captions: VidoraCaptions? = null
    private var captionButton: Button? = null
    private var playbackProfile: String? = null
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private lateinit var root: FrameLayout
    private lateinit var surface: RemotePointerSurface
    private lateinit var toolbar: LinearLayout
    private lateinit var openEpisode: Button
    private lateinit var close: Button
    private val hideToolbar = Runnable {
        if (groupMode) {
            if (embedLoaded && !groupTouchActive) hideGroupToolbar()
        } else if (embedLoaded && !toolbar.hasFocus() && !groupTouchActive) hideSoloToolbar()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        embedMode = intent.getBooleanExtra(EXTRA_EMBED, false)
        startTicks = intent.getLongExtra(EXTRA_START_TICKS, 0L).coerceAtLeast(0L)
        latestTicks = startTicks
        groupMode = embedMode && intent.getBooleanExtra(EXTRA_SYNC_GROUP, false)
        if (groupMode && !SyncPlay.inGroup) {
            message("The SyncPlay group has ended.")
            finish()
            return
        }
        groupStartMs = startTicks / 10_000L
        if (groupMode && !NovaApp.instance.isTv && !NovaApp.instance.isTablet)
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        nativeFallback = IntentCompat.getParcelableExtra(intent, EXTRA_NATIVE_FALLBACK, Intent::class.java)
            ?.takeIf { it.component == ComponentName(this, PlayerActivity::class.java) }
        val app = NovaApp.instance
        val server = app.api.server.toHttpUrlOrNull()
        val profile = app.prefs.activeKey
        playbackProfile = profile
        val itemId = intent.getStringExtra(EXTRA_ITEM_ID).orEmpty()
        libraryId = itemId
        if (groupMode && SyncPlay.currentItemId != itemId.replace("-", "").lowercase(java.util.Locale.ROOT)) {
            message("The group's title changed. Reopen the watch party.")
            finish()
            return
        }
        val catalog = if (embedMode && itemId.isEmpty()) CatalogEmbeds.sources(
            intent.getStringExtra(EXTRA_KIND).orEmpty(), intent.getStringExtra(EXTRA_PROVIDER_ID).orEmpty(),
            intent.getIntExtra(EXTRA_SEASON, 0), intent.getIntExtra(EXTRA_EPISODE, 0),
        ) else emptyList()
        if (server == null || profile == null || (itemId.isBlank() && catalog.isEmpty())) {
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
        // Resolve sources while the main thread initializes WebView. Never prefetch tickets,
        // catalog-only selections, or authenticated data for another profile.
        val initialSources = if (app.isTv && embedMode && catalog.isEmpty()) {
            lifecycleScope.async(Dispatchers.IO) { app.api.megaPlayEmbedSources(itemId) }
        } else null
        val embeddedBrowser = createBrowser(if (embedMode) "megaplay:$profile" else profile)
        if (embeddedBrowser == null) {
            initialSources?.cancel()
            if (embedMode) {
                if (!openNativePlayer()) {
                    message("Update Android System WebView to use the MegaPlay player.")
                    finish()
                }
                return
            }
            message("Update Android System WebView to open Jellyfin Web in this app.")
            finish()
            return
        }
        browser = embeddedBrowser
        if (app.isTv && applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            embeddedBrowser.post { android.util.Log.d("TVAudioSync", "engine=web setupMs=${SystemClock.elapsedRealtime() - openedAt} hardwareAccelerated=${embeddedBrowser.isHardwareAccelerated}") }
        }
        if (embedMode) {
            bridgeAvailable = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
            if (bridgeAvailable) {
                WebViewCompat.addWebMessageListener(
                    embeddedBrowser, "NovaPlaybackProgress", setOf(EMBED_BRIDGE_ORIGIN),
                ) { _, message, origin, mainFrame, _ ->
                    if (!mainFrame || origin.toString().trimEnd('/') != EMBED_BRIDGE_ORIGIN ||
                        closing || NovaApp.instance.prefs.activeKey != profile) return@addWebMessageListener
                    val envelope = runCatching { JSONObject(message.data ?: "") }.getOrNull()
                        ?: return@addWebMessageListener
                    if (envelope.optInt("generation", -1) != progressGeneration) return@addWebMessageListener
                    val event = envelope.optJSONObject("event") ?: return@addWebMessageListener
                    if (groupMode) {
                        acceptGroupSample(event)
                        return@addWebMessageListener
                    }
                    if (event.optBoolean("bingeFailure") && activeSource?.id in listOf("bingeapi","videasy")) {
                        val failed = activeSource ?: return@addWebMessageListener
                        val next = availableSources.firstOrNull { it.id != failed.id && (failed.id != "videasy" || it.id != "bingeapi") }
                        if (next != null && failed.failover && (!resumeConfirmed || failed.midPlayback)) loadEmbed(next)
                        else message("${failed.name} could not play this title. Choose another source.")
                        return@addWebMessageListener
                    }
                    if (event.has("novaVideo")) {
                        if (fullscreenView == null) video?.receive(event)
                        return@addWebMessageListener
                    }
                    if (video?.ownsPlayback == true) return@addWebMessageListener
                    val vidoraId = activeSource?.takeIf { it.id == "vidora" }?.let { VidoraCaptionCore.identity(it.url.toString()) }
                    if (vidoraId != null && event.optString("type") == "PLAYER_EVENT") {
                        val verified = VidoraCaptionCore.event(vidoraId,event) ?: return@addWebMessageListener
                        captions?.event(event)
                        if (verified.kind == "error") return@addWebMessageListener
                    }
                    val progress = EmbedProgress.parse(event.toString())
                        ?: return@addWebMessageListener
                    val now = SystemClock.elapsedRealtime()
                    // Prefer the video clock over stale provider messages when both are present.
                    if (event.optBoolean("novaSample")) lastVideoSample = now
                    else if (lastVideoSample >= 0 && now - lastVideoSample < 2500L) return@addWebMessageListener
                    if (activeSource?.id in listOf("bingeapi","videasy") && activeSource?.managed == true) {
                        movieDuration = event.optDouble("duration").takeIf { it in 60.0..86400.0 } ?: movieDuration
                    }
                    if (activeSource?.id in listOf("bingeapi","videasy"))
                        captions?.measured(progress.ticks / 10000L, progress.paused, event.optString("event") == "ended")
                    nativeProgress?.invoke(progress)
                }
                nativeProgress = report@{ progress ->
                    if (closing || NovaApp.instance.prefs.activeKey != profile) return@report
                    if (!resumeGate.accept(progress)) return@report
                    if (!resumeConfirmed && app.tvDiagnostics) {
                        android.util.Log.d("TVPerf", "embedFirstProgressMs=${SystemClock.elapsedRealtime() - embedStarted}")
                    }
                    resumeConfirmed = true
                    latestTicks = progress.ticks
                    if (libraryId.isBlank()) return@report
                    val reporter = progressReporter ?: EmbedProgressReporter(libraryId, profile).also {
                        progressReporter = it
                    }
                    val now = SystemClock.elapsedRealtime()
                    if (progress.ended || lastProgressSentAt == 0L || now - lastProgressSentAt >= 10_000L ||
                        progress.paused != lastReportedPaused || (progress.immediate && now - lastProgressSentAt >= 1_000L)) {
                        reporter.progress(latestTicks, progress.paused, movieDuration, progress.ended)
                        lastReportedPaused = progress.paused
                        lastProgressSentAt = now
                    }
                }
            }
        }

        root = FrameLayout(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(18, 18, 18))
        }
        openEpisode = Button(this).apply { text = if (embedMode) "Sources" else "Open episode"; contentDescription = if (embedMode) "Playback sources" else "Open episode" }
        close = Button(this).apply {
            text = if (groupMode) "Leave group" else if (embedMode) "Back" else "Close Jellyfin Web"; contentDescription = if (embedMode && !groupMode) "Back to title" else text
            setOnClickListener {
                if (groupMode) SyncPlay.leave()
                closePlayer()
            }
        }
        toolbar = LinearLayout(this).apply {
            if (embedMode) setBackgroundColor(0xE6121212.toInt())
            addView(openEpisode)
            if (groupMode) {
                groupButton = Button(this@WebPlaybackActivity).apply {
                    text = "Group play"
                    isEnabled = false
                    setOnClickListener {
                        if (groupWantPlay) SyncPlay.requestPause() else SyncPlay.requestUnpause()
                    }
                }.also { addView(it) }
                addView(Button(this@WebPlaybackActivity).apply {
                    text = "âˆ’10s"
                    setOnClickListener { if (groupSample != null) SyncPlay.requestSeek((syncPositionMs - 10_000L).coerceAtLeast(0)) }
                })
                addView(Button(this@WebPlaybackActivity).apply {
                    text = "+10s"
                    setOnClickListener { groupSample?.let { SyncPlay.requestSeek((syncPositionMs + 10_000L).coerceAtMost((it.durationMs-1).coerceAtLeast(0))) } }
                })
            }
            if (nativeFallback != null) {
                addView(Button(this@WebPlaybackActivity).apply {
                    text = "Jellyfin"; contentDescription = "Open Jellyfin player"
                    setOnClickListener { openNativePlayer() }
                })
            }
            if (embedMode && app.isTv && !groupMode) addView(Button(this@WebPlaybackActivity).apply {
                text = "Audio Sync"
                setOnClickListener {
                    val source = activeSource
                    val canResume = (source?.resumeParameter != null || source?.id == "bingeapi") && bridgeAvailable
                    AlertDialog.Builder(this@WebPlaybackActivity)
                        .setTitle("Audio Sync")
                        .setMessage("This web player controls both tracks. Reload or switch sources to restart its clock. " +
                            (if (canResume) "Resume depends on the provider." else "You may need to seek back manually.") +
                            (if (nativeFallback != null) " For manual timing, try the Jellyfin player if this title is available there." else ""))
                        .apply {
                            if (source != null) setPositiveButton("Reload") { _, _ -> loadEmbed(source) }
                            if (nativeFallback != null) setNeutralButton("Jellyfin player") { _, _ -> openNativePlayer() }
                        }
                        .setNegativeButton("Sources") { _, _ -> openEpisode.performClick() }
                        .show()
                }
            })
            if (embedMode && app.isTv && !groupMode) addView(Button(this@WebPlaybackActivity).apply {
                text = "Progress"
                setOnClickListener {
                    val state = when {
                        libraryId.isBlank() -> "No unique Jellyfin library match."
                        !resumeConfirmed -> "No usable playback time yet. Your saved position is protected."
                        progressReporter?.failed == true -> "Jellyfin did not accept the last update."
                        else -> "Last measured position: ${latestTicks / 600000000} min ${latestTicks / 10000000 % 60} sec."
                    }
                    AlertDialog.Builder(this@WebPlaybackActivity)
                        .setTitle("Continue Watching")
                        .setMessage(state)
                        .setPositiveButton("OK", null).show()
                }
            })
            if (embedMode) captionButton = Button(this@WebPlaybackActivity).apply {
                text = "CC"; contentDescription = "Silvrflix subtitles"; visibility = View.GONE
                setOnClickListener { captions?.showSettings() }
            }.also { addView(it) }
            addView(close)
        }
        if (embedMode && !groupMode) {
            val density=resources.displayMetrics.density
            fun dp(v:Int)=(v*density+.5f).toInt()
            fun chip(color:Int)=GradientDrawable().apply {setColor(color);cornerRadius=dp(12).toFloat()}
            toolbar.background=chip(0xdd17171b.toInt());toolbar.setPadding(dp(3),dp(3),dp(3),dp(3))
            for (i in 0 until toolbar.childCount) (toolbar.getChildAt(i) as? Button)?.apply {
                isAllCaps=false;textSize=12f;setTextColor(Color.WHITE);minHeight=dp(38);minimumHeight=dp(38);minWidth=0;minimumWidth=0
                setPadding(dp(10),dp(3),dp(10),dp(3));stateListAnimator=null
                background=StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused),GradientDrawable().apply{setColor(0xff334c60.toInt());cornerRadius=dp(9).toFloat();setStroke(dp(2),0xff9edbff.toInt())})
                    addState(intArrayOf(android.R.attr.state_pressed),chip(0xff394755.toInt()))
                    addState(intArrayOf(),chip(0x00202025))
                }
            }
        }
        if (!embedMode) layout.addView(toolbar)
        surface = RemotePointerSurface(this, autoHide = embedMode).apply {
            isFocusableInTouchMode = embedMode
            addView(embeddedBrowser)
        }
        layout.addView(surface, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(layout, FrameLayout.LayoutParams(-1, -1))
        if (embedMode) {
            // Overlay rather than a permanent row: the browser always gets the whole viewport.
            groupToolbarHost = HorizontalScrollView(this).apply {
                isFillViewport = false
                isHorizontalScrollBarEnabled = false
                addView(toolbar)
            }
            val density=resources.displayMetrics.density
            root.addView(groupToolbarHost, if(groupMode) FrameLayout.LayoutParams(-1,-2,Gravity.TOP)
                else FrameLayout.LayoutParams(-2,-2,Gravity.TOP or Gravity.END).apply {
                    topMargin=(4*density).toInt();marginEnd=(4*density).toInt()
                })
        }
        setContentView(root)
        if (groupMode) {
            SyncPlay.attach(this)
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            lifecycleScope.launch {
                while (isActive && !closing) {
                    delay(1000)
                    if (!SyncPlay.inGroup) { closePlayer(groupStop = true); break }
                    if (groupSample != null && SystemClock.elapsedRealtime() - groupSampleAt > 3000L) {
                        SyncPlay.onPlayerState(this@WebPlaybackActivity, true)
                    }
                    if (groupSourceAt > 0 && !groupWarned &&
                        SystemClock.elapsedRealtime() - groupSourceAt > 35_000L &&
                        (groupSample == null || !syncReady)) {
                        groupWarned = true
                        showGroupToolbar()
                        message("This source has not confirmed a controllable video. If it cannot start, choose another source or leave the group.")
                    }
                }
            }
        }

        embeddedBrowser.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val target = request.url
                if (embedMode) {
                    return request.isForMainFrame || target.scheme !in setOf("https", "about", "blob")
                }
                if (!request.isForMainFrame) {
                    return target.scheme !in setOf("https", "http", "about", "blob")
                }
                val url = target.toString().toHttpUrlOrNull() ?: return true
                return url.scheme != server.scheme || url.host != server.host || url.port != server.port
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                video?.release()
                video = null
                (view.parent as? FrameLayout)?.removeView(view)
                view.destroy()
                browser = null
                message("The web player closed. Try opening it again.")
                closePlayer()
                return true
            }
        }
        embeddedBrowser.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (fullscreenView != null || video?.active == true) {
                    callback.onCustomViewHidden()
                    return
                }
                fullscreenView = view
                fullscreenCallback = callback
                if (embedMode) {
                    // Leave the WebView attached behind the fullscreen view so the
                    // origin-scoped playback bridge and SyncPlay session stay alive.
                    if (groupMode) hideGroupToolbar() else hideSoloToolbar()
                    surface.hidePointer()
                    (view.parent as? android.view.ViewGroup)?.removeView(view)
                    root.addView(view, FrameLayout.LayoutParams(-1, -1))
                    captions?.raise()
                    groupToolbarHost?.bringToFront()
                    view.requestFocus()
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    restoreImmersiveMode()
                    return
                }
                surface.removeView(embeddedBrowser)
                surface.addView(view)
                layout.removeView(surface)
                root.addView(surface, FrameLayout.LayoutParams(-1, -1))
                view.requestFocus()
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                restoreImmersiveMode()
            }

            override fun onHideCustomView() = exitFullscreen(layout)
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (video?.active == true) video?.returnToPage(false) else if (fullscreenView != null) exitFullscreen(layout) else closePlayer()
            }
        })
        if (embedMode) {
            if (catalog.isNotEmpty()) {
                availableSources = catalog
                openEpisode.text = "Change server"
                fun chooseServer() {
                    AlertDialog.Builder(this@WebPlaybackActivity)
                        .setTitle("Choose server")
                        .setItems(availableSources.map { it.name }.toTypedArray()) { _, index -> loadEmbed(availableSources[index]) }
                        .setOnCancelListener { if (!embedLoaded) finish() }
                        .show()
                }
                openEpisode.setOnClickListener { chooseServer() }
                openEpisode.isEnabled = false
                lifecycleScope.launch {
                    val match = try {
                        if (intent.getStringExtra(EXTRA_KIND) == "movie") withTimeoutOrNull(4000L) {
                            app.api.catalogMovie(intent.getStringExtra(EXTRA_PROVIDER_ID).orEmpty())
                        } else null
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { null }
                    if (closing || isFinishing || app.prefs.activeKey != profile) return@launch
                    if (match != null) {
                        libraryId = match.id
                        latestTicks = if (match.played) 0L else match.playbackPositionTicks.coerceAtLeast(0)
                        val resolved = try {
                            withTimeoutOrNull(4000L) { app.api.megaPlayEmbedSources(match.id) }
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: MegaPlayPlaybackException) { null }
                        if (closing || isFinishing || app.prefs.activeKey != profile) return@launch
                        if (resolved != null) {
                            availableSources = (resolved + catalog.filter { it.id == "viduki" }).distinctBy { it.id }
                        }
                    } else message("No unique library match. This session wonâ€™t sync.")
                    openEpisode.isEnabled = true
                    if (availableSources.firstOrNull()?.id == "bingeapi" && !groupMode && TvEngine.current() != TvEngine.EMBED)
                        loadEmbed(availableSources.first()) else chooseServer()
                }
                return
            }
            openEpisode.setOnClickListener { loadEmbedSources(itemId, autoPlay = false) }
            loadEmbedSources(itemId, autoPlay = true, initial = initialSources)
            return
        }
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

    private fun loadEmbedSources(itemId: String, autoPlay: Boolean,
        initial: Deferred<List<MegaPlayEmbedSource>>? = null) {
        val profile = NovaApp.instance.prefs.activeKey
        openEpisode.isEnabled = false
        openEpisode.text = "Loading MegaPlay sourcesâ€¦"
        lifecycleScope.launch {
            try {
                val sources = initial?.await() ?: NovaApp.instance.api.megaPlayEmbedSources(itemId)
                if (groupMode && groupRuntimeMs == 0L) {
                    groupRuntimeMs = runCatching {
                        withTimeoutOrNull(3500L) { NovaApp.instance.api.item(itemId).runTimeTicks / 10_000L } ?: 0L
                    }.getOrDefault(0L)
                }
                if (closing || profile != NovaApp.instance.prefs.activeKey) return@launch
                availableSources = sources
                if (sources.isEmpty()) {
                    if (groupMode) message("No eligible MegaPlay source. Leave the group or try a different title.")
                    else if (!autoPlay || !openNativePlayer()) message("MegaPlay has no supported Android embed for this item.")
                    return@launch
                }
                if (autoPlay && (groupMode || TvEngine.current() != TvEngine.EMBED)) {
                    loadEmbed(sources.first())
                } else {
                    AlertDialog.Builder(this@WebPlaybackActivity)
                        .setTitle("MegaPlay sources")
                        .setItems(sources.map { it.name }.toTypedArray()) { _, index -> loadEmbed(sources[index]) }
                        .setOnCancelListener { if (!embedLoaded && autoPlay) closePlayer() }
                        .setNegativeButton("Cancel") { _, _ -> if (!embedLoaded && autoPlay) closePlayer() }
                        .show()
                }
            } catch (e: MegaPlayPlaybackException) {
                if (closing || profile != NovaApp.instance.prefs.activeKey) return@launch
                if (!autoPlay || !openNativePlayer()) message(e.message ?: "Could not load MegaPlay sources.")
            } finally {
                openEpisode.text = "Sources"
                openEpisode.isEnabled = true
            }
        }
    }

    private fun loadEmbed(source: MegaPlayEmbedSource) {
        if (closing) return
        if (fullscreenView != null && embedMode) exitGroupFullscreen()
        captions?.close(); captions = null
        captionButton?.visibility = View.GONE
        if (groupMode) {
            showGroupToolbar()
            if (activeSource != null) {
                SyncPlay.requestPause()
                if (groupSample != null) SyncPlay.onPlayerState(this, true)
                groupStartMs = groupPendingMs ?: if (groupSample != null) groupMeasuredMs else groupStartMs
            }
            groupWantPlay = false
            groupSample = null
            groupSampleAt = 0L
            groupEnded = false
            groupLoading = true
            groupPendingMs = groupStartMs
            groupLastSeekAt = 0L
            groupWarned = false
            groupSourceAt = SystemClock.elapsedRealtime()
            groupButton?.text = "Group play"
            groupButton?.isEnabled = false
            groupScriptRemoved?.invoke()
            groupScriptRemoved = null
            groupOrigin = null
        }
        removePictureDefault?.invoke()
        removePictureDefault = null
        video?.release()
        video = null
        activeSource = source
        if (source.id == "bingeapi" && !source.needsSandbox &&
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            browser?.let { document ->
                runCatching {
                    val script = assets.open("binge_zoom.js").bufferedReader().use { it.readText() }
                    val registration = WebViewCompat.addDocumentStartJavaScript(document, script, setOf("https://bingeapi.st"))
                    removePictureDefault = { registration.remove() }
                }
            }
        }
        embedStarted = SystemClock.elapsedRealtime()
        if (NovaApp.instance.tvDiagnostics) android.util.Log.d("TVPerf", "embedLoadSinceOpenMs=${embedStarted - openedAt}")
        val requestedTicks = if (groupMode) groupStartMs * 10_000L else latestTicks
        lastVideoSample = -1L
        resumeGate = EmbedResumeGate(requestedTicks)
        resumeConfirmed = false
        lastProgressSentAt = 0L
        val generation = ++progressGeneration
        val identity = source.takeIf { it.id == "vidora" }?.let { VidoraCaptionCore.identity(it.url.toString()) }
        val profile = playbackProfile
        if ((identity != null || source.id in listOf("bingeapi","videasy") && !groupMode) && profile != null && libraryId.isNotBlank() && bridgeAvailable) {
            captionButton?.visibility = View.VISIBLE
            captions = VidoraCaptions(this,root,profile,libraryId,identity) { on ->
                captionButton?.text = if (on) "CC â€¢ On" else "CC"
            }
            groupToolbarHost?.bringToFront()
        }
        val url = TextUtils.htmlEncode(source.urlAt(requestedTicks).toString())
        val expectedOrigin = JSONObject.quote(
            source.url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString().trimEnd('/'),
        )
        // The bridge is exposed only to our trusted top document; the iframe receives no Jellyfin token.
        // Accept messages only from the exact active iframe and its advertised HTTPS origin.
        val easy = source.id == "videasy" && !groupMode
        val binge = source.id == "bingeapi" && !groupMode
        val progressScript = if (bridgeAvailable) """
            <script>
            let last = 0, duration = 0, pending = Math.floor($requestedTicks / 10000000);
            let seekSent = false, watchdog, failed = false, bingeWaiting=false;
            const bingeOrder='85,87,86,96,93,81,88,82,94,92,91,95,84,80'.split(','), bingeNames={"markab":"85","yildun":"87","vega":"86","canopus":"96","mira":"93","aldebaran":"81","nashira":"88","fomalhaut":"82","tarazed":"94","botein":"92","ogma":"91","regulus":"95","wezen":"84","sirius":"80"}, bingeTried=new Set(['85']);
            let bingeCurrent='85';
            function failAfter(ms, reset=false) {
              if ($binge && bingeWaiting && !reset) return;
              if ($binge) bingeWaiting=true;
              clearTimeout(watchdog);
              watchdog = setTimeout(function() {
                if ($binge) {
                  const next=bingeOrder.find(id=>!bingeTried.has(id));
                  const frame=document.getElementById('megaplay-frame');
                  if(next&&frame){bingeTried.add(next);bingeCurrent=next;pending=last>0?Math.floor(last):pending;seekSent=false;const u=new URL(frame.src);u.searchParams.set('servers',[next,...bingeOrder.filter(id=>id!==next&&!bingeTried.has(id))].join(','));frame.src=u.href;failAfter(${source.startupSeconds} * 1000,true);return;}
                }
                failed = true;
                window.NovaPlaybackProgress.postMessage(JSON.stringify({generation:$generation,event:{bingeFailure:true}}));
              }, ms);
            }
            if ($binge || $easy) failAfter(${source.startupSeconds} * 1000);
            window.addEventListener('message', function(e) {
              const frame = document.getElementById('megaplay-frame');
              if (!frame || e.source !== frame.contentWindow || e.origin !== $expectedOrigin) return;
              let data = e.data;
              if (typeof data === 'string') {
                if (data.length > 16384) return;
                try { data = JSON.parse(data); } catch (_) { return; }
              }
              if (!data || typeof data !== 'object' || Array.isArray(data)) return;
              if ($easy) {
                if (failed) return;
                const body = data.data || {}, info = body.player_info || {};
                const parts = new URL(frame.src).pathname.split('/');
                if (data.type !== 'PLAYER_EVENT' || info.mediaType !== parts[2] ||
                    String(parts[3].startsWith('tt') ? info.imdb : info.tmdb) !== parts[3] ||
                    (parts[2] === 'tv' && (String(info.season) !== parts[4] || String(info.episode) !== parts[5]))) return;
                const kind = body.player_status, t = body.player_progress, len = body.player_duration;
                if (['error','timeout','session_expired'].includes(kind)) { failAfter(1); return; }
                if (!Number.isFinite(t) || !Number.isFinite(len) || len <= 0 || len > 86400 || t < 0 || t > len + 1 ||
                    !['playing','paused','completed','seeked'].includes(kind)) return;
                if (pending && Math.abs(t-pending)>5) return;
                pending=0;
                clearTimeout(watchdog);
                if (kind==='playing') failAfter(${source.bufferingSeconds} * 1000);
                data={event:kind==='paused'?'pause':kind==='completed'?'ended':kind==='seeked'?'seeked':'timeupdate',
                      currentTime:t,duration:len};
              }
              if ($binge) {
                if (failed || data.source !== 'bingeapi_player') return;
                const kind = data.event, n = data.info;
                if (kind === 'error') { failAfter(2500); return; }
                if (kind === 'buffering' && n === true) { failAfter(${source.bufferingSeconds} * 1000); return; }
                if (kind === 'serverchange') { const id=bingeNames[String(n||'').trim().toLowerCase()];if(id&&id===bingeCurrent&&bingeWaiting)return;if(id){bingeCurrent=id;bingeTried.add(id);}if(last>0)pending=Math.floor(last);seekSent=false;failAfter(${source.startupSeconds} * 1000,true);return; }
                if (kind === 'duration' && Number.isFinite(n) && n > 0 && n <= 86400) duration = n;
                if (pending && !seekSent && ['duration','play','time'].includes(kind)) {
                  frame.contentWindow.postMessage({source:'bingeapi_player_command',command:'seek',value:pending}, $expectedOrigin);
                  seekSent = true;
                }
                if (kind === 'time' || kind === 'seek') {
                  if (!Number.isFinite(n) || n <= 0 || n > (duration || 86400) || (pending && Math.abs(n-pending)>5) || (kind==='time'&&bingeWaiting&&!pending&&last>0&&n<=last)) return;
                  pending = 0;
                  last = n;
                } else if (!last || !['play','pause','ended'].includes(kind)) return;
                clearTimeout(watchdog);bingeWaiting=false;
                data = {event:kind==='time'?'timeupdate':kind==='seek'?'seeked':kind,
                    currentTime:kind==='ended' && duration ? duration : last,duration:duration};
              }
              try {
                const payload = JSON.stringify({generation:$generation,event:data});
                if (payload.length <= 16384) window.NovaPlaybackProgress.postMessage(payload);
              } catch (_) {}
            });
            </script>
        """.trimIndent() else ""
        val sandbox = if (source.needsSandbox) "sandbox=\"allow-scripts allow-same-origin allow-presentation\"" else ""
        val page = """
            <!doctype html>
            <html>
            <head>
                <meta name="viewport" content="width=device-width,initial-scale=1">
                <style>html,body{margin:0;background:#000;height:100%}iframe{border:0;width:100%;height:100%;display:block}</style>
              $progressScript
            </head>
            <body><iframe id="megaplay-frame" title="MegaPlay" src="$url" $sandbox
              referrerpolicy="no-referrer" allow="fullscreen; autoplay; picture-in-picture; encrypted-media" allowfullscreen></iframe></body>
            </html>
        """.trimIndent()
        if (groupMode) {
            val document = browser
            val origin = source.url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString().trimEnd('/')
            if (document != null && bridgeAvailable && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                runCatching {
                    val script = assets.open("sync_embed.js").bufferedReader().use { it.readText() }
                        .replace("__NOVA_START_MS__", groupStartMs.toString())
                        .replace("__NOVA_SYNC_GENERATION__", generation.toString())
                        .replace("__NOVA_RUNTIME_MS__", groupRuntimeMs.coerceAtLeast(0L).toString())
                    val registration = WebViewCompat.addDocumentStartJavaScript(document, script, setOf(origin))
                    groupScriptRemoved = { registration.remove() }
                    groupOrigin = origin
                }.onFailure { message("Could not enable group controls for this source.") }
            } else message("Update Android System WebView to synchronize embedded playback.")
        } else if (bridgeAvailable && NovaApp.instance.isTv) browser?.let { document ->
            val origin = source.url.newBuilder().encodedPath("/").query(null).fragment(null)
                .build().toString().trimEnd('/')
            video = InAppVideo(root, document, origin, "megaplay-frame", { show ->
                toolbar.removeCallbacks(hideToolbar)
                if (!show) {
                    hideSoloToolbar()
                    surface.hidePointer()
                } else if (!closing && !isDestroyed) focusToolbar()
            }) { ms, paused, ended ->
                if (generation == progressGeneration && ms in 1..172800000L) {
                    captions?.measured(ms,paused,ended)
                    nativeProgress?.invoke(EmbedProgress(ms * 10000L, paused, paused || ended, ended))
                }
            }.also { it.install() }
        }
        browser?.loadDataWithBaseURL(EMBED_ORIGIN, page, "text/html", "UTF-8", null)
        embedLoaded = true
        focusWebPage()
        if (groupMode) {
            if (groupOrigin == null) message("Group playback cannot be confirmed for this source. Choose another source or leave the group.")
        } else if (!bridgeAvailable) {
            message("This WebView cannot track MegaPlay progress. Use the Jellyfin player to save your position.")
        } else if (requestedTicks > 0) {
            if (source.resumeParameter == null && !binge) {
                message("This source has no known resume support. Your saved position is protected.")
            } else {
                lifecycleScope.launch {
                    kotlinx.coroutines.delay(20_000L)
                    if (!closing && progressGeneration == generation && !resumeConfirmed) {
                        message("MegaPlay has not confirmed resume. Your saved position is protected.")
                    }
                }
            }
        }
    }

    private fun groupCommand(command: String, ms: Long = 0L) {
        val origin = groupOrigin ?: return
        val data = JSONObject().put("novaSyncCommand", command)
            .put("generation", progressGeneration).put("ms", ms)
        browser?.evaluateJavascript(
            "document.getElementById('megaplay-frame')?.contentWindow?.postMessage(" +
                "JSON.parse(" + JSONObject.quote(data.toString()) + ")," + JSONObject.quote(origin) + ")", null)
    }

    private fun acceptGroupSample(event: JSONObject) {
        if (!SyncPlay.inGroup || closing || groupOrigin == null) return
        val sample = EmbedSyncSample.parse(event, progressGeneration) ?: return
        val wasLoading = groupLoading
        groupSample = sample
        groupSampleAt = SystemClock.elapsedRealtime()
        groupMeasuredMs = sample.positionMs
        val pending = groupPendingMs
        if (pending != null && sample.ready) {
            if (kotlin.math.abs(sample.positionMs - pending) <= 900L) {
                groupPendingMs = null
            } else {
                // The command may have arrived before the new provider document was ready.
                if (groupSampleAt - groupLastSeekAt >= 1500L) {
                    groupLastSeekAt = groupSampleAt
                    groupCommand("seek", pending)
                }
                groupSample = sample.copy(ready = false)
                SyncPlay.onPlayerState(this, true)
                return
            }
        }
        if (sample.ready && groupPendingMs == null) {
            groupLoading = false
            groupButton?.isEnabled = true
            if (wasLoading) scheduleToolbarHide()
            if (wasLoading) message("Video ready for SyncPlay. Waiting for the group.")
            if (wasLoading && groupWantPlay && sample.paused) groupCommand("play")
        }
        // Use only measured, seek-confirmed samples. Startup zeros are valid for SyncPlay,
        // but never overwrite Continue Watching.
        if (!groupLoading && !event.optBoolean("seeking") && sample.positionMs > 0 && (sample.ready || sample.paused || sample.ended)) {
            captions?.measured(sample.positionMs,sample.paused,sample.ended)
            nativeProgress?.invoke(EmbedProgress(sample.positionMs * 10_000L, sample.paused, wasLoading || sample.ended, sample.ended))
        }
        if (!sample.ready && !sample.paused || event.optBoolean("seeking")) captions?.clearClock()
        if (sample.ended) {
            if (!groupEnded) {
                groupEnded = true
                if (!SyncPlay.onEnded()) SyncPlay.requestPause()
            }
            return
        }
        SyncPlay.onPlayerState(this, !sample.ready)
    }

    override val syncItemId: String? get() = if (groupMode && !closing) libraryId else null
    override val syncPositionMs: Long get() = groupMeasuredMs
    override val syncPlayWhenReady: Boolean get() = groupWantPlay
    override val syncReady: Boolean get() = !groupLoading && groupSample?.ready == true &&
        SystemClock.elapsedRealtime() - groupSampleAt <= 3000L
    override fun syncLoad(itemId: String, startMs: Long) {
        if (!groupMode || closing) return
        groupCommand("pause")
        // Re-evaluate each new queue item through the normal Jellyfin/Media3 path first.
        closePlayer(groupStop = true, nextGroupItem = itemId to startMs.coerceAtLeast(0L))
    }
    override fun syncPlay() {
        groupWantPlay = true
        groupButton?.text = "Group pause"
        groupCommand("play")
    }
    override fun syncPause() {
        groupWantPlay = false
        groupButton?.text = "Group play"
        groupCommand("pause")
    }
    override fun syncSeek(ms: Long) {
        val target = ms.coerceIn(0L, 172_800_000L)
        groupStartMs = target
        groupPendingMs = target
        groupLastSeekAt = SystemClock.elapsedRealtime()
        groupLoading = true
        groupSample = groupSample?.copy(ready = false)
        groupEnded = false
        if (!resumeConfirmed) resumeGate = EmbedResumeGate(target * 10_000L)
        groupCommand("seek", target)
    }
    override fun syncStop() {
        groupCommand("pause")
        closePlayer(groupStop = true)
    }

    private fun openNativePlayer(): Boolean {
        val fallback = nativeFallback ?: return false
        // Release the active document before starting Media3.
        browser?.stopLoading()
        browser?.loadUrl("about:blank")
        browser?.onPause()
        closePlayer(fallback)
        return true
    }

    private fun closePlayer(fallback: Intent? = null, groupStop: Boolean = false, nextGroupItem: Pair<String, Long>? = null) {
        if (closing) return
        if (groupMode) {
            groupCommand("pause")
            if (!groupStop && SyncPlay.inGroup) SyncPlay.requestPause()
            SyncPlay.detach(this)
            groupScriptRemoved?.invoke()
            groupScriptRemoved = null
        }
        removePictureDefault?.invoke()
        removePictureDefault = null
        video?.release()
        video = null
        captions?.close(); captions = null
        closing = true
        val reporter = progressReporter
        reporter?.stop(latestTicks)
        if (fallback == null && embedMode && libraryId.isNotBlank() && reporter == null && embedLoaded)
            message("No playback timestamp received. Continue Watching was unchanged.")
        lifecycleScope.launch {
            if (reporter != null) {
                val stopped = withTimeoutOrNull(4000L) { reporter.awaitStopped(); true }
                if (stopped != true && fallback != null) reporter.cancel()
            }
            if (fallback != null) {
                fallback.putExtra(PlayerActivity.EXTRA_TICKS, latestTicks)
                startActivity(fallback)
            }
            if (nextGroupItem != null && SyncPlay.inGroup &&
                SyncPlay.currentItemId == nextGroupItem.first.replace("-", "").lowercase(java.util.Locale.ROOT)) {
                PlayerActivity.start(this@WebPlaybackActivity, nextGroupItem.first, nextGroupItem.second * 10_000L, sync = true)
            }
            finish()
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
        if ((fullscreenView ?: browser)?.requestFocus() != true && embedMode) surface.requestFocus()
        if (fullscreenView == null) surface.showPointer()
        scheduleToolbarHide()
    }

    private fun groupToolbarVisible() = groupToolbarHost?.visibility == View.VISIBLE

    private fun showGroupToolbar() {
        if (!groupMode || closing) return
        groupToolbarHost?.visibility = View.VISIBLE
        groupToolbarHost?.bringToFront()
        toolbar.visibility = View.VISIBLE
        scheduleToolbarHide()
    }

    private fun hideGroupToolbar() {
        toolbar.removeCallbacks(hideToolbar)
        if (toolbar.hasFocus()) {
            if ((fullscreenView ?: browser)?.requestFocus() != true) surface.requestFocus()
        }
        groupToolbarHost?.visibility = View.GONE
    }

    private fun showSoloToolbar() {
        if (!embedMode || groupMode || closing) return
        groupToolbarHost?.visibility = View.VISIBLE
        groupToolbarHost?.bringToFront()
        toolbar.visibility = View.VISIBLE
        scheduleToolbarHide()
    }

    private fun hideSoloToolbar() {
        if (!embedMode || groupMode) return
        toolbar.removeCallbacks(hideToolbar)
        if (toolbar.hasFocus()) (fullscreenView ?: browser)?.requestFocus()
        toolbar.visibility = View.GONE
        groupToolbarHost?.visibility = View.GONE
    }

    private fun scheduleToolbarHide() {
        if (!embedMode || !embedLoaded) return
        if (groupMode) {
            if (!groupToolbarVisible()) return
            toolbar.removeCallbacks(hideToolbar)
            if (!groupTouchActive) toolbar.postDelayed(hideToolbar, CONTROLS_IDLE_MS)
            return
        }
        if (toolbar.visibility != View.VISIBLE) return
        toolbar.removeCallbacks(hideToolbar)
        if (!toolbar.hasFocus() && !groupTouchActive) toolbar.postDelayed(hideToolbar, CONTROLS_IDLE_MS)
    }

    private fun focusToolbar(): Boolean {
        if (fullscreenView != null && !embedMode) return false
        if (groupMode) showGroupToolbar() else if (embedMode) showSoloToolbar() else toolbar.visibility = View.VISIBLE
        toolbar.removeCallbacks(hideToolbar)
        val focused = openEpisode.requestFocus() || close.requestFocus()
        if (focused && embedMode) surface.hidePointer()
        if (groupMode) scheduleToolbarHide()
        return focused
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!embedMode || !::toolbar.isInitialized || closing) return super.dispatchTouchEvent(event)
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            groupTouchActive = true
            toolbar.removeCallbacks(hideToolbar)
        }
        // Dispatch first; revealing a hidden overlay must never intercept the tap
        // intended for the underlying provider, especially its fullscreen button.
        val handled = super.dispatchTouchEvent(event)
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            groupTouchActive = false
            if (action == MotionEvent.ACTION_UP && !closing) {
                if (groupMode) showGroupToolbar() else showSoloToolbar()
            }
            scheduleToolbarHide()
        }
        return handled
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (captions != null && event.keyCode == KeyEvent.KEYCODE_CAPTIONS) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) captions?.showSettings()
            return true
        }
        if (video?.key(event) == true) return true
        if (video?.ownsPlayback == true || !::surface.isInitialized) return super.dispatchKeyEvent(event)
        val toolbarFocused = toolbar.hasFocus()
        if (groupMode && event.action == KeyEvent.ACTION_DOWN && groupToolbarVisible()) scheduleToolbarHide()
        if (groupMode && event.keyCode == KeyEvent.KEYCODE_MENU) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (groupToolbarVisible() && embedLoaded) hideGroupToolbar() else focusToolbar()
            }
            return true
        }
        if (groupMode && event.keyCode in setOf(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY -> SyncPlay.requestUnpause()
                    KeyEvent.KEYCODE_MEDIA_PAUSE -> SyncPlay.requestPause()
                    else -> if (groupWantPlay) SyncPlay.requestPause() else SyncPlay.requestUnpause()
                }
            }
            return true
        }
        if (embedMode && !groupMode && event.keyCode == KeyEvent.KEYCODE_MENU) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (toolbarFocused && embedLoaded) {
                    focusWebPage()
                    hideSoloToolbar()
                } else {
                    focusToolbar()
                }
            }
            return true
        }
        if (toolbarFocused && event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            if (event.action == KeyEvent.ACTION_DOWN) focusWebPage()
            return true
        }
        if (!toolbarFocused && fullscreenView == null && surface.handleRemote(event, ::focusToolbar)) {
            if (event.action == KeyEvent.ACTION_DOWN) scheduleToolbarHide()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun exitGroupFullscreen() {
        val view = fullscreenView ?: return
        fullscreenView = null
        root.removeView(view)
        val callback = fullscreenCallback
        fullscreenCallback = null
        callback?.onCustomViewHidden()
        restoreImmersiveMode()
        if (!closing) {
            if (groupMode) showGroupToolbar() else showSoloToolbar()
            focusWebPage()
        }
    }

    private fun exitFullscreen(layout: LinearLayout) {
        if (embedMode) { exitGroupFullscreen(); return }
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
        restoreImmersiveMode()
        focusWebPage()
    }

    private fun message(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!embedMode) browser?.saveState(outState)
    }

    override fun onPause() {
        groupTouchActive = false
        if (groupMode && !closing && SyncPlay.inGroup) { SyncPlay.requestPause(); syncPause() }
        video?.pause()
        captions?.clearClock()
        if (embedMode && ::toolbar.isInitialized) {
            toolbar.removeCallbacks(hideToolbar)
            surface.hidePointer()
        }
        if (!closing) progressReporter?.progress(latestTicks, true)
        browser?.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        browser?.onResume()
        lastProgressSentAt = 0L
        if (::toolbar.isInitialized) scheduleToolbarHide()
    }

    override fun onDestroy() {
        captions?.close(); captions = null
        if (groupMode) {
            SyncPlay.detach(this)
            groupScriptRemoved?.invoke()
            groupScriptRemoved = null
        }
        removePictureDefault?.invoke()
        removePictureDefault = null
        video?.release()
        video = null
        progressReporter?.stop(latestTicks)
        if (::toolbar.isInitialized) toolbar.removeCallbacks(hideToolbar)
        val callback = fullscreenCallback
        fullscreenCallback = null
        fullscreenView = null
        callback?.onCustomViewHidden()
        browser?.let {
            (it.parent as? android.view.ViewGroup)?.removeView(it)
            it.stopLoading()
            it.webChromeClient = null
            it.destroy()
        }
        browser = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_KIND = "catalog_kind"
        private const val EXTRA_PROVIDER_ID = "catalog_provider_id"
        private const val EXTRA_SEASON = "catalog_season"
        private const val EXTRA_EPISODE = "catalog_episode"

        fun startCatalog(context: Context, kind: String, id: String, season: Int, episode: Int) {
            context.startActivity(Intent(context, WebPlaybackActivity::class.java)
                .putExtra(EXTRA_EMBED, true)
                .putExtra(EXTRA_KIND, kind)
                .putExtra(EXTRA_PROVIDER_ID, id)
                .putExtra(EXTRA_SEASON, season)
                .putExtra(EXTRA_EPISODE, episode))
        }

        private const val EXTRA_ITEM_ID = "web_item_id"
        private const val EXTRA_EMBED = "megaplay_embed"
        private const val EXTRA_SYNC_GROUP = "megaplay_sync_group"
        private const val EXTRA_START_TICKS = "megaplay_start_ticks"
        private const val EXTRA_NATIVE_FALLBACK = "native_fallback"
        private const val EMBED_BRIDGE_ORIGIN = "https://appassets.androidplatform.net"
        private const val EMBED_ORIGIN = "$EMBED_BRIDGE_ORIGIN/megaplay/"

        fun start(context: Context, itemId: String, embed: Boolean, startTicks: Long = 0L) =
            context.startActivity(playerIntent(context, itemId, embed, startTicks))

        fun startSync(context: Context, itemId: String, startTicks: Long) =
            context.startActivity(playerIntent(context, itemId, embed = true, startTicks = startTicks)
                .putExtra(EXTRA_SYNC_GROUP, true))

        fun startDefault(context: Context, itemId: String, startTicks: Long, nativePlayer: Intent) =
            context.startActivity(
                playerIntent(context, itemId, embed = true, startTicks = startTicks)
                    .putExtra(EXTRA_NATIVE_FALLBACK, nativePlayer),
            )

        private fun playerIntent(context: Context, itemId: String, embed: Boolean, startTicks: Long) =
            Intent(context, WebPlaybackActivity::class.java)
                .putExtra(EXTRA_ITEM_ID, itemId)
                .putExtra(EXTRA_EMBED, embed)
                .putExtra(EXTRA_START_TICKS, startTicks)
    }
}

/** Gives a TV remote a visible pointer for links and controls inside embedded web players. */
internal class RemotePointerSurface(context: Context, private val autoHide: Boolean) : FrameLayout(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private var cursorX = 0f
    private var cursorY = 0f
    private var visible = false
    private var positioned = false
    private val hideCursor = Runnable { hidePointer() }

    fun showPointer() {
        if (!positioned || (!visible && !autoHide)) {
            cursorX = width / 2f
            cursorY = height / 2f
            positioned = width > 0 && height > 0
        }
        visible = true
        if (autoHide) {
            removeCallbacks(hideCursor)
            postDelayed(hideCursor, CONTROLS_IDLE_MS)
        }
        invalidate()
    }

    fun hidePointer() {
        removeCallbacks(hideCursor)
        visible = false
        invalidate()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(hideCursor)
        super.onDetachedFromWindow()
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
        val wasVisible = visible
        showPointer()
        cursorX = cursorX.coerceIn(0f, width - 1f)
        cursorY = cursorY.coerceIn(0f, height - 1f)
        if (activate) {
            if (event.repeatCount == 0 && (wasVisible || !autoHide)) {
                val down = SystemClock.uptimeMillis()
                touch(MotionEvent.ACTION_DOWN, cursorY, down)
                touch(MotionEvent.ACTION_UP, cursorY, down)
            }
            return true
        }
        val (dx, dy) = requireNotNull(direction)
        val atTop = dy < 0 && cursorY == 0f
        if (atTop && event.repeatCount == 0 && focusToolbar()) {
            hidePointer()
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



