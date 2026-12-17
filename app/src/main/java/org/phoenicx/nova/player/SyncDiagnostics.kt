@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package org.phoenicx.nova.player

import android.util.Log
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.common.Player
import java.nio.ByteBuffer

/** Debug builds only. Never log URLs, item IDs, authentication or exception messages. */
internal class SyncDiagnostics : AnalyticsListener {
    @Volatile var renderClockUs = 0L
    @Volatile private var audioClockUs = AudioSink.CURRENT_POSITION_NOT_SET
    @Volatile private var inputPtsUs = 0L
    @Volatile private var nextSampleMs = 0L

    fun observe(output: AudioSink) = object : ForwardingAudioSink(output) {
        override fun getCurrentPositionUs(sourceEnded: Boolean): Long =
            super.getCurrentPositionUs(sourceEnded).also { audioClockUs = it }

        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            inputPtsUs = presentationTimeUs
            return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        }
    }

    // Input buffers run ahead of presentation. These are diagnostic samples, not
    // a lip-sync estimate. Video metadata is in stream time, not renderer time.
    fun frame(videoPtsUs: Long, releaseNs: Long, offsetMs: Int) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now < nextSampleMs) return
        nextSampleMs = now + 10_000
        Log.d("TVAudioSync", "videoPtsUs=$videoPtsUs releaseNs=$releaseNs audioInputPtsUs=$inputPtsUs " +
            "sinkClockUs=$audioClockUs rendererUs=$renderClockUs offsetMs=$offsetMs")
    }

    override fun onPositionDiscontinuity(eventTime: EventTime, oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo, reason: Int) {
        nextSampleMs = 0
        eventTime.note("discontinuity=$reason fromMs=${oldPosition.positionMs} toMs=${newPosition.positionMs}")
    }

    private val createdAt = android.os.SystemClock.elapsedRealtime()
    private var bufferingAt = 0L
    override fun onRenderedFirstFrame(eventTime: EventTime, output: Any, renderTimeMs: Long) =
        eventTime.note("firstFrameSincePlayerMs=${renderTimeMs - createdAt}")

    private fun EventTime.note(message: String) {
        Log.d("TVAudioSync", "positionMs=$currentPlaybackPositionMs bufferedMs=$totalBufferedDurationMs $message")
    }
    override fun onAudioTrackInitialized(eventTime: EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
        with(audioTrackConfig) {
            eventTime.note("AudioTrack encoding=$encoding rate=$sampleRate mask=$channelConfig offload=$offload bufferBytes=$bufferSize")
        }
    }
    override fun onAudioDecoderInitialized(eventTime: EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) =
        eventTime.note("audioDecoder=$decoderName")
    override fun onVideoDecoderInitialized(eventTime: EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) =
        eventTime.note("videoDecoder=$decoderName")
    override fun onAudioUnderrun(eventTime: EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) =
        eventTime.note("underrun lastFeedMs=$elapsedSinceLastFeedMs")
    override fun onAudioSinkError(eventTime: EventTime, audioSinkError: Exception) =
        eventTime.note("sinkError=${audioSinkError.javaClass.simpleName}")
    override fun onDroppedVideoFrames(eventTime: EventTime, droppedFrames: Int, elapsedMs: Long) =
        eventTime.note("dropped=$droppedFrames elapsedMs=$elapsedMs")
    override fun onVideoFrameProcessingOffset(eventTime: EventTime, totalProcessingOffsetUs: Long, frameCount: Int) =
        eventTime.note("meanFrameProcessingOffsetUs=${totalProcessingOffsetUs / frameCount.coerceAtLeast(1)}")
    override fun onPlaybackStateChanged(eventTime: EventTime, state: Int) {
        if (state == Player.STATE_BUFFERING) bufferingAt = eventTime.realtimeMs
        if (state == Player.STATE_READY && bufferingAt != 0L) {
            eventTime.note("bufferingMs=${eventTime.realtimeMs - bufferingAt}")
            bufferingAt = 0
        }
        eventTime.note("state=$state")
    }
}
