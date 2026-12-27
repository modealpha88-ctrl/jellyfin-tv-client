package org.phoenicx.nova.player

import org.phoenicx.nova.NovaApp
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class TvEngine(val label: String) {
    AUTO("Automatic"), NATIVE("Native first"), EMBED("Embedded first");

    fun next() = entries[(ordinal + 1) % entries.size]

    companion object {
        private fun prefs() = NovaApp.instance.getSharedPreferences("tv_engines", 0)
        fun current(): TvEngine {
            val profile = NovaApp.instance.prefs.activeKey ?: return AUTO
            val value = prefs().getString(profile, null)
            return entries.firstOrNull { it.name == value } ?: AUTO
        }
        fun save(engine: TvEngine) {
            val profile = NovaApp.instance.prefs.activeKey ?: return
            prefs().edit().putString(profile, engine.name).apply()
        }
    }
}

// Never pass iframe pages, blobs, credentials or another origin into Media3.
internal fun eligibleVideo(raw: String, origin: String): Boolean {
    if (raw.length !in 1..4096 || origin.isBlank() || !raw.startsWith("$origin/")) return false
    val url = raw.toHttpUrlOrNull() ?: return false
    return url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
        url.fragment == null && origin == "https://" + url.host &&
        url.encodedPath.substringAfterLast('.').lowercase() in setOf("mp4", "m3u8", "mpd")
}

internal fun tvVideoMode(playing: Boolean, encrypted: Boolean, tracks: Boolean, direct: Boolean): String =
    when {
        !playing || encrypted -> "provider"
        tracks || !direct -> "controls"
        else -> "native"
    }

internal fun manifestMime(url: String): String? {
    val path = url.substringBefore('?').substringBefore('#')
    return when {
        path.endsWith(".mpd", true) -> "application/dash+xml"
        path.endsWith(".m3u8", true) -> "application/x-mpegURL"
        else -> null
    }
}

// Some provider URLs look like media but return an HTML error or login page.
internal fun acceptsMediaResponse(value: String?): Boolean =
    when (value.orEmpty().substringBefore(';').trim().lowercase()) {
        "text/html", "application/xhtml+xml" -> false
        else -> true
    }
