package org.phoenicx.nova.player

import org.phoenicx.nova.NovaApp
import org.phoenicx.nova.data.AnimePlaybackLaunch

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

// Only the public episode page may leave the app. Never pass the launch ticket,
// WebView's current URL, session headers, or arbitrary query strings.
private val publicEpisode = Regex(
    """https://anixo\.buzz/embed/(ani|mal)/[1-9][0-9]*/[0-9]+(?:\.[0-9]+)?"""
)

internal fun browserEpisode(launch: AnimePlaybackLaunch, now: Long): String? {
    if (launch.expiresAt <= now || launch.expectedOrigin != "https://anixo.buzz") return null
    val page = launch.embedUrl.substringBefore('?')
    if (!publicEpisode.matches(page) || launch.language !in setOf("sub", "dub")) return null
    if (page.substringAfterLast('/') != launch.episode.stripTrailingZeros().toPlainString()) return null
    val options = launch.embedUrl.substringAfter('?', "").split('&')
    val safe = setOf("track=sub", "track=dub", "server=1", "server=2",
        "autoSkipIntro=0", "autoSkipIntro=1", "autoSkipOutro=0", "autoSkipOutro=1")
    if ("track=${launch.language}" !in options || options.any { it !in safe } ||
        options.distinctBy { it.substringBefore('=') }.size != options.size) return null
    return page + "?" + options.joinToString("&")
}

internal fun manifestMime(url: String): String? {
    val path = url.substringBefore('?').substringBefore('#')
    return when {
        path.endsWith(".mpd", true) -> "application/dash+xml"
        path.endsWith(".m3u8", true) -> "application/x-mpegURL"
        else -> null
    }
}
