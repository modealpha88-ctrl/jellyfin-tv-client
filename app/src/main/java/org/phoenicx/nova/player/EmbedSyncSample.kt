package org.phoenicx.nova.player

import org.json.JSONObject

/** A measured, generation-bound HTML video sample; not a guessed provider clock. */
internal data class EmbedSyncSample(
    val positionMs: Long, val durationMs: Long, val ready: Boolean, val paused: Boolean, val ended: Boolean,
) {
    companion object {
        fun parse(event: JSONObject, generation: Int): EmbedSyncSample? {
            if (!event.optBoolean("novaSync") || event.optInt("syncGeneration", -1) != generation) return null
            val time = event.optDouble("time")
            val duration = event.optDouble("duration")
            if (!duration.isFinite() || duration !in 60.0..172800.0 ||
                !time.isFinite() || time < 0 || time > duration + .5) return null
            if (!event.has("paused") || !event.has("ready") || !event.has("ended") || !event.has("seeking")) return null
            val ended = event.optBoolean("ended")
            return EmbedSyncSample((time*1000).toLong(), (duration*1000).toLong(),
                event.optBoolean("ready") && !ended && !event.optBoolean("seeking"),
                event.optBoolean("paused", true), ended)
        }
    }
}
