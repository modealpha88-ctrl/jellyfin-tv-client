package org.phoenicx.nova.data

import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal

/** Catalog IDs are not Jellyfin UUIDs. Never pass a catalog ID to the player. */
data class HubAnime(
    val seriesId: Int?, val aniId: Int?, val title: String,
    val poster: String? = null, val backdrop: String? = null, val overview: String? = null,
    val year: String? = null, val score: Double? = null, val status: String? = null,
    val genres: List<String> = emptyList(), val episode: BigDecimal? = null,
    val rank: Int? = null, val sub: Boolean = false, val dub: Boolean = false,
) {
    val key: String get() = seriesId?.let { "series-$it" } ?: aniId?.let { "ani-$it" } ?: "title-$title"
}
data class HubPage(val items: List<HubAnime>, val hasNext: Boolean, val complete: Boolean = true)
data class HubEpisode(val number: BigDecimal, val title: String, val sub: Boolean, val dub: Boolean,
    val thumbnail: String? = null, val airDate: String? = null)
data class HubDetail(val show: HubAnime, val episodes: List<HubEpisode>)
data class HubListEntry(val series: Int, val status: String, val favorite: Boolean, val rating: Int?)
data class HubHistory(val series: Int, val episode: BigDecimal, val watched: Boolean, val started: Boolean,
    val language: String?, val position: BigDecimal?, val updated: String)
data class HubProfile(val entries: List<HubListEntry>, val history: List<HubHistory>, val following: Set<Int>)
internal fun HubProfile.resumeMark(series: Int?): HubHistory? =
    history.filter { it.series == series }.maxByOrNull { it.updated }?.takeIf {
        !it.watched && it.episode.stripTrailingZeros().scale() <= 0 &&
            it.position != null && it.position >= BigDecimal.ONE && it.position <= BigDecimal("86400")
    }

data class HubAiring(val aniId: Int, val title: String, val episode: Int, val airingAt: Long, val poster: String?)
data class HubRemote(val kind: String, val providerId: String, val title: String, val year: String?,
    val poster: String?, val itemId: String?, val source: String)
data class HubFilters(val genre: String = "", val year: String = "", val season: String = "",
    val format: String = "", val status: String = "", val sort: String = "", val score: String = "")

class MegaPlayCatalogApi(private val api: JellyfinApi) {
    private val session = api.server to api.userId
    private fun assertSession() {
        if (session != (api.server to api.userId) || !api.isLoggedIn) throw CancellationException("Account changed")
    }
    private suspend fun request(path: String, method: String = "GET", body: JSONObject? = null): String {
        currentCoroutineContext().ensureActive()
        assertSession()
        val (code, text) = api.raw(method, "/MegaPlayWeb$path", body, once = method != "GET")
        currentCoroutineContext().ensureActive()
        assertSession()
        if (code !in 200..299) throw ApiException(when (code) {
            401 -> "Sign in again to access Anime Hub"
            403 -> "This account is not permitted to access this section"
            404 -> "This catalog feature or item is unavailable"
            409 -> "The profile changed; refresh and retry"
            429 -> "Catalog is temporarily rate limited; try again later"
            502, 503 -> "Catalog service is temporarily unavailable"
            else -> "Catalog request failed ($code)"
        }, code)
        return text
    }
    private suspend fun obj(path: String) = JSONObject(request(path))
    private fun q(s: String) = Uri.encode(s)
    private fun JSONObject.str(k: String): String? = optStringOrNull(k)?.takeIf { it != "null" && it.isNotBlank() }
    private fun JSONObject.positive(k: String): Int? = optInt(k).takeIf { it > 0 }
    private fun JSONObject.dec(k: String): BigDecimal? = str(k)?.toBigDecimalOrNull()
    private fun JSONObject.score(k: String): Double? = optDouble(k).takeIf { it.isFinite() }
    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
    private fun art(s: String?): String? = s?.takeIf { it.startsWith("https://", true) }
    private fun show(o: JSONObject): HubAnime = HubAnime(
        seriesId = o.positive("Id"), aniId = o.positive("ani_id"), title = o.str("Title") ?: "Untitled",
        poster = art(o.str("Poster")), backdrop = art(o.str("background_image")),
        overview = o.str("Description"), year = o.str("Year"), score = o.score("Score"),
        status = o.str("Status"), genres = o.optJSONArray("Genres").toStringList(),
        sub = o.optInt("is_sub") > 0, dub = o.optInt("is_dub") > 0)
    private fun ranked(o: JSONObject): HubAnime? {
        val title = o.optJSONObject("Title") ?: return null
        val match = o.optJSONObject("Match")?.let(::show)
        val discovered = HubAnime(null, title.positive("Id"), title.str("English") ?: title.str("Title") ?: "Untitled",
            art(title.str("Poster")), art(title.str("Backdrop")), title.str("Description"),
            title.str("Year"), title.score("Score")?.div(10.0), title.str("Status"), title.optJSONArray("Genres").toStringList())
        return (match ?: discovered).copy(
            aniId = match?.aniId ?: discovered.aniId, poster = match?.poster ?: discovered.poster,
            backdrop = match?.backdrop ?: discovered.backdrop, overview = match?.overview ?: discovered.overview,
            episode = o.dec("Episode"), rank = o.positive("Rank"),
            sub = if (o.has("Sub")) o.optBoolean("Sub") else match?.sub ?: false,
            dub = if (o.has("Dub")) o.optBoolean("Dub") else match?.dub ?: false)
    }
    suspend fun discovery(collection: String, page: Int = 1, episodes: Boolean = false): HubPage {
        val route = if (episodes) "/Discovery/Episodes" else "/Discovery"
        val o = obj("$route?collection=${q(collection)}&page=$page")
        return HubPage(o.optJSONObject("Ranking")?.optJSONArray("Items").objects().mapNotNull(::ranked),
            o.optBoolean("HasNext"))
    }
    suspend fun search(term: String, page: Int = 1, filters: HubFilters = HubFilters()): HubPage {
        val args = listOf("q" to term, "genre" to filters.genre, "year" to filters.year, "sort" to filters.sort,
            "season" to filters.season, "format" to filters.format, "status" to filters.status, "score" to filters.score)
            .filter { it.second.isNotBlank() }.joinToString("") { "&${it.first}=${q(it.second)}" }
        val o = obj("/Search?page=$page$args")
        return HubPage(o.optJSONArray("Shows").objects().map(::show), o.optBoolean("HasNext"), o.optBoolean("Complete", true))
    }
    suspend fun recent(page: Int = 1): HubPage {
        val o = obj("/Recent?page=$page")
        return HubPage(o.optJSONArray("Shows").objects().map(::show), o.optBoolean("HasNext"))
    }
    suspend fun genres(): List<String> = JSONArray(request("/Genres")).toStringList()
    suspend fun detail(id: Int): HubDetail {
        val o = obj("/Series/$id")
        val anime = show(o.getJSONObject("Show"))
        val episodes = o.optJSONArray("Episodes").objects().mapNotNull { ep ->
            ep.dec("Number")?.let { HubEpisode(it, ep.str("Title") ?: "Episode $it",
                ep.str("Sub") != null, ep.str("Dub") != null,
                art(ep.str("Thumbnail") ?: ep.str("Image") ?: ep.str("Still")),
                (ep.str("AirDate") ?: ep.str("Aired") ?: ep.str("ReleaseDate"))?.take(10)) }
        }
        return HubDetail(anime, episodes)
    }
    suspend fun match(anime: HubAnime): HubAnime {
        if (anime.seriesId != null) return anime
        return show(obj("/Match?title=${q(anime.title.take(250))}" +
            (anime.aniId?.let { "&aniId=$it" } ?: "") + (anime.year?.toIntOrNull()?.let { "&year=$it" } ?: "")))
    }
    suspend fun cards(ids: List<Int>): List<HubAnime> {
        val out = mutableListOf<HubAnime>()
        for (batch in ids.filter { it > 0 }.distinct().chunked(48)) {
            out += JSONArray(request("/Cards?" + batch.joinToString("&") { "ids=$it" })).objects().map(::show)
        }
        return out
    }
    suspend fun schedule(): List<HubAiring> = obj("/Schedule").optJSONArray("Entries").objects().mapNotNull {
        val id = it.positive("Id") ?: return@mapNotNull null
        HubAiring(id, it.str("Title") ?: "Untitled", it.optInt("Episode"), it.optLong("AiringAt"), art(it.str("Poster")))
    }.filter { it.airingAt > 0 }.sortedBy { it.airingAt }
    suspend fun profile(): HubProfile {
        val o = obj("/Profile")
        val entries = o.optJSONArray("Entries").objects().mapNotNull { e ->
            e.positive("Series")?.let { HubListEntry(it, e.optString("Status"), e.optBoolean("Favorite"), e.positive("Rating")) }
        }
        val history = o.optJSONArray("History").objects().mapNotNull { e ->
            val id = e.positive("Series") ?: return@mapNotNull null
            val episode = e.dec("Episode") ?: return@mapNotNull null
            HubHistory(id, episode, e.optBoolean("Watched"), e.optBoolean("Started"), e.str("Language"), e.dec("PositionSeconds"), e.optString("Updated"))
        }
        val f = o.optJSONArray("Following")
        val follows = if (f == null) emptySet() else (0 until f.length()).map { f.optInt(it) }.filter { it > 0 }.toSet()
        return HubProfile(entries, history, follows)
    }
    suspend fun saveList(entry: HubListEntry) {
        request("/Profile/List/${entry.series}", "PUT", JSONObject().put("Series", entry.series)
            .put("Status", entry.status).put("Favorite", entry.favorite).put("Rating", entry.rating ?: JSONObject.NULL))
    }
    suspend fun streamingSearch(term: String): List<HubRemote> =
        obj("/Playback/VidSrcSearch?q=${q(term)}").optJSONArray("Titles").objects().mapNotNull {
            val id = it.positive("Id") ?: return@mapNotNull null
            val kind = it.str("Kind")?.takeIf { k -> k == "movie" || k == "tv" } ?: return@mapNotNull null
            HubRemote(kind, id.toString(), it.str("Title") ?: "Untitled", it.str("Year"),
                art(it.str("Poster")), it.str("ItemId"), "Streaming")
        }.distinctBy { "${it.kind}:${it.providerId}" }
    suspend fun vidsparkSearch(term: String): List<HubRemote> =
        JSONArray(request("/VidSpark/Movies?q=${q(term)}")).objects().mapNotNull {
            val id = it.str("Tmdb") ?: it.str("Imdb") ?: return@mapNotNull null
            HubRemote("movie", id, it.str("Title") ?: "Untitled", it.str("Year"), null, it.str("ItemId"), "VidSpark")
        }.distinctBy { it.providerId }
}
