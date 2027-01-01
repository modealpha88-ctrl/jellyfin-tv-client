package org.phoenicx.nova.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal const val ANIXO_PLAYER_ORIGIN = "https://anixo.buzz"

internal data class AnimePlaybackPreferences(
    val source: String = "auto",
    val skipIntro: Boolean = false,
    val skipOutro: Boolean = false,
    val autoNext: Boolean = false,
)

/** Held in memory only. The provider URL must stay outside saved navigation state. */
internal class AnimePlaybackLaunch(
    val series: Int,
    val episode: BigDecimal,
    val language: String,
    val embedUrl: String,
    val expectedOrigin: String,
    val expiresAt: Long,
    val autoNext: Boolean,
)

internal class AnimePlaybackException(
    val status: Int,
    val errorCode: String,
    val retryAfterSeconds: Long? = null,
) : IOException(
    when (errorCode) {
        "AccountRequired" -> "Sign in to play this episode."
        "NetworkUnavailable" -> "Could not reach Jellyfin."
        "InvalidResponse" -> "Jellyfin returned an unusable playback handoff."
        "EpisodeFormatUnsupported" -> "Only whole episode numbers are supported by this player."
        "TrackUnavailable" -> "This audio option is unavailable for the episode."
        "ClientUnsupported" -> "This device does not support the catalog player."
        "CatalogRateLimited" -> "The catalog is temporarily rate limited."
        "HandoffDisabled" -> "Catalog playback is disabled on this server."
        "HandoffExpiredOrInvalid" -> "The playback handoff expired. Choose Play to retry."
        else -> when (status) {
            401 -> "Sign in again to play this episode."
            403 -> "This account cannot play this catalog episode."
            404 -> "This episode or the catalog player is unavailable."
            409 -> "The anime profile could not be updated."
            429, 502, 503, 504 -> "The catalog service is temporarily unavailable."
            else -> "This catalog playback request could not be completed."
        }
    }
)

internal class MegaPlayAnimePlaybackApi(private val api: JellyfinApi) {
    private val server = api.server
    private val userId = api.userId
    private val token = api.token
    private val http = api.http.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    fun isCurrentSession(): Boolean =
        server.isNotBlank() && userId.isNotBlank() && token.isNotBlank() &&
            api.isLoggedIn && server == api.server && userId == api.userId && token == api.token

    suspend fun resolve(base: AnimePlaybackLaunch, route: AnimeRoute, resume: BigDecimal?, intro: Boolean, outro: Boolean): AnimePlaybackLaunch {
        if (route in listOf(AnimeRoute.MEGAPLAY, AnimeRoute.ANIXO, AnimeRoute.SORA, AnimeRoute.ZOZO))
            return base.forRoute(route, resume, intro, outro)
        val parts = base.embedUrl.toHttpUrlOrNull()?.pathSegments ?: throw invalidResponse()
        val root = server.toHttpUrlOrNull() ?: throw invalidResponse()
        if (!root.isHttps) throw AnimePlaybackException(503, "HttpsRequired")
        val body = JSONObject().put("Kind", parts[1]).put("Id", parts[2].toInt())
            .put("Episode", base.episode.intValueExact()).put("Language", base.language)
            .put("Server", route.name.lowercase())
        if (route == AnimeRoute.VIDEASY) {
            val data = request("POST", "/Playback/AnimeVideasy", body, 200).asObject()
            val path = data.optString("Path", data.optString("path"))
            if (!Regex("movie/(tt[0-9]{1,12}|[1-9][0-9]{0,11})|tv/(tt[0-9]{1,12}|[1-9][0-9]{0,11})/[1-9][0-9]*/[1-9][0-9]*").matches(path)) throw invalidResponse()
            val origin = "https://player.videasy.ws"
            val url = "$origin/embed/$path?autoplay=1&autonext=0&startAt=" + (resume?.toLong() ?: 0) +
                (if (base.language == "sub") "&ds_lang=en" else "")
            return AnimePlaybackLaunch(base.series, base.episode, base.language, url, origin, base.expiresAt, base.autoNext)
        }
        val data = request("POST", "/AnimePlayback/AniFlow", body, 200).asObject()
        val ticket = data.optString("Ticket", data.optString("ticket"))
        if (!ticket.matches(Regex("[A-F0-9]{48}"))) throw invalidResponse()
        val url = server + "/MegaPlayWeb/AnimePlayback/AniFlow/player/" + ticket +
            "?startAt=" + (resume?.toLong() ?: 0) + "&autoskipIntro=" + (if (intro) 1 else 0) +
            "&autoskipOutro=" + (if (outro) 1 else 0)
        val origin = root.newBuilder().encodedPath("/").build().toString().trimEnd('/')
        return AnimePlaybackLaunch(base.series, base.episode, base.language, url, origin, base.expiresAt, base.autoNext)
    }

    suspend fun launch(
        series: Int,
        episode: BigDecimal,
        language: String,
        device: String,
        preferences: AnimePlaybackPreferences = AnimePlaybackPreferences(),
    ): AnimePlaybackLaunch {
        if (!isCurrentSession()) throw AnimePlaybackException(401, "AccountRequired")
        if (series <= 0 || episode <= BigDecimal.ZERO || episode >= BIG_EPISODE_LIMIT || language !in TRACKS) {
            throw AnimePlaybackException(400, "InvalidRequest")
        }
        if (episode.stripTrailingZeros().scale() > 0) {
            throw AnimePlaybackException(422, "EpisodeFormatUnsupported")
        }
        if (device !in DEVICES) throw AnimePlaybackException(422, "ClientUnsupported")
        if (preferences.source !in SOURCES) throw AnimePlaybackException(400, "InvalidPreference")

        val handoff = request("POST", "/AnimePlayback/Handoff", JSONObject()
            .put("Series", series)
            .put("Episode", episode)
            .put("Language", language)
            .put("Client", JSONObject().put("Device", device).put("Iframe", true).put("OriginBoundEvents", true))
            .put("Preferences", JSONObject().put("Source", preferences.source)
                .put("SkipIntro", preferences.skipIntro).put("SkipOutro", preferences.skipOutro)
                .put("AutoNext", preferences.autoNext)), expectedStatus = 200).asObject()
        val ticket = handoff.opt("LaunchTicket") as? String ?: throw invalidResponse()
        val expiresAt = parseExpiry(handoff.optString("ExpiresAt")) ?: throw invalidResponse()
        if (ticket.isBlank() || ticket.length > 2048) throw invalidResponse()
        if (expiresAt <= System.currentTimeMillis()) throw AnimePlaybackException(410, "HandoffExpiredOrInvalid")

        val launch = request("POST", "/AnimePlayback/Launch", JSONObject().put("LaunchTicket", ticket),
            expectedStatus = 200).asObject()
        val target = validateAnimePlaybackLaunch(launch, series, episode, language, expiresAt, preferences,
            allowAlternateProviders = device in DEVICES)
        assertSession()
        if (target.expiresAt <= System.currentTimeMillis()) throw AnimePlaybackException(410, "HandoffExpiredOrInvalid")
        return target
    }

    suspend fun saveProgress(launch: AnimePlaybackLaunch, seconds: BigDecimal, watched: Boolean) {
        require(seconds > BigDecimal.ZERO && seconds <= MAX_ANIME_POSITION_SECONDS)
        request("PUT", "/Profile/Progress/${launch.series}", JSONObject()
            .put("Series", launch.series).put("Episode", launch.episode).put("Language", launch.language)
            .put("PositionSeconds", seconds).put("Watched", watched), expectedStatus = 204)
    }

    private fun assertSession() {
        if (!isCurrentSession()) throw CancellationException("The Jellyfin session changed.")
    }

    private suspend fun request(method: String, path: String, body: JSONObject, expectedStatus: Int): String {
        currentCoroutineContext().ensureActive()
        assertSession()
        val url = (server + "/MegaPlayWeb" + path).toHttpUrlOrNull()?.takeIf {
            it.username.isEmpty() && it.password.isEmpty() && it.fragment == null && it.query == null
        } ?: throw AnimePlaybackException(0, "InvalidServer")
        val auth = api.authHeader(token)
        val request = Request.Builder().url(url)
            .header("Authorization", auth).header("X-Emby-Authorization", auth)
            .header("Accept", "application/json").header("Cache-Control", "no-store")
            .method(method, body.toString().toRequestBody(JSON)).build()
        val result = suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(AnimePlaybackException(0, "NetworkUnavailable"))
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        if (!continuation.isActive) return
                        try {
                            val source = response.body?.source()
                            if (source != null && source.request(MAX_RESPONSE_BYTES + 1)) throw invalidResponse()
                            val retryAfter = response.header("Retry-After")?.trim()?.toLongOrNull()
                                ?.takeIf { it in 1..86400 }
                            continuation.resume(Reply(response.code, source?.readUtf8().orEmpty(), retryAfter))
                        } catch (e: AnimePlaybackException) {
                            continuation.resumeWithException(e)
                        } catch (_: IOException) {
                            continuation.resumeWithException(AnimePlaybackException(0, "NetworkUnavailable"))
                        }
                    }
                }
            })
        }
        currentCoroutineContext().ensureActive()
        assertSession()
        if (result.status != expectedStatus) {
            val code = runCatching { JSONObject(result.text).optString("Code") }.getOrNull()
                ?.takeIf { it in SERVER_ERROR_CODES } ?: "RequestFailed"
            throw AnimePlaybackException(result.status, code, result.retryAfter)
        }
        return result.text
    }

    private data class Reply(val status: Int, val text: String, val retryAfter: Long?)
}

internal fun validateAnimePlaybackLaunch(
    response: JSONObject,
    series: Int,
    episode: BigDecimal,
    language: String,
    expiresAt: Long,
    preferences: AnimePlaybackPreferences,
    allowAlternateProviders: Boolean = false,
): AnimePlaybackLaunch {
    val receivedExpiry = parseExpiry(response.optString("ExpiresAt"))
    val receivedEpisode = response.optString("Episode").toBigDecimalOrNull()
    val autoNext = response.opt("AutoNext") as? Boolean
    if (response.optString("Transport") != "iframe" ||
        response.optString("Series").toIntOrNull() != series || receivedEpisode?.compareTo(episode) != 0 ||
        response.optString("Language") != language || receivedExpiry != expiresAt || autoNext != preferences.autoNext
    ) throw invalidResponse()

    val embedUrl = response.opt("EmbedUrl") as? String ?: throw invalidResponse()
    val provider = response.optString("Provider")
    val origin = response.optString("ExpectedOrigin")
    if (allowAlternateProviders && provider == "megaplay") {
        // Only accept a documented external ID route. Never load an arbitrary URL or query.
        val expected = "https://megaplay.buzz"
        if (origin != expected || embedUrl.length > 512 || !embedUrl.startsWith("$expected/")) throw invalidResponse()
        val parsed = embedUrl.toHttpUrlOrNull() ?: throw invalidResponse()
        val segments = parsed.pathSegments
        val flow = false
        val prefix = if (flow) listOf("embed", "anime") else listOf("stream")
        val ids = segments.drop(prefix.size)
        val audio = if (language == "dub") "english" else "japanese"
        if (parsed.fragment != null || segments.take(prefix.size) != prefix || ids.size != 4 ||
            ids[0] !in setOf("ani", "mal") || !ids[1].matches(Regex("[1-9][0-9]{0,8}")) ||
            ids[2] != episode.stripTrailingZeros().toPlainString() ||
            ids[3] != (if (flow) "audio=\"$audio\"" else language)) throw invalidResponse()
        // Rebuild the same validated identity shape used by legacy Anixo handoffs.
        val mapped = "$ANIXO_PLAYER_ORIGIN/embed/${ids[0]}/${ids[1]}/${ids[2]}"
            .toHttpUrlOrNull()!!.newBuilder().addQueryParameter("track", language)
            .addQueryParameter("autoSkipIntro", if (preferences.skipIntro) "1" else "0")
            .addQueryParameter("autoSkipOutro", if (preferences.skipOutro) "1" else "0")
        when (preferences.source) {
            "sora" -> mapped.addQueryParameter("server", "1")
            "zozo" -> mapped.addQueryParameter("server", "2")
        }
        return AnimePlaybackLaunch(series, episode, language, mapped.build().toString(),
            ANIXO_PLAYER_ORIGIN, expiresAt, preferences.autoNext)
    }
    if (provider != "anixo" || origin != ANIXO_PLAYER_ORIGIN) throw invalidResponse()
    val url = embedUrl.takeIf { it.length <= 512 && it.startsWith("$ANIXO_PLAYER_ORIGIN/") }?.toHttpUrlOrNull()
        ?: throw invalidResponse()
    val parts = url.pathSegments
    val expectedServer = when (preferences.source) {
        "sora" -> "1"
        "zozo" -> "2"
        else -> null
    }
    if (url.toString() != embedUrl || url.fragment != null ||
        parts.size != 4 || parts[0] != "embed" || parts[1] !in setOf("ani", "mal") ||
        (parts[2].toIntOrNull() ?: 0) <= 0 || parts[3] != episode.stripTrailingZeros().toPlainString() ||
        url.querySize != (if (expectedServer == null) 3 else 4) ||
        url.queryParameterNames != (if (expectedServer == null) BASE_QUERY_NAMES else BASE_QUERY_NAMES + "server") ||
        url.queryParameter("track") != language || url.queryParameter("server") != expectedServer ||
        url.queryParameter("autoSkipIntro") != (if (preferences.skipIntro) "1" else "0") ||
        url.queryParameter("autoSkipOutro") != (if (preferences.skipOutro) "1" else "0")
    ) throw invalidResponse()

    return AnimePlaybackLaunch(series, episode, language, embedUrl, ANIXO_PLAYER_ORIGIN, expiresAt, preferences.autoNext)
}

internal val MAX_ANIME_POSITION_SECONDS = BigDecimal("86400")
private val BIG_EPISODE_LIMIT = BigDecimal("10000")
private val TRACKS = setOf("sub", "dub")
private val DEVICES = setOf("android-phone", "android-tablet", "android-tv")
private val SOURCES = setOf("auto", "sora", "zozo")
private val BASE_QUERY_NAMES = setOf("track", "autoSkipIntro", "autoSkipOutro")
private val SERVER_ERROR_CODES = setOf(
    "InvalidRequest", "InvalidPreference", "UserRequired", "PlaybackForbidden", "CatalogPlaybackRestricted",
    "SeriesNotFound", "EpisodeUnavailable", "ClientUnsupported", "EpisodeFormatUnsupported", "TrackUnavailable",
    "ProviderIdentityUnavailable", "HandoffExpiredOrInvalid", "CatalogRateLimited", "CatalogUnavailable", "HandoffDisabled",
)
private val JSON = "application/json".toMediaType()
private const val MAX_RESPONSE_BYTES = 16384L
private val EXPIRY = Regex("""(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})(?:\.(\d{1,7}))?(Z|[+-]\d{2}:\d{2})""")

internal fun parseExpiry(value: String): Long? {
    val (dateTime, fraction, offset) = EXPIRY.matchEntire(value)?.destructured ?: return null
    val milliseconds = fraction.padEnd(3, '0').take(3)
    return runCatching {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.ROOT).apply { isLenient = false }
            .parse("$dateTime.$milliseconds$offset")?.time
    }.getOrNull()
}

private fun String.asObject(): JSONObject = runCatching { JSONObject(this) }.getOrElse { throw invalidResponse() }
private fun invalidResponse() = AnimePlaybackException(0, "InvalidResponse")
