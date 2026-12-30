package org.phoenicx.nova.data

import okhttp3.HttpUrl.Companion.toHttpUrl
import java.math.BigDecimal

internal enum class AnimeRoute(val label: String) {
    KATANA("AniFlow · Katana"), FLOW("AniFlow · Flow"), KITTY("AniFlow · Kitty"),
    YURI("AniFlow · Yuri"), ZURI("AniFlow · Zuri"), BUZZ("AniFlow · Buzz"),
    MEGAPLAY("MegaPlay"), ANIXO("Anixo"), SORA("Anixo · Sora"), ZOZO("Anixo · Zozo");

    val preference get() = when (this) {
        SORA, ZOZO -> name.lowercase()
        else -> "auto"
    }

    companion object {
        fun automatic(language: String) = values().filter {
            it.preference == "auto" && (it != ZURI || language == "sub")
        }
    }
}

// The authenticated, validated launch supplies the external ID namespace and number.
// Never use the Jellyfin catalog series number as a provider ID.
internal fun AnimePlaybackLaunch.forRoute(route: AnimeRoute, resume: BigDecimal?, skipIntro: Boolean = false, skipOutro: Boolean = false): AnimePlaybackLaunch {
    val url = embedUrl.toHttpUrl()
    val parts = url.pathSegments
    val key = parts[1] + "/" + parts[2].toInt() + "/" + episode.stripTrailingZeros().toPlainString()
    val origin: String
    val target: String
    when (route) {
        AnimeRoute.ANIXO, AnimeRoute.SORA, AnimeRoute.ZOZO -> return this
        AnimeRoute.MEGAPLAY -> {
            origin = "https://megaplay.buzz"
            target = "$origin/stream/$key/$language"
        }
        else -> {
            require(route != AnimeRoute.ZURI || language == "sub")
            origin = "https://api.aniflow.cc"
            val audio = if (language == "dub") "english" else "japanese"
            val start = resume?.takeIf { it >= BigDecimal.ONE && it <= MAX_ANIME_POSITION_SECONDS }
                ?.let { "&startAt=${it.toLong()}" }.orEmpty()
            target = "$origin/embed/anime/$key/audio=%22$audio%22?server=${route.name.lowercase()}$start" +
                "&autoskipIntro=${if (skipIntro) 1 else 0}&autoskipOutro=${if (skipOutro) 1 else 0}"
        }
    }
    return AnimePlaybackLaunch(series, episode, language, target, origin, expiresAt, autoNext)
}
