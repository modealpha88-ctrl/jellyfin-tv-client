package org.phoenicx.nova.data

import okhttp3.HttpUrl.Companion.toHttpUrl

/** Direct embeds for an authenticated catalog result without a library UUID. */
internal object CatalogEmbeds {
    private val tmdb = Regex("[1-9][0-9]{0,9}")
    private val imdb = Regex("tt[0-9]{7,10}")

    fun sources(kind: String, id: String, season: Int, episode: Int): List<MegaPlayEmbedSource> {
        val numeric = tmdb.matches(id)
        if (!numeric && !imdb.matches(id)) return emptyList()
        val path = when {
            kind == "movie" -> "movie/$id"
            kind == "tv" && season in 1..9999 && episode in 1..99999 -> "tv/$id/$season/$episode"
            else -> return emptyList()
        }
        return buildList {
            add(MegaPlayEmbedSource("bingeapi", "BingeAPI",
                "https://bingeapi.st/embed/$path".toHttpUrl().bingeOptions()))
            add(MegaPlayEmbedSource("videasy", "Videasy",
                "https://player.videasy.ws/embed/$path?autoplay=1&autonext=0".toHttpUrl(), "startAt"))
            add(MegaPlayEmbedSource("viduki", "Viduki", "https://www.viduki.net/1/$path".toHttpUrl()))
            if (numeric) add(MegaPlayEmbedSource("vidora", "Vidora", "https://vidora.ac/$path".toHttpUrl(), "startAt"))
            add(MegaPlayEmbedSource("vidspark", "VidSpark", "https://vidspark.to/$path".toHttpUrl(), "t"))
            add(MegaPlayEmbedSource("vidsrc", "VidSrc", "https://vidsrc.to/embed/$path".toHttpUrl()))
        }
    }
}
