package org.phoenicx.nova.player

import org.json.JSONObject
import java.util.Locale

/** Only actual player telemetry can advance Jellyfin's watch position. */
internal data class EmbedProgress(val ticks: Long, val paused: Boolean, val immediate: Boolean, val ended: Boolean = false) {
    companion object {
        fun parse(raw: String): EmbedProgress? {
            if (raw.length > 16384) return null
            val root = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            val body = root.optJSONObject("data") ?: root
            val data = body.optJSONObject("data") ?: body
            val type = sequenceOf(root, body, data).flatMap { obj ->
                sequenceOf("event", "type", "eventName").map { obj.optString(it) }
            }.map { it.lowercase(Locale.ROOT) }.firstOrNull {
                it in setOf("timeupdate", "play", "playing", "pause", "seeked", "ended")
            } ?: return null
            val seconds = data.optDouble("currentTime", body.optDouble("currentTime", root.optDouble("currentTime", Double.NaN)))
            if (!seconds.isFinite() || seconds <= 0 || seconds > 172800) return null
            val duration = data.optDouble("duration", body.optDouble("duration", root.optDouble("duration", Double.NaN)))
            if (duration.isFinite() && duration > 0 && seconds > duration + 2) return null
            return EmbedProgress(
                (seconds * 10_000_000).toLong(),
                type == "pause" || type == "ended" || data.optBoolean("paused", body.optBoolean("paused", root.optBoolean("paused"))),
                type in setOf("play", "playing", "pause", "seeked", "ended"),
                ended = type == "ended",
            )
        }
    }
}

/** Ignore startup zeroes and early timestamps until an existing resume has been confirmed. */
internal class EmbedResumeGate(private val requestedTicks: Long) {
    private var confirmed = false
    fun accept(progress: EmbedProgress): Boolean {
        if (progress.ticks <= 0) return false
        if (!confirmed && requestedTicks > 0 &&
            progress.ticks < (requestedTicks - 100_000_000L).coerceAtLeast(1L)) return false
        confirmed = true
        return true
    }
}

internal fun needsEmbedBookmark(runtimeTicks: Long?): Boolean = (runtimeTicks ?: 0L) <= 0L
