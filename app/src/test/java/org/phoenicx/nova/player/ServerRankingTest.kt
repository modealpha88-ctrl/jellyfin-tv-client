package org.phoenicx.nova.player

import org.junit.Assert.*
import org.junit.Test
import org.phoenicx.nova.data.AnimeRoute

class ServerRankingTest {
    @Test fun coldStartAndFallbacks() {
        val sub = ServerRanking.order("sub") { 0f }
        val dub = ServerRanking.order("dub") { 0f }
        assertEquals(AnimeRoute.BUZZ, sub[1])
        assertEquals(AnimeRoute.KATANA, dub[1])
        assertEquals(AnimeRoute.VIDEASY, dub.first())
        assertFalse(AnimeRoute.ZURI in dub)
        assertEquals(listOf(AnimeRoute.MEGAPLAY, AnimeRoute.ANIXO), sub.takeLast(2))
        assertEquals(sub.distinct(), sub)
    }
    @Test fun successAndTimeoutChangePriority() {
        val scores = mutableMapOf<AnimeRoute, Float>()
        fun ranked() = ServerRanking.order("sub") { scores[it] ?: 0f }
        scores[AnimeRoute.BUZZ] = ServerRanking.update(0f, false, 20000)
        assertNotEquals(AnimeRoute.BUZZ, ranked()[1])
        scores[AnimeRoute.FLOW] = ServerRanking.update(0f, true, 2500)
        assertEquals(AnimeRoute.FLOW, ranked()[1])
        assertTrue(ServerRanking.update(0f, true, 500) > ServerRanking.update(0f, true, 15000))
        assertEquals(0.5f, ServerRanking.aged(1f, 604800000L), 0.001f)
    }
    @Test fun profileTrackAndSeriesAreIndependent() {
        fun key(profile: String, track: String, series: Int) = ServerRanking.key(profile, track, series, AnimeRoute.BUZZ)
        assertEquals(4, setOf(key("A","sub",1), key("B","sub",1), key("A","dub",1), key("A","sub",0)).size)
    }
}
