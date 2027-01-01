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
        val flow = candidates.filter { it != AnimeRoute.VIDEASY && it != AnimeRoute.ANIXO && it != AnimeRoute.MEGAPLAY }
        return listOf(AnimeRoute.VIDEASY) + flow.sortedByDescending {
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
        val ranked = ServerRanking.order(track) {
            read(key(series, it), now) * 0.65f + read(key(0, it), now) * 0.35f
        }
        return ranked.filter { it == AnimeRoute.ANIXO || prefs.getLong(key(series,it)+".retry",0) <= now }.sortedBy {
            if (it == AnimeRoute.VIDEASY) -1 else if (it == AnimeRoute.MEGAPLAY || it == AnimeRoute.ANIXO || prefs.getBoolean(key(0,it)+".localPlayed",false)) 0 else 1
        }
    }

    fun record(route: AnimeRoute, success: Boolean, millis: Long) {
        if (route !in AnimeRoute.automatic(track)) return
        val now = System.currentTimeMillis()
        val edit = prefs.edit()
        for (id in listOf(0, series)) {
            val k = key(id, route)
            val failures = if (success) 0 else prefs.getInt("$k.fails",0)+1
            edit.putInt("$k.fails",failures).putLong("$k.retry",if(failures>=2) now+180000 else 0L)
            if (success) edit.putBoolean("$k.localPlayed",true)
            val metric = if(success) "$k.wins" else "$k.losses"
            edit.putInt(metric,prefs.getInt(metric,0)+1)
            if (success) edit.putLong("$k.startMs",millis)
            edit.putFloat(k, ServerRanking.update(read(k, now), success, millis)).putLong("$k.at", now)
        }
        edit.apply()
    }
}
