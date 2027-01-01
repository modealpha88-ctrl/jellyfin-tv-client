package org.phoenicx.nova.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.phoenicx.nova.NovaApp
import org.phoenicx.nova.data.PlaybackSource

/** Serialize start/progress/stop so that late progress cannot overwrite the final position. */
internal class EmbedProgressReporter(private val itemId: String, private val profile: String) {
    private data class Update(val ticks: Long, val paused: Boolean, val stop: Boolean = false)
    private val updates = Channel<Update>(Channel.CONFLATED)
    private val app = NovaApp.instance
    private val source = PlaybackSource(
        url = "", mediaSourceId = itemId, playSessionId = null,
        isTranscoding = false, externalSubs = emptyList(),
    )
    var failed = false
        private set
    private var runtime: Double? = null
    private val job = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
        var started = false
        var runtimeSent = false
        for (update in updates) {
            if (app.prefs.activeKey != profile) break
            // The plugin fills a missing duration only for a managed movie.
            if (!runtimeSent) runtime?.let { seconds ->
                runtimeSent = true
                runCatching { app.api.registerMovieRuntime(itemId, seconds) }
            }
            if (app.prefs.activeKey != profile) break
            if (!started) {
                started = app.api.reportStart(itemId, source, update.ticks).isSuccess
                failed = !started
            }
            if (update.stop) {
                if (app.prefs.activeKey == profile) {
                    val result = app.api.reportStopped(itemId, source, update.ticks)
                    if (app.prefs.activeKey == profile) {
                        failed = result.isFailure
                        if (failed) android.widget.Toast.makeText(app, "Jellyfin could not save the final playback time.", android.widget.Toast.LENGTH_LONG).show()
                        else ResumeRefresh.saved()
                    }
                }
                break
            }
            if (app.prefs.activeKey == profile)
                failed = app.api.reportProgress(itemId, source, update.ticks, update.paused).isFailure
        }
    }
    private var closed = false
    fun progress(ticks: Long, paused: Boolean, duration: Double? = null) {
        if (duration != null) runtime = duration
        if (!closed && ticks > 0) updates.trySend(Update(ticks, paused))
    }
    fun stop(ticks: Long) {
        if (closed) return
        closed = true
        updates.trySend(Update(ticks, false, stop = true))
        updates.close()
    }
    suspend fun awaitStopped() = job.join()
    fun cancel() { updates.cancel(); job.cancel() }
}
