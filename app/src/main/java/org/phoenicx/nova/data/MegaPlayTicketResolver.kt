package org.phoenicx.nova.data

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

internal class MegaPlayPlaybackException(message: String) : IOException(message)

// Matches the ticket flow used by MegaPlay's LibraryPlayback.js.
internal class MegaPlayTicketResolver(
    private val request: suspend (method: String, path: String) -> String,
) {
    suspend fun resolve(displayItemId: String): String {
        if (!itemIdPattern.matches(displayItemId)) {
            throw MegaPlayPlaybackException("MegaPlay requires a valid Jellyfin item ID.")
        }

        val settings = response("GET", "/MegaPlayWeb/Playback/$displayItemId", "source lookup")
        if (!settings.optBoolean("Local")) {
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
    }
}

