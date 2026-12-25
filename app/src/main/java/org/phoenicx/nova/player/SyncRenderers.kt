@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package org.phoenicx.nova.player

import android.content.Context
import android.os.Handler
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.VideoRendererEventListener

internal class SyncRenderers(
    context: Context,
    private val pcm: Boolean,
    private val stereo: Boolean,
    private val diagnostics: SyncDiagnostics?,
    private val tv: Boolean,
    private val preferVideoExtensions: Boolean,
    private val timing: () -> AudioSync,
) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink? {
        val output = if (pcm) decodedSink() else
            super.buildAudioSink(context, enableFloatOutput, enableAudioOutputPlaybackParams) ?: return null
        return diagnostics?.observe(output) ?: output
    }

    @Suppress("DEPRECATION")
    private fun decodedSink(): AudioSink {
        // Context-free sink uses PCM-only capabilities. Limit to 16-bit for the mixer.
        val sink = DefaultAudioSink.Builder()
        if (stereo) {
            val mixer = ChannelMixingAudioProcessor()
            for (channels in 1..6) mixer.putChannelMixingMatrix(ChannelMixingMatrix.createForConstantPower(channels, 2))
            // Android 6.1 and 7.1 layouts: front pair, centre, LFE, rear pair, then centre or side pair.
            val base = floatArrayOf(1f,0f, 0f,1f, .707f,.707f, 0f,0f, .5f,0f, 0f,.5f)
            mixer.putChannelMixingMatrix(ChannelMixingMatrix(7, 2, base + floatArrayOf(.5f,.5f)))
            mixer.putChannelMixingMatrix(ChannelMixingMatrix(8, 2, base + floatArrayOf(.5f,0f, 0f,.5f)))
            sink.setAudioProcessors(arrayOf(mixer))
        }
        return sink.build()
    }

    override fun buildVideoRenderers(
        context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean, eventHandler: Handler, eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long, out: ArrayList<Renderer>,
    ) {
        val first = out.size
        // A software audio preference should never select the experimental FFmpeg video decoder.
        val videoMode = if (preferVideoExtensions) extensionRendererMode else EXTENSION_RENDERER_MODE_ON
        super.buildVideoRenderers(context, videoMode, mediaCodecSelector, enableDecoderFallback,
            eventHandler, eventListener, allowedVideoJoiningTimeMs, out)
        if (!tv) return
        for (i in first until out.size) out[i] = TimedVideoRenderer(out[i], diagnostics, timing)
    }
}

internal class TimedVideoRenderer(
    delegate: Renderer,
    private val diagnostics: SyncDiagnostics?,
    private val timing: () -> AudioSync,
) : ForwardingRenderer(delegate) {
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        diagnostics?.renderClockUs = positionUs
        super.render(timing().videoTime(positionUs), elapsedRealtimeUs)
    }

    override fun getDurationToProgressUs(positionUs: Long, elapsedRealtimeUs: Long) =
        super.getDurationToProgressUs(timing().videoTime(positionUs), elapsedRealtimeUs)
}
