package org.phoenicx.nova.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.math.BigDecimal

class MegaPlayAnimePlaybackApiTest {
    private val expires = "2026-12-12T12:00:00.1234567+00:00"
    private val episode = BigDecimal("7.00")
    private val preferences = AnimePlaybackPreferences("zozo", skipIntro = true, autoNext = true)
    private val path = "/embed/ani/700001/7"
    private val query = "?track=dub&server=2&autoSkipIntro=1&autoSkipOutro=0"

    @Test fun verifiesServerResponseAndKeepsRequestedDecimalIdentity() {
        val result = validate(fixture())
        assertEquals(700002, result.series)
        assertEquals(episode, result.episode)
        assertEquals("dub", result.language)
        assertEquals(ANIXO_PLAYER_ORIGIN, result.expectedOrigin)
        assertEquals(true, result.autoNext)
    }

    @Test fun tvServerChoiceUsesValidatedAnixoUrls() {
        for ((source, parameter) in listOf("auto" to "", "sora" to "&server=1", "zozo" to "&server=2")) {
            val url = "$ANIXO_PLAYER_ORIGIN$path" + query.replace("&server=2", parameter)
            val response = fixture().put("EmbedUrl", url)
            val launch = validateAnimePlaybackLaunch(response, 700002, episode, "dub",
                requireNotNull(parseExpiry(expires)), preferences.copy(source = source))
            assertEquals(url, launch.embedUrl)
            assertEquals("dub", launch.language)
            assertEquals(episode, launch.episode)
        }
    }

    @Test fun rejectsCrossOriginAndWrongEpisodeUrls() {
        for (url in listOf(
            "https://other.example.invalid$path$query",
            "http://anixo.buzz$path$query",
            "$ANIXO_PLAYER_ORIGIN:444$path$query",
            "$ANIXO_PLAYER_ORIGIN@other.example.invalid$path$query",
            "$ANIXO_PLAYER_ORIGIN/embed/ani/700001/8$query",
            "$ANIXO_PLAYER_ORIGIN$path$query#fragment",
        )) {
            assertThrows(AnimePlaybackException::class.java) { validate(fixture().put("EmbedUrl", url)) }
        }
    }

    @Test fun rejectsDuplicateAndUnrequestedOptions() {
        for (changedQuery in listOf(
            "$query&track=dub",
            "$query&next=true",
            query.replace("server=2", "server=1"),
            query.replace("track=dub", "track=sub"),
            query.replace("autoSkipOutro=0", "autoSkipOutro=1"),
        )) {
            assertThrows(AnimePlaybackException::class.java) {
                validate(fixture().put("EmbedUrl", "$ANIXO_PLAYER_ORIGIN$path$changedQuery"))
            }
        }
    }

    @Test fun rejectsMismatchedClaims() {
        for ((key, value) in listOf(
            "Series" to 2, "Episode" to 8, "Language" to "sub", "Provider" to "unknown",
            "Transport" to "native", "ExpectedOrigin" to "https://other.example.invalid",
            "AutoNext" to false, "ExpiresAt" to "2026-12-12T12:00:01.1234567Z",
        )) {
            assertThrows(AnimePlaybackException::class.java) { validate(fixture().put(key, value)) }
        }
    }

    @Test fun parsesDotNetTimestampsWithoutRoundingOrAcceptingInvalidDates() {
        assertEquals(parseExpiry("2026-12-12T12:00:00.123Z"), parseExpiry(expires))
        assertEquals(parseExpiry("2026-12-12T12:00:00.123Z"), parseExpiry("2026-12-12T17:00:00.123+05:00"))
        assertNull(parseExpiry("2026-02-30T12:00:00.123Z"))
        assertNull(parseExpiry("2026-12-12T12:00:00"))
    }

    @Test fun fallbackKeepsExternalIdentityAndTrack() {
        val ticket = validate(fixture())
        val routes = AnimeRoute.automatic("dub")
        assertEquals(listOf("KATANA", "FLOW", "KITTY", "YURI", "BUZZ", "MEGAPLAY", "ANIXO"), routes.map { it.name })
        assertEquals(AnimeRoute.ZURI, AnimeRoute.automatic("sub")[4])
        assertEquals("https://api.aniflow.cc/embed/anime/ani/700001/7/audio=%22english%22?server=katana&startAt=75&autoskipIntro=0&autoskipOutro=0",
            ticket.forRoute(routes.first(), BigDecimal("75.9")).embedUrl)
        assertEquals("https://megaplay.buzz/stream/ani/700001/7/dub",
            ticket.forRoute(AnimeRoute.MEGAPLAY, null).embedUrl)
        assertEquals("1", ticket.forRoute(AnimeRoute.BUZZ, null, true, false).embedUrl.substringAfter("autoskipIntro=").substringBefore("&"))
        assertEquals(ticket.embedUrl, ticket.forRoute(AnimeRoute.ANIXO, null).embedUrl)
        assertThrows(IllegalArgumentException::class.java) { ticket.forRoute(AnimeRoute.ZURI, null) }
    }

    @Test fun tvAcceptsOnlyMatchingProviderIdentity() {
        fun launch(url: String) = validateAnimePlaybackLaunch(
            fixture().put("Provider", "aniflow").put("ExpectedOrigin", "https://api.aniflow.cc")
                .put("EmbedUrl", url), 700002, episode, "dub", requireNotNull(parseExpiry(expires)),
            preferences, allowAlternateProviders = true)
        val url = "https://api.aniflow.cc/embed/anime/mal/64340/7/audio=%22english%22?server=flow"
        assertEquals("https://megaplay.buzz/stream/mal/64340/7/dub",
            launch(url).forRoute(AnimeRoute.MEGAPLAY, null).embedUrl)
        for (bad in listOf(url.replace("/7/", "/8/"), url.replace("english", "japanese"),
            url.replace(".cc/", ".cc.invalid/"))) {
            assertThrows(AnimePlaybackException::class.java) { launch(bad) }
        }
    }

    @Test fun startsWithAniFlowForBothTracksAndKeepsAnixoLast() {
        for (track in listOf("sub", "dub")) {
            val routes = AnimeRoute.automatic(track)
            assertEquals(AnimeRoute.KATANA, routes.first())
            assertEquals(listOf(AnimeRoute.MEGAPLAY, AnimeRoute.ANIXO), routes.takeLast(2))
            assertEquals(routes.size, routes.distinct().size)
        }
    }

    private fun fixture() = JSONObject()
        .put("Transport", "iframe").put("Provider", "anixo").put("ExpectedOrigin", ANIXO_PLAYER_ORIGIN)
        .put("Series", 700002).put("Episode", 7).put("Language", "dub")
        .put("AutoNext", true).put("ExpiresAt", expires).put("EmbedUrl", "$ANIXO_PLAYER_ORIGIN$path$query")

    private fun validate(response: JSONObject): AnimePlaybackLaunch =
        validateAnimePlaybackLaunch(response, 700002, episode, "dub", requireNotNull(parseExpiry(expires)), preferences)
}
