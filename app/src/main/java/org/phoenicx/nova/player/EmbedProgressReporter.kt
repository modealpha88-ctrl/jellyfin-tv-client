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
    private data class Update(val ticks: Long, val paused: Boolean, val stop: Boolean = false, val ended: Boolean = false)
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
        var useBookmarks: Boolean? = null
        var completionSaved = false
        for (update in updates) {
            if (app.prefs.activeKey != profile) break
            // The plugin fills a missing duration only for a managed movie.
            if (!runtimeSent) runtime?.let { seconds ->
                runtimeSent = true
                runCatching { app.api.registerMovieRuntime(itemId, seconds) }
            }
            if (app.prefs.activeKey != profile) break
            // Select one reporting path for this session. Never send a normal stop after a bookmark.
            if (useBookmarks == null) {
                val knownTicks = runCatching { app.api.item(itemId).runTimeTicks }.getOrNull()
                useBookmarks = needsEmbedBookmark(knownTicks)
            }
            if (app.prefs.activeKey != profile) break
            if (useBookmarks) {
                val result = runCatching {
                    if (update.ended) {
                        if (!completionSaved) app.api.setPlayed(itemId, true)
                        completionSaved = true
                    } else app.api.saveEmbedBookmark(itemId, update.ticks)
                }
                if (app.prefs.activeKey != profile) break
                failed = result.isFailure
                if (update.stop || update.ended) {
                    if (!failed) ResumeRefresh.saved()
                    else if (update.stop) android.widget.Toast.makeText(app, "Jellyfin could not save the final playback time.", android.widget.Toast.LENGTH_LONG).show()
                }
                if (update.stop) break
                continue
            }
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
    private var completed = false
    fun progress(ticks: Long, paused: Boolean, duration: Double? = null, ended: Boolean = false) {
        if (closed || completed || ticks <= 0) return
        completed = ended
        if (duration != null) runtime = duration
        updates.trySend(Update(ticks, paused, ended = ended))
    }
    fun stop(ticks: Long) {
        if (closed) return
        closed = true
        updates.trySend(Update(ticks, false, stop = true, ended = completed))
        updates.close()
    }
    suspend fun awaitStopped() = job.join()
    fun cancel() { updates.cancel(); job.cancel() }
}
