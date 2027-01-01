package org.phoenicx.nova.data

import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

// Invoked inside Dispatchers.IO. Keep ownership through body consumption so
// cancellation also interrupts a blocked read, including plugin searches.
internal suspend fun <T> okhttp3.Call.readResponse(read: (okhttp3.Response) -> T): T =
    kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        if (continuation.isActive) continuation.resumeWith(runCatching { execute().use(read) })
    }

class ApiException(message: String, val code: Int = 0) : IOException(message)

data class Library(val id: String, val name: String, val collectionType: String?, val primaryTag: String?)

data class PlaybackSource(
    val url: String,
    val mediaSourceId: String,
    val playSessionId: String?,
    val isTranscoding: Boolean,
    val externalSubs: List<ExternalSub>,
    /** Jellyfin indexes of audio tracks inside the file, in file order */
    val embeddedAudio: List<Int> = emptyList(),
    /** Jellyfin indexes of subtitle tracks inside the file, in file order */
    val embeddedSubs: List<Int> = emptyList(),
    /** All streams of the chosen version, with language/codec info */
    val streams: List<MediaStreamInfo> = emptyList(),
    val defaultAudioIndex: Int? = null,
    val defaultSubtitleIndex: Int? = null,
    val isMegaPlayExternal: Boolean = false,
)

data class ExternalSub(val url: String, val language: String?, val title: String, val mime: String, val index: Int = -1)

class JellyfinApi(private val prefs: Prefs, tvDiagnostics: Boolean = false) {

    val http: OkHttpClient = OkHttpClient.Builder()
        .apply { if (tvDiagnostics) eventListenerFactory { org.phoenicx.nova.TvNetworkMetrics() } }
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val json = "application/json".toMediaType()

    val server: String get() = prefs.server.trimEnd('/')
    val userId: String get() = prefs.userId ?: ""
    val token: String get() = prefs.token ?: ""
    val isLoggedIn: Boolean get() = !prefs.token.isNullOrEmpty() && !prefs.userId.isNullOrEmpty()

    fun authHeader(tok: String? = prefs.token): String {
        val base = "MediaBrowser Client=\"Silvrflix\", Device=\"$deviceName\", DeviceId=\"${prefs.deviceId}\", Version=\"$clientVersion\""
        return if (tok.isNullOrEmpty()) base else "$base, Token=\"$tok\""
    }

    private val reads = SharedReads<Triple<String, String?, Long?>, String>()

    private suspend fun call(
        method: String,
        path: String,
        body: JSONObject? = null,
        baseOverride: String? = null,
        tokenOverride: String? = prefs.token,
        timeoutSeconds: Long? = null,
        fresh: Boolean = false,
        numericBody: Double? = null,
    ): String = withContext(Dispatchers.IO) {
        val url = (baseOverride ?: server) + path
        val rb = when {
            numericBody != null -> numericBody.toString().toRequestBody(json)
            body != null -> body.toString().toRequestBody(json)
            method == "POST" || method == "DELETE" -> "".toRequestBody(json)
            else -> null
        }
        val req = Request.Builder()
            .url(url)
            .header("Authorization", authHeader(tokenOverride))
            .header("X-Emby-Authorization", authHeader(tokenOverride))
            .header("Accept", "application/json")
            .method(method, if (method == "GET") null else rb)
            .build()
        suspend fun executeRead(): String {
            val request = http.newCall(req)
            timeoutSeconds?.let { request.timeout().timeout(it, TimeUnit.SECONDS) }
            return request.readResponse { resp ->
                val text = resp.body?.string() ?: ""
                if (!resp.isSuccessful) {
                    val msg = when (resp.code) {
                        401 -> "Wrong username or password"
                        404 -> "Not found"
                        502, 503, 504 -> "The server is temporarily unavailable (${resp.code}). Please try again later."
                        else -> "Server error ${resp.code}"
                    }
                    throw ApiException(msg, resp.code)
                }
                text
            }
        }
        if (!fresh && method == "GET" && (path.startsWith("/Users/") || path.startsWith("/Shows/NextUp"))) {
            reads.get(Triple(url, tokenOverride, timeoutSeconds)) { executeRead() }
        } else executeRead()
    }

    /** Raw call for plugin APIs: returns the HTTP status and body instead of throwing on errors */
    suspend fun raw(method: String, path: String, body: JSONObject? = null, once: Boolean = false): Pair<Int, String> = withContext(Dispatchers.IO) {
        val rb = when {
            body != null -> body.toString().toRequestBody(json)
            method == "POST" || method == "DELETE" -> "".toRequestBody(json)
            else -> null
        }
        val req = Request.Builder()
            .url(server + path)
            .header("Authorization", authHeader())
            .header("X-Emby-Authorization", authHeader())
            .header("Accept", "application/json")
            .method(method, if (method == "GET") null else rb)
            .build()
        (if (once) onceHttp else slowHttp).newCall(req).readResponse { resp -> resp.code to (resp.body?.string() ?: "") }
    }

    /**
     * For calls that must reach the server exactly once (Torvia "Add"): long waits allowed,
     * and OkHttp never sends the request a second time by itself.
     */
    private val onceHttp by lazy {
        http.newBuilder()
            .retryOnConnectionFailure(false)
            .readTimeout(90, java.util.concurrent.TimeUnit.SECONDS)
            .writeTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    /** Plugin calls can take up to ~25 s (adding waits for TorBox) */
    private val slowHttp by lazy {
        http.newBuilder().readTimeout(60, java.util.concurrent.TimeUnit.SECONDS).callTimeout(75, java.util.concurrent.TimeUnit.SECONDS).build()
    }

    private suspend fun getObj(path: String) = JSONObject(call("GET", path))
    private suspend fun getItems(path: String, fresh: Boolean = false): List<Item> {
        val txt = call("GET", path, fresh = fresh).trim()
        return if (txt.startsWith("[")) JSONArray(txt).items()
        else JSONObject(txt).optJSONArray("Items").items()
    }

    private fun JSONArray?.items(): List<Item> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it)?.let(Item::parse) }

    private fun enc(s: String) = Uri.encode(s)

    // ---------- Auth ----------

    fun normalizeServer(input: String): String {
        var s = input.trim().trimEnd('/')
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "https://$s"
        return s
    }

    suspend fun ping(base: String): String {
        val o = JSONObject(call("GET", "/System/Info/Public", baseOverride = base, tokenOverride = null))
        return o.optString("ServerName", "Jellyfin")
    }

    suspend fun webServerId(): String? =
        JSONObject(call("GET", "/System/Info/Public", tokenOverride = null)).optStringOrNull("Id")

    suspend fun login(base: String, user: String, pass: String) {
        val body = JSONObject().put("Username", user).put("Pw", pass)
        val o = JSONObject(call("POST", "/Users/AuthenticateByName", body, base, null))
        saveAuth(base, o)
    }

    private fun saveAuth(base: String, o: JSONObject) {
        prefs.server = base
        prefs.token = o.optString("AccessToken")
        val u = o.optJSONObject("User")
        prefs.userId = u?.optString("Id")
        prefs.userName = u?.optString("Name")
        prefs.userImageTag = u?.optString("PrimaryImageTag")?.takeIf { it.isNotBlank() && it != "null" }
        prefs.saveCurrentAsProfile()
    }

    /** A person's profile picture (null when they have none) */
    fun userImage(p: Profile, w: Int = 300): String? =
        p.imageTag?.let { "${p.server.trimEnd('/')}/Users/${p.userId}/Images/Primary?maxWidth=$w&quality=90&tag=$it" }

    /** Returns (secret, code) */
    suspend fun quickConnectInitiate(base: String): Pair<String, String> {
        val o = JSONObject(call("POST", "/QuickConnect/Initiate", null, base, null))
        return o.optString("Secret") to o.optString("Code")
    }

    suspend fun quickConnectCheck(base: String, secret: String): Boolean {
        val o = JSONObject(call("GET", "/QuickConnect/Connect?Secret=${enc(secret)}", null, base, null))
        return o.optBoolean("Authenticated")
    }

    suspend fun quickConnectFinish(base: String, secret: String) {
        val o = JSONObject(call("POST", "/Users/AuthenticateWithQuickConnect", JSONObject().put("Secret", secret), base, null))
        saveAuth(base, o)
    }

    /** Ends this device's session on the server, so the saved sign-in token stops working. */
    suspend fun logout(tok: String?) {
        if (tok.isNullOrEmpty()) return
        runCatching { call("POST", "/Sessions/Logout", tokenOverride = tok) }
    }

    // ---------- Images ----------

    fun image(itemId: String?, type: String, tag: String?, maxWidth: Int): String? {
        if (itemId == null) return null
        val t = if (tag != null) "&tag=$tag" else ""
        return "$server/Items/$itemId/Images/$type?maxWidth=$maxWidth&quality=90$t"
    }

    fun poster(item: Item, w: Int = 400): String? = when {
        item.primaryTag != null && !item.isEpisode -> image(item.id, "Primary", item.primaryTag, w)
        item.isEpisode && item.seriesPrimaryTag != null -> image(item.seriesId, "Primary", item.seriesPrimaryTag, w)
        item.primaryTag != null -> image(item.id, "Primary", item.primaryTag, w)
        else -> null
    }

    fun backdrop(item: Item, w: Int = 1920): String? = when {
        item.backdropTag != null -> image(item.backdropItemId ?: item.id, "Backdrop", item.backdropTag, w)
        else -> null
    }

    /** Landscape still: episode screenshot, else thumb, else backdrop */
    fun landscape(item: Item, w: Int = 640): String? = when {
        item.isEpisode && item.primaryTag != null -> image(item.id, "Primary", item.primaryTag, w)
        item.thumbTag != null -> image(item.thumbItemId ?: item.id, "Thumb", item.thumbTag, w)
        item.backdropTag != null -> backdrop(item, w)
        else -> poster(item, w)
    }

    fun logo(item: Item, w: Int = 800): String? = when {
        item.logoTag != null -> image(item.logoItemId ?: item.id, "Logo", item.logoTag, w)
        // Some lists leave out the series logo for episodes: ask for it anyway (falls back to text if there is none)
        item.isEpisode && item.seriesId != null -> image(item.seriesId, "Logo", null, w)
        else -> null
    }

    /** Try the photo even when the server didn't send a tag — many people still have one. */
    fun personImage(p: Person, w: Int = 240): String? = image(p.id, "Primary", p.imageTag, w)

    suspend fun person(id: String): Item = Item.parse(getObj("/Users/$userId/Items/$id?Fields=Overview,ProductionLocations"))

    /**
     * Person details with biography. Tries the item endpoint, then the /Persons endpoint, and once more
     * after a short wait (the server may fetch the biography on demand the first time).
     */
    suspend fun personWithBio(id: String, name: String): Item? {
        suspend fun byName(): Item? = runCatching {
            Item.parse(getObj("/Persons/${enc(name)}?userId=$userId&Fields=Overview,ProductionLocations"))
        }.getOrNull()
        var best: Item? = runCatching { person(id) }.getOrNull()
        if (best?.overview.isNullOrBlank()) byName()?.let { if (best == null || it.overview.isNotBlank()) best = it }
        if (best?.overview.isNullOrBlank()) {
            kotlinx.coroutines.delay(1500)
            val again = runCatching { person(id) }.getOrNull() ?: byName()
            if (again != null && (best == null || again.overview.isNotBlank())) best = again
        }
        return best
    }

    /** Movies and shows a person appears in */
    suspend fun filmography(personId: String): List<Item> = getItems(
        "/Users/$userId/Items?PersonIds=$personId&Recursive=true&IncludeItemTypes=Movie,Series" +
            "&SortBy=ProductionYear,PremiereDate,SortName&SortOrder=Descending&Fields=$fields$imgParams"
    )

    fun userImage(): String = "$server/Users/$userId/Images/Primary?maxWidth=120&quality=90"

    // ---------- Browse ----------

    private val fields = "Overview,Genres,PrimaryImageAspectRatio,ProductionYear,CommunityRating,OfficialRating,ChildCount,MediaStreams"
    private val imgParams = "&EnableImageTypes=Primary,Backdrop,Logo,Thumb&ImageTypeLimit=1"

    suspend fun libraries(): List<Library> {
        val o = getObj("/Users/$userId/Views")
        val arr = o.optJSONArray("Items") ?: return emptyList()
        return (0 until arr.length()).mapNotNull {
            val x = arr.optJSONObject(it) ?: return@mapNotNull null
            Library(x.optString("Id"), x.optString("Name"), x.optStringOrNull("CollectionType"),
                x.optJSONObject("ImageTags")?.optStringOrNull("Primary"))
        }
    }

    suspend fun featured(limit: Int = 10): List<Item> = getItems(
        "/Users/$userId/Items?IncludeItemTypes=Movie,Series&Recursive=true&SortBy=Random&Limit=$limit" +
            "&ImageTypes=Backdrop&HasOverview=true&Fields=$fields$imgParams&IsPlayed=false"
    ).ifEmpty {
        getItems("/Users/$userId/Items?IncludeItemTypes=Movie,Series&Recursive=true&SortBy=Random&Limit=$limit" +
            "&ImageTypes=Backdrop&Fields=$fields$imgParams")
    }

    // Resolve only unambiguous accessible records. Never guess by title or year.
    internal suspend fun catalogMovie(id: String): Item? {
        val provider = catalogProvider(id) ?: return null
        val list = getItems("/Users/$userId/Items?Recursive=true&IncludeItemTypes=Movie" +
            "&AnyProviderIdEquals=${enc("$provider.$id")}&Fields=ProviderIds&Limit=2&EnableTotalRecordCount=false")
        return uniqueMovie(id, list)
    }

    // A stop can commit while a previous home request is still in flight.
    suspend fun resume(afterStop: Boolean = false): List<Item> = getItems(
        "/Users/$userId/Items/Resume?Limit=20&MediaTypes=Video&EnableTotalRecordCount=false&Fields=$fields$imgParams",
        fresh = afterStop,
    )

    suspend fun nextUp(): List<Item> = getItems(
        "/Shows/NextUp?UserId=$userId&Limit=20&Fields=$fields$imgParams&EnableResumable=false"
    )

    suspend fun nextUpForSeries(seriesId: String): Item? = getItems(
        "/Shows/NextUp?UserId=$userId&SeriesId=$seriesId&Limit=1&Fields=$fields$imgParams&EnableResumable=true"
    ).firstOrNull()

    suspend fun latest(parentId: String): List<Item> = getItems(
        "/Users/$userId/Items/Latest?ParentId=$parentId&Limit=24&Fields=$fields$imgParams"
    )

    /** What was added to the server most recently (movies, shows and episodes), newest first */
    suspend fun newestAdded(limit: Int = 40): List<Item> = getItems(
        "/Users/$userId/Items?SortBy=DateCreated&SortOrder=Descending&IncludeItemTypes=Movie,Series,Episode" +
            "&Recursive=true&IsMissing=false&Limit=$limit&Fields=$fields$imgParams"
    )


    // Home catalogs use the signed-in user's Jellyfin permissions and real item IDs.
    private suspend fun homeItems(types: String, sort: String, limit: Int, extra: String = ""): List<Item> =
        getItems("/Users/$userId/Items?IncludeItemTypes=$types&Recursive=true&SortBy=$sort&SortOrder=Descending&EnableTotalRecordCount=false&Limit=$limit&Fields=$fields$imgParams$extra")
            .filter { it.id.isNotBlank() }.distinctBy { it.id }

    suspend fun homeCatalog(key: String): List<Item> {
        val response = getObj("/HomeCatalog/" + enc(key))
        val groups = response.optJSONArray("Groups")
        return response.optJSONArray("Items").items().mapIndexed { i, item ->
            if (key == "genres" || key == "franchises") {
                val group = groups?.optString(i).orEmpty()
                item.copy(name = group.drop(2), collectionType = group)
            } else item
        }
    }

    suspend fun homeWatchlist() = homeItems("Movie,Series", "DateCreated", 60, "&Filters=Likes")

    suspend fun homeRecentMovies(): List<Item> = homeItems("Movie", "DateCreated", 24)

    suspend fun homeRecentShows(): List<Item> =
        getItems("/Users/$userId/Items/Latest?IncludeItemTypes=Episode&GroupItems=true&Limit=24&Fields=$fields$imgParams")
            .filter { it.id.isNotBlank() }.distinctBy { it.id }
            .ifEmpty { homeItems("Series", "DateCreated", 24) }

    suspend fun homeTopRated(type: String): List<Item> =
        homeItems(type, "CommunityRating", 30, "&MinCommunityRating=0.1")
            .filter { (it.communityRating ?: 0.0) > 0.0 }
            .sortedByDescending { it.communityRating }.take(10)

    private fun homeDate(offset: Int): String {
        val utc = java.util.TimeZone.getTimeZone("UTC")
        val calendar = java.util.Calendar.getInstance(utc).apply { add(java.util.Calendar.DAY_OF_YEAR, offset) }
        return java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply { timeZone = utc }.format(calendar.time)
    }

    suspend fun homeNewReleases(type: String): List<Item> =
        homeItems(type, "PremiereDate", 24,
            "&MinPremiereDate=${homeDate(-30)}T00:00:00Z&MaxPremiereDate=${homeDate(0)}T23:59:59Z")

    suspend fun homeWatchAgain(): List<Item> =
        homeItems("Movie,Episode", "DatePlayed", 24, "&IsPlayed=true").filter { it.played }

    suspend fun homeTopPicks(): List<Item> {
        val seeds = homeItems("Movie,Episode,Series", "DatePlayed", 12, "&IsPlayed=true")
            .map { if (it.isEpisode) it.seriesId ?: it.id else it.id }.distinct().take(4)
        val results = mutableListOf<Item>()
        for (pair in seeds.chunked(2)) {
            results += coroutineScope {
                pair.map { seed -> async {
                    optionalDiscovery { similar(seed).filter { !it.played && it.type in setOf("Movie", "Series") } }
                } }.flatMap { it.await() }
            }
            if (results.distinctBy { it.id }.size >= 24) break
        }
        return results.distinctBy { it.id }.take(24)
    }

    // Named server collections/playlists are authoritative for curated charts and seasonal rows.
    suspend fun homeNamedCollection(name: String): List<Item> {
        val containers = getItems("/Users/$userId/Items?Recursive=true&IncludeItemTypes=BoxSet,Playlist&SearchTerm=${enc(name)}&Limit=50&Fields=$fields")
        val container = containers.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: return emptyList()
        val items = if (container.type == "Playlist") {
            getItems("/Playlists/${container.id}/Items?UserId=$userId&Limit=250&Fields=$fields$imgParams")
        } else {
            getItems("/Users/$userId/Items?ParentId=${container.id}&Limit=250&Fields=$fields$imgParams")
        }
        return items.filter { it.type in setOf("Movie", "Series", "Episode") }.distinctBy { it.id }
    }


    // Same public chart source as KefinTweaks MoviesCache. Never send Jellyfin
    // credentials or user history to the chart host; matching is done on the server.
    private var homeImdbIds: List<String> = emptyList()
    private var homeImdbFetchedAt = 0L

    private suspend fun imdbChartIds(): List<String> = withContext(Dispatchers.IO) {
        if (homeImdbIds.isNotEmpty() && System.currentTimeMillis() - homeImdbFetchedAt < 24 * 60 * 60 * 1000L) {
            return@withContext homeImdbIds
        }
        try {
            val request = Request.Builder()
                .url("https://raw.githubusercontent.com/theapache64/top250/master/top250_min.json")
                .header("Accept", "application/json").build()
            val call = http.newCall(request)
            call.timeout().timeout(8, TimeUnit.SECONDS)
            val ids = call.readResponse { response ->
                if (!response.isSuccessful) throw IOException("Chart unavailable")
                val data = JSONArray(response.body?.string() ?: "[]")
                val pattern = Regex("/title/(tt[0-9]+)")
                (0 until minOf(data.length(), 250)).mapNotNull { index ->
                    pattern.find(data.optJSONObject(index)?.optString("imdb_url").orEmpty())?.groupValues?.get(1)
                }.distinct()
            }
            if (ids.isNotEmpty()) {
                homeImdbIds = ids
                homeImdbFetchedAt = System.currentTimeMillis()
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { /* Use the last successful public chart if available. */ }
        homeImdbIds
    }

    suspend fun homeImdbTop250(): List<Item> = kotlinx.coroutines.coroutineScope {
        val curated = homeNamedCollection("IMDb Top 250")
        if (curated.isNotEmpty()) return@coroutineScope curated.take(24)
        val ids = imdbChartIds()
        if (ids.isEmpty()) return@coroutineScope emptyList()
        val results = mutableMapOf<String, Item>()
        // Later chart positions cannot displace the first 24 distinct matches.
        for (chunk in ids.chunked(40)) {
            try {
                val query = chunk.joinToString(",") { "imdb.$it" }
                val data = getObj("/Users/$userId/Items?Recursive=true&IncludeItemTypes=Movie&AnyProviderIdEquals=${enc(query)}&Fields=$fields,ProviderIds$imgParams&Limit=100")
                val items = data.optJSONArray("Items") ?: JSONArray()
                results.putAll((0 until items.length()).mapNotNull { index ->
                    val obj = items.optJSONObject(index) ?: return@mapNotNull null
                    val id = obj.optJSONObject("ProviderIds")?.optString("Imdb").orEmpty()
                    if (id in chunk) id to Item.parse(obj) else null
                })
                if (results.values.distinctBy { it.id }.size >= 24) break
            } catch (e: CancellationException) { throw e }
            catch (e: IOException) { if (results.isEmpty()) throw e else break }
        }
        ids.mapNotNull { results[it] }.distinctBy { it.id }.take(24)
    }

    suspend fun homeChristmas(): List<Item> =
        homeNamedCollection("Christmas Movies").ifEmpty {
            homeItems("Movie", "PremiereDate", 24, "&Tags=christmas")
        }

    suspend fun homeLiveChannels(): List<Item> =
        getItems("/LiveTv/Channels?UserId=$userId&Limit=40&Fields=$fields$imgParams")
            .filter { it.id.isNotBlank() }.distinctBy { it.id }

    suspend fun favorites(types: String = "Movie,Series", limit: Int = 40): List<Item> = getItems(
        "/Users/$userId/Items?Filters=IsFavorite&IncludeItemTypes=$types&Recursive=true&SortBy=SortName&Limit=$limit&Fields=$fields$imgParams"
    )

    suspend fun item(id: String): Item = Item.parse(
        getObj("/Users/$userId/Items/$id?Fields=$fields,People,Taglines,Studios,MediaSources")
    )

    /** Trailers, behind the scenes, deleted scenes… stored with the movie or show (not theme songs) */
    suspend fun extras(id: String): List<Item> {
        suspend fun get(kind: String): List<Item> =
            runCatching { getItems("/Items/$id/$kind?UserId=$userId&Fields=$fields") }.getOrNull()
                ?: runCatching { getItems("/Users/$userId/Items/$id/$kind?Fields=$fields") }.getOrDefault(emptyList())
        val trailers = get("LocalTrailers").map { if (it.extraType == null) it.copy(extraType = "Trailer") else it }
        val features = get("SpecialFeatures").filter { it.extraType !in setOf("ThemeSong", "ThemeVideo") }
        return (trailers + features).distinctBy { it.id }
    }

    suspend fun seasons(seriesId: String): List<Item> = getItems(
        "/Shows/$seriesId/Seasons?UserId=$userId&Fields=$fields$imgParams"
    )

    suspend fun episodes(seriesId: String, seasonId: String? = null): List<Item> = getItems(
        "/Shows/$seriesId/Episodes?UserId=$userId&Fields=$fields$imgParams" + (seasonId?.let { "&SeasonId=$it" } ?: "")
    )

    /** Items inside a collection (BoxSet) or folder */
    suspend fun children(parentId: String): List<Item> = getItems(
        "/Users/$userId/Items?ParentId=$parentId&SortBy=ProductionYear,PremiereDate,SortName&SortOrder=Ascending&Fields=$fields$imgParams"
    )

    suspend fun similar(id: String): List<Item> = getItems(
        "/Items/$id/Similar?UserId=$userId&Limit=16&Fields=$fields$imgParams"
    )

    suspend fun libraryItems(lib: Library, sortBy: String, sortOrder: String, start: Int, limit: Int): Pair<List<Item>, Int> {
        val types = when (lib.collectionType) {
            "movies" -> "&IncludeItemTypes=Movie"
            "tvshows" -> "&IncludeItemTypes=Series"
            "boxsets" -> "&IncludeItemTypes=BoxSet"
            else -> ""
        }
        val o = getObj("/Users/$userId/Items?ParentId=${lib.id}&Recursive=true$types&SortBy=$sortBy&SortOrder=$sortOrder" +
            "&StartIndex=$start&Limit=$limit&Fields=$fields$imgParams")
        val arr = o.optJSONArray("Items")
        val list = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(Item::parse) }
        return list to o.optInt("TotalRecordCount", list.size)
    }

    suspend fun search(term: String): List<Item> = getItems(
        "/Users/$userId/Items?SearchTerm=${enc(term)}&Recursive=true&IncludeItemTypes=Movie,Series,Episode&Limit=60&Fields=$fields$imgParams"
    )


    // Native discovery uses registered Jellyfin items. Plugin-only entries require
    // the corresponding server plugin API contract and are not fabricated here.
    data class DiscoverySection(val key: String, val title: String, val items: List<Item>)

    private suspend fun optionalDiscovery(block: suspend () -> List<Item>): List<Item> = try {
        block().filter { it.id.isNotBlank() }.distinctBy { it.id }
    } catch (e: CancellationException) { throw e }
    catch (_: Exception) { emptyList() }

    private fun discoveryKey(item: Item): String =
        item.imdbId?.takeIf { item.type != "Episode" }?.let { "${item.type}:imdb:$it" }
            ?: item.tmdbId?.takeIf { item.type != "Episode" }?.let { "${item.type}:tmdb:$it" }
            ?: item.id

    private fun animeLibrary(lib: Library): Boolean =
        listOf("anime", "one pace", "onepace").any { lib.name.contains(it, ignoreCase = true) }

    private fun streamingLibrary(lib: Library): Boolean =
        listOf("vidspark", "vidsrc", "megaplay", "streaming", "synthetiq", "stremio", "buzzplay")
            .any { lib.name.contains(it, ignoreCase = true) }

    private suspend fun discoveryItems(types: String, sort: String, limit: Int, extra: String = "", ascending: Boolean = false): List<Item> =
        getItems("/Users/$userId/Items?Recursive=true&IncludeItemTypes=$types&SortBy=$sort&SortOrder=${if (ascending) "Ascending" else "Descending"}&Limit=$limit&EnableTotalRecordCount=false&Fields=$fields,ProviderIds$imgParams$extra")

    suspend fun discoverySearch(term: String, mode: String = "All"): List<DiscoverySection> = coroutineScope {
        val query = "&SearchTerm=${enc(term)}"
        val main = async { if (mode == "Streaming") emptyList() else discoveryItems("Movie,Series,Episode", "SortName", 120, query, true) }
        val libraries = try { if (mode == "Movies/TV") emptyList() else libraries() } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
        val remote = libraries.filter(::streamingLibrary).map { lib ->
            async {
                DiscoverySection("source-${lib.id}", lib.name,
                    optionalDiscovery { discoveryItems("Movie,Series", "SortName", 60, "$query&ParentId=${enc(lib.id)}", true) }
                        .distinctBy(::discoveryKey))
            }
        }
        val all = main.await().filter { it.id.isNotBlank() }.distinctBy(::discoveryKey)
        val localSections = listOf("Movie" to "Movies", "Series" to "TV Shows", "Episode" to "Episodes")
            .map { (type, title) -> DiscoverySection(type, title, all.filter { it.type == type }) }
        (localSections + remote.map { it.await() }).filter { it.items.isNotEmpty() }
    }

    suspend fun animeCatalog(mode: String, term: String = ""): List<Item> = coroutineScope {
        val libraries = libraries().filter(::animeLibrary)
        val types = if (mode in setOf("resume", "history", "schedule")) "Movie,Series,Episode" else "Movie,Series"
        val sort = when (mode) {
            "popular" -> "CommunityRating"
            "history", "resume" -> "DatePlayed"
            "schedule" -> "PremiereDate"
            "explore", "search", "list" -> "SortName"
            else -> "DateCreated"
        }
        val filters = when (mode) {
            "history" -> "&IsPlayed=true"
            "resume" -> "&IsResumable=true"
            "list" -> "&IsFavorite=true"
            "schedule" -> "&MinPremiereDate=${homeDate(0)}T00:00:00Z"
            "search" -> "&SearchTerm=${enc(term)}"
            else -> ""
        }
        val ascending = mode in setOf("schedule", "explore", "search", "list")
        val targets = libraries.map { "&ParentId=${enc(it.id)}" } + listOf("&Tags=anime", "&Genres=Anime")
        val all = targets.map { target ->
            async { optionalDiscovery { discoveryItems(types, sort, 48, filters + target, ascending) } }
        }.flatMap { it.await() }.distinctBy(::discoveryKey)
        val filtered = when (mode) {
            "resume" -> all.filter { !it.played && it.playbackPositionTicks > 0 }
            "history" -> all.filter { it.played }
            "list" -> all.filter { it.isFavorite }
            "schedule" -> all.filter { (it.premiereDate ?: "").take(10) >= homeDate(0) }.sortedBy { it.premiereDate }
            "popular" -> all.filter { (it.communityRating ?: 0.0) > 0.0 }.sortedByDescending { it.communityRating }
            else -> all
        }
        filtered.take(120)
    }

    suspend fun setFavorite(id: String, fav: Boolean) {
        call(if (fav) "POST" else "DELETE", "/Users/$userId/FavoriteItems/$id")
    }

    suspend fun setPlayed(id: String, played: Boolean) {
        call(if (played) "POST" else "DELETE", "/Users/$userId/PlayedItems/$id")
    }

    // ---------- Playback ----------

    suspend fun megaPlayExternalSource(itemId: String): PlaybackSource {
        val ticket = MegaPlayPlaybackResolver { method, path -> call(method, path) }.resolve(itemId)
        return PlaybackSource(
            url = "$server/MegaPlayWeb/Playback/ExternalStream/${Uri.encode(ticket)}",
            mediaSourceId = itemId,
            playSessionId = null,
            isTranscoding = false,
            externalSubs = emptyList(),
            isMegaPlayExternal = true,
        )
    }

    // A session update can mark a zero-runtime item watched, even on its first frame.
    internal suspend fun saveEmbedBookmark(itemId: String, ticks: Long) {
        require(ticks > 0 && Regex("[a-fA-F0-9-]{32,36}").matches(itemId))
        val timestamp = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date())
        val body = JSONObject().put("PlaybackPositionTicks", ticks)
            .put("Played", false).put("LastPlayedDate", timestamp)
        val saved = JSONObject(call("POST", "/UserItems/$itemId/UserData?userId=$userId", body))
        check(saved.optLong("PlaybackPositionTicks") == ticks && !saved.optBoolean("Played"))
    }

    internal suspend fun registerMovieRuntime(itemId: String, seconds: Double) {
        require(Regex("[0-9a-fA-F-]{32,36}").matches(itemId) && seconds in 60.0..86400.0)
        call("POST", "/MegaPlayWeb/VidSpark/Runtime/$itemId", numericBody = seconds, timeoutSeconds = 7)
    }

    internal suspend fun megaPlayEmbedSources(itemId: String): List<MegaPlayEmbedSource> =
        MegaPlayPlaybackResolver { method, path -> call(method, path, timeoutSeconds = 7) }.embeddedSources(itemId)

    suspend fun playbackInfo(itemId: String, startTicks: Long, profile: JSONObject, allowDirect: Boolean, forceDirect: Boolean = false, sel: PlaySelection? = null): PlaybackSource {
        val maxBitrate = if (prefs.maxBitrateMbps > 0) prefs.maxBitrateMbps * 1_000_000 else 200_000_000
        val body = JSONObject()
            .put("UserId", userId)
            .put("StartTimeTicks", startTicks)
            .put("MaxStreamingBitrate", maxBitrate)
            .put("EnableDirectPlay", allowDirect)
            .put("EnableDirectStream", allowDirect)
            .put("EnableTranscoding", !forceDirect)
            .put("AutoOpenLiveStream", true)
            .put("DeviceProfile", profile)
            .apply {
                sel?.mediaSourceId?.let { put("MediaSourceId", it) }
                sel?.audioIndex?.let { put("AudioStreamIndex", it) }
                sel?.subtitleIndex?.let { if (it >= 0) put("SubtitleStreamIndex", it) }
            }
        val o = JSONObject(call("POST", "/Items/$itemId/PlaybackInfo?UserId=$userId", body))
        val playSessionId = o.optStringOrNull("PlaySessionId")
        val sources = o.optJSONArray("MediaSources") ?: throw ApiException("No playable media")
        val ms = (0 until sources.length()).mapNotNull { sources.optJSONObject(it) }
            .let { all -> all.firstOrNull { it.optString("Id") == sel?.mediaSourceId } ?: all.firstOrNull() }
            ?: throw ApiException("No playable media")
        val msId = ms.optString("Id")
        val container = ms.optString("Container")

        // Empty registration markers can advertise direct play. Resolve linked files
        // or browser providers before creating a Media3 request, even in direct-only mode.
        if (requiresWebResolution(ms)) throw ApiException("Registration requires source lookup", 415)
        val directOk = forceDirect || allowDirect && (ms.optBoolean("SupportsDirectPlay") || ms.optBoolean("SupportsDirectStream"))
        val transcodeUrl = ms.optStringOrNull("TranscodingUrl")

        val url: String
        val transcoding: Boolean
        if (directOk || transcodeUrl == null) {
            url = "$server/Videos/$itemId/stream?static=true&MediaSourceId=$msId&ApiKey=$token&api_key=$token" +
                (if (playSessionId != null) "&PlaySessionId=$playSessionId" else "") +
                (if (container.isNotEmpty()) "&Container=$container" else "")
            transcoding = false
        } else {
            val sep = if (transcodeUrl.contains("?")) "&" else "?"
            url = server + transcodeUrl + (if (transcodeUrl.contains("ApiKey", ignoreCase = true) || transcodeUrl.contains("api_key")) "" else "${sep}ApiKey=$token")
            transcoding = true
        }

        val subs = mutableListOf<ExternalSub>()
        val streams = ms.optJSONArray("MediaStreams")
        if (streams != null) {
            for (i in 0 until streams.length()) {
                val s = streams.optJSONObject(i) ?: continue
                if (s.optString("Type") != "Subtitle") continue
                val isExternal = s.optBoolean("IsExternal")
                val textBased = s.optBoolean("IsTextSubtitleStream")
                // Embedded subs travel inside the file when direct playing; otherwise fetch as WebVTT
                if (!textBased) continue
                if (!isExternal && !transcoding) continue
                val idx = s.optInt("Index")
                subs += ExternalSub(
                    url = "$server/Videos/$itemId/$msId/Subtitles/$idx/0/Stream.vtt?ApiKey=$token&api_key=$token",
                    language = s.optStringOrNull("Language"),
                    title = s.optString("DisplayTitle", "Subtitle $idx"),
                    mime = "text/vtt",
                    index = idx,
                )
            }
        }
        val embeddedAudio = mutableListOf<Int>()
        val embeddedSubs = mutableListOf<Int>()
        if (streams != null) {
            for (i in 0 until streams.length()) {
                val st = streams.optJSONObject(i) ?: continue
                if (st.optBoolean("IsExternal")) continue
                when (st.optString("Type")) {
                    "Audio" -> embeddedAudio += st.optInt("Index")
                    "Subtitle" -> embeddedSubs += st.optInt("Index")
                }
            }
        }
        val allStreams = if (streams == null) emptyList() else (0 until streams.length()).mapNotNull { streams.optJSONObject(it)?.let(MediaStreamInfo::parse) }
        val defA = if (ms.has("DefaultAudioStreamIndex") && !ms.isNull("DefaultAudioStreamIndex")) ms.optInt("DefaultAudioStreamIndex") else null
        val defS = if (ms.has("DefaultSubtitleStreamIndex") && !ms.isNull("DefaultSubtitleStreamIndex")) ms.optInt("DefaultSubtitleStreamIndex") else null
        return PlaybackSource(url, msId, playSessionId, transcoding, subs, embeddedAudio, embeddedSubs, allStreams, defA, defS)
    }

    private fun progressBody(itemId: String, src: PlaybackSource, ticks: Long, paused: Boolean) = JSONObject()
        .put("ItemId", itemId)
        .put("MediaSourceId", src.mediaSourceId)
        .put("PlaySessionId", src.playSessionId ?: JSONObject.NULL)
        .put("PositionTicks", ticks)
        .put("IsPaused", paused)
        .put("CanSeek", true)
        .put("PlayMethod", if (src.isTranscoding) "Transcode" else "DirectPlay")

    suspend fun reportStart(itemId: String, src: PlaybackSource, ticks: Long) =
        runCatching { call("POST", "/Sessions/Playing", progressBody(itemId, src, ticks, false)) }

    suspend fun reportProgress(itemId: String, src: PlaybackSource, ticks: Long, paused: Boolean) =
        runCatching { call("POST", "/Sessions/Playing/Progress", progressBody(itemId, src, ticks, paused)) }

    suspend fun reportStopped(itemId: String, src: PlaybackSource, ticks: Long) =
        runCatching { call("POST", "/Sessions/Playing/Stopped", progressBody(itemId, src, ticks, false)) }
}

/** The app's real version (e.g. 1.17.1), so the server's Devices page shows which Silvrflix each device runs */
val clientVersion: String by lazy {
    val app = org.phoenicx.nova.NovaApp.instance
    runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull()
        ?.takeIf { it.isNotBlank() } ?: "1.0"
}

/** The name the owner gave this device ("Hanson's S23"), else the model; kept to plain characters for the header */
val deviceName: String by lazy {
    val cr = org.phoenicx.nova.NovaApp.instance.contentResolver
    val given = runCatching { android.provider.Settings.Global.getString(cr, "device_name") }.getOrNull()
        ?: runCatching { android.provider.Settings.Secure.getString(cr, "bluetooth_name") }.getOrNull()
    fun clean(v: String?) = v?.filter { it in ' '..'~' && it != '"' && it != ',' }?.trim()?.takeIf { it.isNotEmpty() }
    clean(given) ?: clean("${Build.MANUFACTURER} ${Build.MODEL}".takeIf { !Build.MODEL.isNullOrBlank() }) ?: "Android device"
}





