package org.phoenicx.nova.data

import org.json.JSONException
import org.json.JSONObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

internal class EmbedRequired : IOException("This title needs an embedded player.")

internal fun requiresWebResolution(source: JSONObject): Boolean {
    val container = source.optString("Container").lowercase()
    return container in setOf("html", "htm", "text/html") ||
        (container == "disc" && source.optLong("Size", 0) <= 0 &&
            (source.optJSONArray("MediaStreams")?.length() ?: 0) == 0)
}

internal class MegaPlayPlaybackException(message: String) : IOException(message)
internal fun HttpUrl.bingeOptions(): HttpUrl = newBuilder().apply {
    setQueryParameter("download", "0")
    setQueryParameter("resume", "0")
    setQueryParameter("servers", "85,87,86,96,93,81,88,82,94,92,91,95,84,80") // Prefer Markab, keeping other servers available.
    if (this@bingeOptions.encodedPath.startsWith("/embed/tv/")) {
        for (key in listOf("episodes", "next", "autonext")) setQueryParameter(key, "0")
    }
}.build()

private fun HttpUrl.verifiedEmbed(id: String): Boolean {
    if (!isHttps || port != 443 || username.isNotEmpty() || password.isNotEmpty() || fragment != null) return false
    val media = "(tt[0-9]{1,12}|[1-9][0-9]{0,11})"
    return when (id) {
        "videasy" -> host == "player.videasy.ws" &&
            Regex("/embed/(movie/$media|tv/$media/[1-9][0-9]*/[1-9][0-9]*)").matches(encodedPath)
        "bingeapi" -> host == "bingeapi.st" &&
            Regex("/embed/(movie/$media|tv/$media/[1-9][0-9]*/[1-9][0-9]*)").matches(encodedPath)
        "vidora" -> host == "vidora.ac" &&
            Regex("/(movie/[1-9][0-9]{0,11}|tv/[1-9][0-9]{0,11}/[0-9]+/[1-9][0-9]*)").matches(encodedPath)
        else -> false
    }
}

internal data class MegaPlayEmbedSource(
    val id: String,
    val name: String,
    val url: HttpUrl,
    val resumeParameter: String? = null,
    val managed: Boolean = false,
    val failover: Boolean = true,
    val midPlayback: Boolean = true,
    val startupSeconds: Int = 20,
    val bufferingSeconds: Int = 25,
) {
    val needsSandbox: Boolean get() = !url.verifiedEmbed(id)

    fun urlAt(startTicks: Long): HttpUrl {
        val parameter = resumeParameter ?: return url
        val seconds = startTicks.coerceAtLeast(0) / 10_000_000
        return url.newBuilder()
            .setQueryParameter(parameter, seconds.takeIf { it > 0 }?.toString() ?: "0")
            .build()
    }
}

// Matches the source discovery and external-ticket flows used by LibraryPlayback.js.
internal class MegaPlayPlaybackResolver(
    private val request: suspend (method: String, path: String) -> String,
) {
    suspend fun resolve(displayItemId: String): String {
        val settings = settings(displayItemId)
        if (!settings.optBoolean("Local")) {
            if (embeddedSources(settings).isNotEmpty()) throw EmbedRequired()
            throw MegaPlayPlaybackException("MegaPlay does not offer an external stream for this item.")
        }
        val nativeItemId = (settings.opt("NativeSource") as? String)
            ?.takeIf { it.isNotBlank() } ?: displayItemId
        if (!itemIdPattern.matches(nativeItemId)) {
            throw MegaPlayPlaybackException("MegaPlay returned an invalid native item ID.")
        }

        val ticket = response("POST", "/MegaPlayWeb/Playback/$nativeItemId/External", "ticket request")
        return (ticket.opt("Ticket") as? String)?.takeIf { it.isNotBlank() }
            ?: throw MegaPlayPlaybackException("MegaPlay returned no playback ticket.")
    }

    suspend fun embeddedSources(itemId: String): List<MegaPlayEmbedSource> {
        return embeddedSources(settings(itemId))
    }

    private fun embeddedSources(settings: JSONObject): List<MegaPlayEmbedSource> {
        val devices = settings.optJSONObject("Devices")
        val priority = devices?.optJSONArray("android")
        val rank = priority?.let { list -> (0 until list.length()).associate { list.optString(it) to it } }
            .orEmpty()
        val providers = settings.optJSONArray("Providers") ?: return emptyList()
        return (0 until providers.length()).mapNotNull { index ->
            val provider = providers.optJSONObject(index) ?: return@mapNotNull null
            val id = provider.optString("Id")
            if (id.isBlank() || id in specialProviders || !provider.optBoolean("Available")) return@mapNotNull null
            val clients = provider.optJSONArray("Clients")
            if (clients != null && clients.length() > 0 &&
                (0 until clients.length()).none { clients.optString(it) == "android" }
            ) return@mapNotNull null
            val url = (provider.opt("Url") as? String)?.toHttpUrlOrNull() ?: return@mapNotNull null
            if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
                url.host == "appassets.androidplatform.net"
            ) return@mapNotNull null
            if (id == "videasy") {
                if (!url.verifiedEmbed(id))
                    return@mapNotNull null
                return@mapNotNull MegaPlayEmbedSource(id, "Videasy", url, "startAt",
                    managed = settings.optBoolean("Managed") && url.encodedPath.startsWith("/embed/movie/"),
                    failover = settings.optBoolean("Failover", true) && settings.optInt("Attempts", 4) > 0,
                    midPlayback = settings.optBoolean("MidPlayback", true),
                    startupSeconds = settings.optInt("StartupSeconds", 20).coerceIn(5,120),
                    bufferingSeconds = settings.optInt("BufferingSeconds", 25).coerceIn(10,180))
            }
            if (id == "bingeapi") {
                if (!url.verifiedEmbed(id)) return@mapNotNull null
                return@mapNotNull MegaPlayEmbedSource(id, "BingeAPI", url.bingeOptions(),
                    managed = settings.optBoolean("Managed") && url.encodedPath.startsWith("/embed/movie/"),
                    failover = settings.optBoolean("Failover", true) && settings.optInt("Attempts", 4) > 0,
                    midPlayback = settings.optBoolean("MidPlayback", true),
                    startupSeconds = settings.optInt("StartupSeconds", 20).coerceIn(5,120),
                    bufferingSeconds = settings.optInt("BufferingSeconds", 25).coerceIn(10,180))
            }
            val resumeParameter = when (id) {
                "vidora", "vidsrc-sh" -> "startAt"
                "vidspark" -> "t"
                else -> (provider.opt("ResumeParameter") as? String)?.takeIf(resumeParameterPattern::matches)
            }
            MegaPlayEmbedSource(id, provider.optString("Name").ifBlank { id }.take(60), url, resumeParameter)
        }.distinctBy { it.id }.sortedBy { rank[it.id] ?: if (it.id == "bingeapi" && rank.isEmpty()) -1 else Int.MAX_VALUE }
    }

    private suspend fun settings(itemId: String): JSONObject {
        if (!itemIdPattern.matches(itemId)) {
            throw MegaPlayPlaybackException("MegaPlay requires a valid Jellyfin item ID.")
        }
        return response("GET", "/MegaPlayWeb/Playback/$itemId", "source lookup")
    }

    private suspend fun response(method: String, path: String, stage: String): JSONObject {
        try {
            return JSONObject(request(method, path))
        } catch (e: ApiException) {
            throw MegaPlayPlaybackException("MegaPlay $stage failed (HTTP ${e.code}).")
        } catch (_: JSONException) {
            throw MegaPlayPlaybackException("MegaPlay $stage returned an invalid response.")
        } catch (_: IOException) {
            throw MegaPlayPlaybackException("Could not reach MegaPlay for the $stage.")
        }
    }

    private companion object {
        val itemIdPattern = Regex("[0-9a-fA-F]{32}|[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
        val resumeParameterPattern = Regex("[a-zA-Z][a-zA-Z0-9_-]{0,31}")
        // These providers need additional lookup, episode mapping, or popup permissions.
        val specialProviders = setOf("jellyfin", "wrestling", "anime", "one-pace", "youtube", "viduki")
    }
}



