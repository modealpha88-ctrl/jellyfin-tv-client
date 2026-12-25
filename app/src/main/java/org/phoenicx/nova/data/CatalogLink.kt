package org.phoenicx.nova.data

internal fun catalogProvider(id: String) = when {
    Regex("[1-9][0-9]{0,9}").matches(id) -> "tmdb"
    Regex("tt[0-9]{7,10}").matches(id) -> "imdb"
    else -> null
}

internal fun uniqueMovie(id: String, items: List<Item>): Item? {
    val provider = catalogProvider(id) ?: return null
    return items.singleOrNull()?.takeIf {
        it.type == "Movie" && it.id.isNotBlank() &&
            (if (provider == "tmdb") it.tmdbId else it.imdbId) == id
    }
}
