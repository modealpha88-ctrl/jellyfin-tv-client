package org.phoenicx.nova

import android.os.SystemClock
import android.util.Log
import android.view.FrameMetrics
import android.view.Window
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Response

/** Diagnostic APK only. Log timing and coarse operation names, never request data. */
internal class TvNetworkMetrics : EventListener() {
    private var started = 0L
    private var dns = 0L
    private var dnsMs = 0L
    private var sent = 0L
    private var connect = 0L
    private var connectMs = 0L

    override fun callStart(call: Call) { started = SystemClock.elapsedRealtime() }
    override fun dnsStart(call: Call, domainName: String) { dns = SystemClock.elapsedRealtime() }
    override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<java.net.InetAddress>) {
        dnsMs += SystemClock.elapsedRealtime() - dns
    }
    override fun connectStart(call: Call, inetSocketAddress: java.net.InetSocketAddress, proxy: java.net.Proxy) {
        connect = SystemClock.elapsedRealtime()
    }
    override fun connectionAcquired(call: Call, connection: okhttp3.Connection) {
        if (connect != 0L) connectMs = SystemClock.elapsedRealtime() - connect
    }
    override fun requestHeadersEnd(call: Call, request: okhttp3.Request) { sent = SystemClock.elapsedRealtime() }
    override fun responseHeadersEnd(call: Call, response: Response) {
        val now = SystemClock.elapsedRealtime()
        val path = call.request().url.encodedPath
        val kind = when {
            "/Images/" in path -> "image"
            "/Playback/" in path || "PlaybackInfo" in path -> "source"
            "/Videos/" in path -> "media"
            "/Resume" in path || "/NextUp" in path -> "continue"
            else -> "other"
        }
        if (kind != "image" || now - started > 400) {
            Log.d("TVPerf", "$kind status=${response.code} dnsMs=$dnsMs connectMs=$connectMs headersMs=${now - sent} totalToHeadersMs=${now - started}")
        }
    }
    override fun callFailed(call: Call, ioe: java.io.IOException) {
        if (!call.isCanceled()) Log.d("TVPerf", "request failed afterMs=${SystemClock.elapsedRealtime() - started} cause=${ioe.javaClass.simpleName}")
    }
}

internal class TvFrameMetrics : Window.OnFrameMetricsAvailableListener {
    private val samples = LongArray(120)
    private var n = 0
    override fun onFrameMetricsAvailable(window: Window, frameMetrics: FrameMetrics, dropCountSinceLastInvocation: Int) {
        val ns = frameMetrics.getMetric(FrameMetrics.TOTAL_DURATION)
        if (ns <= 0) return
        samples[n++] = ns / 1_000_000
        if (n == samples.size) {
            samples.sort()
            Log.d("TVPerf", "mainWindow frames=$n p95Ms=${samples[113]} maxMs=${samples.last()}")
            n = 0
        }
    }
}
