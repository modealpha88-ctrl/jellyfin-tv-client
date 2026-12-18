package org.phoenicx.nova.player

import java.math.BigDecimal
import org.junit.Assert.*
import org.junit.Test
import org.phoenicx.nova.data.AnimePlaybackLaunch

class TvPlaybackTest {
    private val link = "https://anixo.buzz/embed/ani/123/12?track=dub&autoSkipIntro=0&autoSkipOutro=0"
    private fun route(url: String, now: Long = 1L) = browserEpisode(
        AnimePlaybackLaunch(123, BigDecimal("12.0"), "dub", url, "https://anixo.buzz", 50L, false), now
    )

    @Test fun onlyPublicEpisodeLinksLeaveTheApp() {
        assertEquals(link, route(link))
        assertEquals("$link&server=2", route("$link&server=2"))
        assertNull(route(link, 50))
        for (bad in listOf("$link&ticket=private", "$link#secret", "$link&track=sub",
            link.replace("buzz", "buzz.example"), link.replace("https:", "http:"),
            link.replace("dub", "sub"), link.replace("/12?", "/13?"),
            link.replace("anixo", "user@anixo"), "$link&server=3")) assertNull(route(bad))
    }

    @Test fun detectManifestWithoutConfusingQueryStrings() {
        assertEquals("application/dash+xml", manifestMime("https://example.org/video.MPD?x=1"))
        assertEquals("application/x-mpegURL", manifestMime("https://example.org/movie.m3u8"))
        assertNull(manifestMime("https://example.org/embed?url=video.mpd"))
        assertNull(manifestMime("https://example.org/movie.mp4"))
    }

    @Test fun engineCycleReturnsToAuto() {
        assertEquals(TvEngine.AUTO, TvEngine.AUTO.next().next().next())
    }
}
