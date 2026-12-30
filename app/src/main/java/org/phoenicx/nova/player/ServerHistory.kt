package org.phoenicx.nova.player

import android.content.SharedPreferences
import org.phoenicx.nova.data.AnimeRoute
import kotlin.math.pow

internal object ServerRanking {
    fun key(profile: String, track: String, series: Int, route: AnimeRoute) =
        "$profile/$track/$series/${route.name}"

    fun aged(score: Float, elapsed: Long): Float =
        score * 0.5.pow(elapsed.coerceAtLeast(0L) / 604800000.0).toFloat()

    fun update(score: Float, success: Boolean, millis: Long): Float {
        val result = if (success) 1f - millis.coerceIn(0L, 30000L) / 75000f else -1f
        return score * 0.55f + result * 0.45f
    }

    fun order(track: String, score: (AnimeRoute) -> Float): List<AnimeRoute> {
        val candidates = AnimeRoute.automatic(track)
        val flow = candidates.filter { it != AnimeRoute.ANIXO && it != AnimeRoute.MEGAPLAY }
        return flow.sortedByDescending {
            score(it) + if (track == "sub" && it == AnimeRoute.BUZZ) 0.025f else 0f
        } + listOf(AnimeRoute.MEGAPLAY, AnimeRoute.ANIXO)
    }
}

internal class ServerHistory(
    private val prefs: SharedPreferences, private val profile: String,
    private val track: String, private val series: Int
) {
    private fun key(id: Int, route: AnimeRoute) = ServerRanking.key(profile, track, id, route)
    private fun read(k: String, now: Long) =
        ServerRanking.aged(prefs.getFloat(k, 0f), now - prefs.getLong("$k.at", now))

    fun order(): List<AnimeRoute> {
        val now = System.currentTimeMillis()
        return ServerRanking.order(track) {
            read(key(series, it), now) * 0.65f + read(key(0, it), now) * 0.35f
        }
    }

    fun record(route: AnimeRoute, success: Boolean, millis: Long) {
        if (route !in AnimeRoute.automatic(track).dropLast(2)) return
        val now = System.currentTimeMillis()
        val edit = prefs.edit()
        for (id in listOf(0, series)) {
            val k = key(id, route)
            edit.putFloat(k, ServerRanking.update(read(k, now), success, millis)).putLong("$k.at", now)
        }
        edit.apply()
    }
}
