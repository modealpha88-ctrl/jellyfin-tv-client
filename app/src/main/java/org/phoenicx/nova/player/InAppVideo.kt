@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package org.phoenicx.nova.player

import android.graphics.Color
import android.view.Gravity
import android.view.KeyEvent
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.TextView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.io.IOException

/** One per document. The parent already checks frame identity, origin and generation. */
internal class InAppVideo(
    private val root: FrameLayout,
    private val web: WebView,
    private val origin: String,
    private val frame: String,
    private val chrome: (Boolean) -> Unit,
    private val progress: (Long, Boolean, Boolean) -> Unit,
) {
    private val context = root.context
    private var removeScript: (() -> Unit)? = null
    private var candidate: String? = null
    private var player: ExoPlayer? = null
    var onControllerVisibility: ((Boolean) -> Unit)? = null
    fun focusNative() { screen?.requestFocus() }
    val nativeActive get() = screen != null
    private var screen: PlayerView? = null
    private var controls = false
    private var dismissed = false
    private var started = false
    private var offset = 0L
    val ownsPlayback get() = player != null || candidate != null
    val active get() = ownsPlayback || controls
    val mode get() = when {
        player != null -> "Media3"
        controls -> "TV controls · embedded video"
        else -> "Provider player"
    }
    private val hint = TextView(context).apply {
        setTextColor(Color.WHITE)
        setBackgroundColor(0xe0151820.toInt())
        gravity = Gravity.CENTER
        textSize = 16f
        setPadding(12, 15, 12, 15)
    }
    private val hideHint = Runnable { root.removeView(hint) }
    private fun hint(text: String) {
        root.removeCallbacks(hideHint)
        if (hint.parent == null) root.addView(hint, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        hint.text = text
        root.postDelayed(hideHint, 3000)
    }

    fun install(resumeMs: Long = 0) {
        if (!origin.startsWith("https://") ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        try {
            val script = SCRIPT.replace("__RESUME_MS__", resumeMs.coerceIn(0L, 86_400_000L).toString())
            val registration = WebViewCompat.addDocumentStartJavaScript(web, script, setOf(origin))
            removeScript = { registration.remove() }
        } catch (_: RuntimeException) {
            // Older WebView builds keep their usual provider UI.
        }
    }

    private fun command(name: String, timeMs: Long = 0, url: String? = null) {
        val data = JSONObject().put("tvCommand", name).put("time", timeMs / 1000.0)
        if (url != null) data.put("url", url)
        web.evaluateJavascript("document.getElementById('$frame')?.contentWindow?.postMessage(" +
            "JSON.parse(" + JSONObject.quote(data.toString()) + ")," + JSONObject.quote(origin) + ")", null)
    }

    fun restartEpisode() {
        player?.seekTo(0)
        command("restartEpisode")
    }

    fun receive(event: JSONObject): Boolean {
        if (!event.has("novaVideo")) return false
        if (dismissed || removeScript == null || TvEngine.current() == TvEngine.EMBED) return true
        if (event.optString("novaVideo") == "offer" && (!root.isShown || !root.hasWindowFocus())) return true
        when (event.optString("novaVideo")) {
            "offer" -> if (!active) {
                val raw = event.optString("url")
                val duration = event.optDouble("duration")
                val time = event.optDouble("time")
                if (!duration.isFinite() || duration !in 60.0..172800.0 || !time.isFinite() ||
                    time !in 0.0..duration) return true
                when (tvVideoMode(event.optBoolean("playing"), event.optBoolean("encrypted", true),
                    event.optBoolean("tracks", true), eligibleVideo(raw, origin))) {
                    "native" -> {
                        candidate = raw
                        command("take", url = raw)
                        root.postDelayed(takeTimeout, 3500)
                    }
                    "controls" -> {
                        controls = true
                        chrome(false)
                        hint("OK  Play / pause     ◀ ▶  10 seconds     Back  Server controls")
                    }
                }
            }
            "paused" -> candidate?.let { url ->
                root.removeCallbacks(takeTimeout)
                candidate = null
                val t = event.optDouble("time", 0.0)
                offset = if (t.isFinite() && t in 0.0..172800.0) (t * 1000).toLong() else 0
                command("ack")
                try { start(url) } catch (_: RuntimeException) { returnToPage(true) }
            }
            "state" -> if (controls) {
                val seconds = event.optDouble("time", 0.0).toInt().coerceIn(0, 172800)
                val action = if (event.optBoolean("paused")) "Paused" else "Playing"
                hint("$action   ${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}     Back  Server controls")
            }
            "gone" -> if (player == null) reset()
        }
        return true
    }

    private val takeTimeout = Runnable { if (candidate != null) returnToPage(true) }
    private val prepareTimeout = Runnable { if (player != null && !started) returnToPage(true) }
    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (started && p.isPlaying) progress(p.currentPosition, false, false)
            root.postDelayed(this, 1000)
        }
    }

    private fun start(url: String) {
        // Isolated transport. No Jellyfin headers, cookies, or cross-origin redirects.
        val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .addInterceptor { chain ->
                val target = chain.request().url
                if (!target.isHttps || target.port != 443 || target.username.isNotEmpty() ||
                    target.password.isNotEmpty() || "https://" + target.host != origin)
                    throw IOException("Unsupported video origin")
                chain.proceed(chain.request())
            }.build()
        val sources = DefaultMediaSourceFactory(OkHttpDataSource.Factory(client).setContentTypePredicate { acceptsMediaResponse(it) })
        val prefs = context.getSharedPreferences("audio_sync_media3_tv", 0)
        val sync = AudioSync(ms = prefs.getInt("ms", 0).coerceIn(-5000, 5000),
            stereo = prefs.getBoolean("stereo", false), pass = prefs.getBoolean("pass", true),
            software = prefs.getBoolean("software", false))
        val renderers = SyncRenderers(context, !sync.encoded, sync.stereo, null, true, sync.software) { sync }
            .setEnableDecoderFallback(true)
        val p = ExoPlayer.Builder(context, renderers).setMediaSourceFactory(sources).build()
        player = p
        p.setAudioAttributes(AudioAttributes.DEFAULT, true)
        p.setHandleAudioBecomingNoisy(true)
        chrome(false)
        val view = PlayerView(context)
        screen = view
        view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
            if (screen === view) onControllerVisibility?.invoke(visibility == android.view.View.VISIBLE)
        })
        view.setBackgroundColor(Color.BLACK)
        view.setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
        view.setShowSubtitleButton(true)
        view.keepScreenOn = true
        view.player = p
        root.addView(view, FrameLayout.LayoutParams(-1, -1))
        view.requestFocus()
        view.showController()
        onControllerVisibility?.invoke(view.isControllerFullyVisible)
        p.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (player === p) {
                    started = true
                    root.removeCallbacks(prepareTimeout)
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (player === p && state == Player.STATE_ENDED && started)
                    progress(p.currentPosition, true, true)
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (player === p && started) progress(p.currentPosition, !isPlaying, false)
            }
            override fun onPlayerError(error: PlaybackException) {
                root.post { if (player === p) returnToPage(true) }
            }
        })
        root.postDelayed(prepareTimeout, 12000)
        root.post(tick)
        p.setMediaItem(MediaItem.fromUri(url), offset)
        p.prepare()
        p.play()
    }

    fun key(event: KeyEvent): Boolean {
        if (!active) return false
        if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_MENU) {
            if (event.action == KeyEvent.ACTION_UP) returnToPage(false)
            return true
        }
        if (player != null) return false // PlayerView receives the transport keys.
        val action = when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> "toggle"
            KeyEvent.KEYCODE_MEDIA_PLAY -> "play"
            KeyEvent.KEYCODE_MEDIA_PAUSE -> "pause"
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> "forward"
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> "rewind"
            else -> return false
        }
        if (controls && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) command(action)
        return true
    }

    fun pause() {
        player?.pause()
        if (controls) command("pause")
        if (candidate != null) returnToPage(false)
    }

    fun returnToPage(failed: Boolean) {
        val time = if (started) player?.currentPosition ?: offset else offset
        dismissed = true
        reset()
        command(if (failed) "fallback" else "return", time)
        if (failed) hint("Using the embedded player")
    }

    private fun reset() {
        root.removeCallbacks(prepareTimeout)
        root.removeCallbacks(takeTimeout)
        root.removeCallbacks(tick)
        root.removeCallbacks(hideHint)
        root.removeView(hint)
        val old = player
        player = null
        candidate = null
        controls = false
        if (old != null && started) progress(old.currentPosition, true, false)
        started = false
        screen?.let { it.player = null; root.removeView(it) }
        screen = null
        old?.release()
        chrome(true)
    }

    fun release() {
        dismissed = true
        removeScript?.invoke()
        removeScript = null
        reset()
    }

    private companion object {
        const val SCRIPT = """
(() => {
  if (window.parent === window || window.parent !== window.top) return;
  const host = 'https://appassets.androidplatform.net';
  let current, taken = false, skipped = null, timer;
  const send = (action, extra) => parent.postMessage(Object.assign({novaVideo:action}, extra), host);
  // Observe real video time independently of player takeover. The app-owned
  // parent checks the sender and origin before accepting these messages.
  let observed = null, lastSample = -1, resumeAt = __RESUME_MS__ / 1000;
  function resumeVideo(v) {
    if (!resumeAt || !v || v.seeking || !Number.isFinite(v.duration) ||
        v.duration < 60 || resumeAt >= v.duration || v.paused || v.ended) return;
    if (v.currentTime >= resumeAt) { resumeAt = 0; return; }
    if (!v.seekable.length) return;
    const target = resumeAt;
    resumeAt = 0;
    try { v.currentTime = target; } catch (_) { /* keep manual seek available */ }
  }
  function sample(type, v) {
    if (!taken && v === observed && (type === 'playing' || type === 'timeupdate')) resumeVideo(v);
    if (taken || !v || v !== observed || v.seeking || !Number.isFinite(v.currentTime) ||
        v.currentTime <= 0 || !Number.isFinite(v.duration) || v.duration < 60 ||
        v.currentTime > v.duration + 2) return;
    if (type === 'timeupdate' && Math.abs(v.currentTime - lastSample) < 1) return;
    lastSample = v.currentTime;
    parent.postMessage({type, currentTime:v.currentTime, duration:v.duration,
      paused:v.paused, novaSample:true}, host);
  }
  document.addEventListener('playing', e => {
    const v = e.target;
    if (taken || !(v instanceof HTMLVideoElement) || !v.isConnected || v.srcObject ||
        v.clientWidth < innerWidth * .45 || v.paused) return;
    observed = v;
    lastSample = -1;
    sample('playing', v);
  }, true);
  for (const type of ['timeupdate','pause','seeked','ended'])
    document.addEventListener(type, e => sample(type, e.target), true);
  document.addEventListener('emptied', e => { if (e.target === observed) observed = null; }, true);
  window.addEventListener('pagehide', () => sample('pause', observed));
  function offer(v) {
    if (!(v instanceof HTMLVideoElement) || !v.isConnected || v.paused || v.ended ||
        v.mediaKeys || v.srcObject || v === skipped || v.muted ||
        !Number.isFinite(v.duration) || v.duration < 60 || v.clientWidth < innerWidth * .45) return;
    if (taken) { v.pause(); return; }
    if (current && current !== v) forget();
    if (current === v) return;
    current = v;
    const src = v.currentSrc || '';
    send('offer', {url:src.indexOf(location.origin + '/') === 0 && src.length <= 4096 ? src : '',
        tracks:v.textTracks.length > 0, time:v.currentTime, duration:v.duration,
        playing:!v.paused, encrypted:!!v.mediaKeys});
  }
  const forget = () => {
    clearTimeout(timer);
    if (current && !taken) send('gone');
    current = null;
  };
  document.addEventListener('playing', e => offer(e.target), true);
  document.addEventListener('emptied', e => {
    if (e.target === skipped) skipped = null;
    if (e.target === current && !taken) forget();
  }, true);
  document.addEventListener('ended', e => { if (e.target === current && !taken) forget(); }, true);
  window.addEventListener('pagehide', forget);
  window.addEventListener('message', e => {
    if (e.source !== parent || e.origin !== host || !e.data || !e.data.tvCommand) return;
    const v = current, cmd = e.data.tvCommand;
    if (cmd === 'restartEpisode') {
      resumeAt = 0;
      if (observed && !taken) observed.currentTime = 0;
      return;
    }
    if (!v) return;
    if (cmd === 'take') {
      if (!v.isConnected || v.paused || v.mediaKeys || v.currentSrc !== e.data.url) {
        send('gone'); current = null; return;
      }
      taken = true;
      v.pause();
      send('paused', {time:v.currentTime});
      timer = setTimeout(() => { if (taken) { taken = false; skipped = v; current = null; v.play().catch(()=>{}); } }, 5000);
    } else if (cmd === 'ack') {
      clearTimeout(timer);
    } else if (cmd === 'return' || cmd === 'fallback') {
      clearTimeout(timer);
      taken = false;
      if (e.data.time > 0 && e.data.time < v.duration) v.currentTime = e.data.time;
      skipped = v;
      current = null;
      if (cmd === 'fallback') v.play().catch(()=>{}); else v.pause();
    } else if (!taken) {
      if (cmd === 'toggle') { if (v.paused) v.play().catch(()=>{}); else v.pause(); }
      if (cmd === 'pause') v.pause();
      if (cmd === 'play') v.play().catch(()=>{});
      if (cmd === 'forward' || cmd === 'rewind')
        v.currentTime = Math.min(v.duration, Math.max(0, v.currentTime + (cmd === 'forward' ? 10 : -10)));
      send('state', {time:v.currentTime, duration:v.duration, paused:v.paused});
    }
  });
})();
"""
    }
}
