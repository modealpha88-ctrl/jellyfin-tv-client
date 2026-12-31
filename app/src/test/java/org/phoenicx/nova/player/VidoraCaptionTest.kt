package org.phoenicx.nova.player

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class VidoraCaptionTest {
    @Test fun cueOverlapAndBoundary() {
        val cues = VidoraCaptionCore.parseVtt("WEBVTT\n\n00:01.000 --> 00:03.000\nHello &amp; goodbye\n\n00:02.000 --> 00:04.000\nSecond\n")
        assertEquals("Hello & goodbye\nSecond", VidoraCaptionCore.at(cues, 2.5))
        assertEquals("Second", VidoraCaptionCore.at(cues, 3.0))
        assertEquals("", VidoraCaptionCore.at(cues, 4.0))
    }
    @Test fun clockStopsExtrapolatingAndDelayIsBounded() {
        val playing = CaptionSample(10.0, 1000, true)
        assertEquals(11.0, VidoraCaptionCore.clock(playing, 2000)!!, 0.001)
        assertEquals(12.0, VidoraCaptionCore.clock(playing, 3900)!!, 0.001)
        assertNull(VidoraCaptionCore.clock(playing, 4100))
        assertEquals(10.0, VidoraCaptionCore.clock(playing.copy(playing=false), 9900)!!, 0.001)
        assertEquals(17.0, VidoraCaptionCore.delayed(20.0, 3.0), 0.001)
        assertEquals(0.0, VidoraCaptionCore.delayed(30.0, 100.0), 0.001)
    }
    @Test fun identityAndErrorClipValidation() {
        val id = VidoraCaptionCore.identity("https://vidora.ac/tv/1622/9/2")!!
        fun event(episode: Int, duration: Double, time: Double = 30.0, event: String = "timeupdate") =
            JSONObject().put("type","PLAYER_EVENT").put("data",JSONObject().put("mediaType","tv")
                .put("tmdbId",1622).put("season",9).put("episode",episode).put("duration",duration).put("currentTime",time).put("event",event))
        assertNull(VidoraCaptionCore.event(id, event(3,2600.0)))
        assertNull(VidoraCaptionCore.event(id, event(2,64.084058)))
        assertNull(VidoraCaptionCore.event(id, event(2,64.0)))
        assertNull(VidoraCaptionCore.event(id, event(2,2600.0,3000.0)))
        assertEquals(30.0,VidoraCaptionCore.event(id,event(2,2600.0))!!.time,0.001)
        assertEquals("ended",VidoraCaptionCore.event(id,event(2,2600.0,2600.0,"ended"))!!.kind)
        assertNull(VidoraCaptionCore.identity("https://vidora.ac.evil.test/tv/1622/9/2"))
        assertNull(VidoraCaptionCore.identity("https://vidora.ac/tv/1622/9/2/extra"))
    }
    @Test fun safeCacheUrlRequiresExactHostAndTicket() {
        val ticket = "a".repeat(64)
        assertTrue(VidoraCaptionCore.validTrackUrl("https://silvrflix.devs.surf/silvrflix/subtitles/$ticket.vtt"))
        assertFalse(VidoraCaptionCore.validTrackUrl("https://silvrflix.devs.surf.evil.test/silvrflix/subtitles/$ticket.vtt"))
        assertFalse(VidoraCaptionCore.validTrackUrl("https://silvrflix.devs.surf/silvrflix/subtitles/$ticket.vtt?x=1"))
    }
}
