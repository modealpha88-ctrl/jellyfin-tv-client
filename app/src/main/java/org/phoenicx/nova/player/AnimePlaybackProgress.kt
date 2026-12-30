package org.phoenicx.nova.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.phoenicx.nova.data.AnimePlaybackLaunch
import org.phoenicx.nova.data.MAX_ANIME_POSITION_SECONDS
import org.phoenicx.nova.data.MegaPlayAnimePlaybackApi
import java.io.IOException
import java.math.BigDecimal

internal data class AnimePlaybackUpdate(
    val positionSeconds: BigDecimal,
    val playing: Boolean,
    val ended: Boolean = false,
    val writeNow: Boolean = false,
)

/** Accept messages only after the activity verifies the exact iframe, bridge and player generation. */
internal class AnimePlaybackProgress(savedPositionSeconds: BigDecimal?) {
    private var pendingResume = savedPositionSeconds?.takeIf { it > BigDecimal.ZERO && it <= MAX_ANIME_POSITION_SECONDS }
    private var latest: AnimePlaybackUpdate? = null
    private var lastWriteMillis: Long? = null
    var hasPlayback: Boolean = false
        private set
    val awaitingResume: Boolean get() = pendingResume != null

    fun acceptTrustedMessage(raw: String, elapsedMillis: Long): AnimePlaybackUpdate? {
        if (raw.length > 4096 || latest?.ended == true) return null
        val event = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        // Anixo now emits JW Player events. The TV document script also samples
        // the video element independently. Both have passed the iframe checks.
        val rawType = event.optString("type")
        val sample = event.optBoolean("novaSample")
        val jw = event.optString("source") == "jwplayer" && event.optString("event") == rawType
        val type = when {
            rawType.startsWith("aniembed:") -> rawType
            !sample && !jw -> return null
            rawType == "ended" || rawType == "complete" -> "aniembed:ended"
            rawType == "playing" || rawType == "seeked" -> "aniembed:timeupdate"
            rawType in setOf("timeupdate", "pause", "play") -> "aniembed:$rawType"
            else -> return null
        }
        if (type == "aniembed:ended") {
            if (pendingResume != null) return null
            return latest?.copy(playing = false, ended = true, writeNow = true)?.also { latest = it }
        }
        if (type !in TIMED_EVENTS) return null
        val position = event.number("currentTime") ?: return null
        if (position <= BigDecimal.ZERO || position > MAX_ANIME_POSITION_SECONDS) return null
        if ((sample || jw) && !event.has("duration")) return null
        if (event.has("duration")) {
            val duration = event.number("duration") ?: return null
            if (duration < position || duration > MAX_ANIME_POSITION_SECONDS) return null
            if ((sample || jw) && duration < BigDecimal("60")) return null
        }

        hasPlayback = true
        val resume = pendingResume
        val previous = latest
        if (resume != null && position < resume - minOf(RESUME_MARGIN, resume * BigDecimal("0.5"))) return null
        if (previous != null && position <= RESET_WINDOW && previous.positionSeconds - position > RESET_MARGIN) return null
        pendingResume = null
        val playing = when (type) {
            "aniembed:play" -> true
            "aniembed:pause" -> false
            else -> (event.opt("paused") as? Boolean)?.not() ?: previous?.playing ?: true
        }
        val lastWrite = lastWriteMillis
        val shouldWrite = lastWrite == null || type == "aniembed:pause" || elapsedMillis - lastWrite >= WRITE_INTERVAL
        if (shouldWrite) lastWriteMillis = elapsedMillis
        return AnimePlaybackUpdate(position, playing, writeNow = shouldWrite).also { latest = it }
    }

    // A replacement stream can report zero or an ended event from the old source.
    // Keep the last confirmed position available for a final save during recovery.
    fun protectForFailover() {
        latest?.takeUnless { it.ended }?.let { pendingResume = it.positionSeconds }
    }

    fun allowRestartFromBeginning() {
        if (latest?.ended == true) return
        pendingResume = null
        latest = null
        lastWriteMillis = null
    }

    fun finalUpdate(): AnimePlaybackUpdate? = latest?.takeUnless { it.ended }

    private fun JSONObject.number(key: String): BigDecimal? =
        (opt(key) as? Number)?.toString()?.toBigDecimalOrNull()
            ?.takeIf { it.scale() in -28..28 && it.precision() <= 28 }

    private companion object {
        val TIMED_EVENTS = setOf("aniembed:play", "aniembed:pause", "aniembed:timeupdate")
        val RESUME_MARGIN = BigDecimal("10")
        val RESET_WINDOW = BigDecimal("15")
        val RESET_MARGIN = BigDecimal("30")
        const val WRITE_INTERVAL = 15000L
    }
}

/** Main-thread producer and serialized writer for one account and catalog episode. */
internal class AnimeProfileProgressReporter(
    private val playbackApi: MegaPlayAnimePlaybackApi,
    private val launch: AnimePlaybackLaunch,
    resumeSeconds: BigDecimal?,
    private val onSaveError: () -> Unit = {},
) {
    private val progress = AnimePlaybackProgress(resumeSeconds)
    val hasPlayback: Boolean get() = progress.hasPlayback
    val awaitingResume: Boolean get() = progress.awaitingResume
    fun protectForFailover() = progress.protectForFailover()

    private val pending = Channel<AnimePlaybackUpdate>(Channel.CONFLATED)
    private var closed = false
    private var watchedSaved = false
    suspend fun markWatched(): Boolean {
        if (!closed) {
            val update = progress.finalUpdate() ?: return false
            pending.trySend(update.copy(playing = false, ended = true, writeNow = true))
            closed = true
            pending.close()
        }
        writer.join()
        return watchedSaved
    }
    private val writer = CoroutineScope(Dispatchers.Main.immediate).launch {
        for (update in pending) {
            if (!playbackApi.isCurrentSession()) break
            try {
                playbackApi.saveProgress(launch, update.positionSeconds, update.ended)
                if (update.ended) watchedSaved = true
            } catch (_: IOException) {
                if (playbackApi.isCurrentSession()) onSaveError()
            }
        }
    }.also { job -> job.invokeOnCompletion { pending.cancel() } }

    fun acceptTrustedMessage(raw: String, elapsedMillis: Long): AnimePlaybackUpdate? {
        if (closed) return null
        if (!playbackApi.isCurrentSession()) {
            cancel()
            return null
        }
        val update = progress.acceptTrustedMessage(raw, elapsedMillis) ?: return null
        if (update.writeNow) pending.trySend(update)
        if (update.ended) finish()
        return update
    }

    fun allowRestartFromBeginning() {
        if (!closed) progress.allowRestartFromBeginning()
    }

    fun flushOnPause() {
        if (closed) return
        if (!playbackApi.isCurrentSession()) {
            cancel()
            return
        }
        progress.finalUpdate()?.let { pending.trySend(it) }
    }

    fun finish() {
        if (closed) return
        flushOnPause()
        closed = true
        pending.close()
    }

    suspend fun awaitFinished() = writer.join()

    fun cancel() {
        closed = true
        pending.cancel()
        writer.cancel()
    }
}
