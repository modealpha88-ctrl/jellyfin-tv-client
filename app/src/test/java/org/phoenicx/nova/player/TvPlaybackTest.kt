package org.phoenicx.nova.player

import org.junit.Assert.*
import org.junit.Test

class TvPlaybackTest {
    @Test fun rejectHtmlBeforeParsingMedia() {
        assertFalse(acceptsMediaResponse("Text/HTML; charset=utf-8"))
        assertFalse(acceptsMediaResponse("application/xhtml+xml"))
        for (type in listOf("video/mp4", "application/vnd.apple.mpegurl", "text/vtt", "application/octet-stream"))
            assertTrue(acceptsMediaResponse(type))
    }

    @Test fun onlyDirectSameOriginVideoIsEligible() {
        val origin = "https://anixo.buzz"
        for (path in listOf("film.mp4", "index.m3u8?quality=1", "manifest.mpd"))
            assertTrue(eligibleVideo("$origin/$path", origin))
        for (url in listOf("$origin/embed/ani/1/2?file=movie.mp4", "blob:$origin/movie.mp4",
            "http://anixo.buzz/a.mp4", "https://anixo.buzz.evil.example/a.mp4",
            "https://user@anixo.buzz/a.mp4", "$origin:8443/a.mp4", "file:///movie.mp4",
            "https://127.0.0.1/a.mp4", "$origin/movie.mp4#fragment"))
            assertFalse(eligibleVideo(url, origin))
    }

    @Test fun preserveProtectedAndCaptionedVideo() {
        assertEquals("provider", tvVideoMode(false, false, false, true))
        assertEquals("provider", tvVideoMode(true, true, false, true))
        assertEquals("controls", tvVideoMode(true, false, true, true))
        assertEquals("controls", tvVideoMode(true, false, false, false))
        assertEquals("native", tvVideoMode(true, false, false, true))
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
