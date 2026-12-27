package org.phoenicx.nova.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal
import org.phoenicx.nova.data.resumeMark

class AnimePlaybackProgressTest {
    @Test fun resumeCardUsesLatestEpisodeAndTrackWithoutRevivingFinishedShows() {
        val older = org.phoenicx.nova.data.HubHistory(958, BigDecimal.ONE, false, true, "dub", BigDecimal("30"), "2026-12-01")
        val newer = older.copy(episode = BigDecimal("2"), language = "sub", updated = "2026-12-02")
        val profile = org.phoenicx.nova.data.HubProfile(emptyList(), listOf(newer, older), emptySet())
        assertEquals(newer, profile.resumeMark(958))
        assertNull(profile.resumeMark(9030))
        assertNull(profile.copy(history = listOf(older, newer.copy(watched = true))).resumeMark(958))
        assertNull(profile.copy(history = listOf(older.copy(position = null))).resumeMark(958))
    }

    @Test fun anixoJwClockAndDocumentSamplesSaveFinalPosition() {
        val tracker = AnimePlaybackProgress(null)
        val first = tracker.acceptTrustedMessage("""{"event":"timeupdate","type":"timeupdate","source":"jwplayer","currentTime":14.902554,"duration":1420.0021809999953}""",0)
        assertTrue(requireNotNull(first).writeNow)
        assertEquals(BigDecimal("14.902554"), tracker.finalUpdate()?.positionSeconds)
        tracker.acceptTrustedMessage("""{"type":"timeupdate","novaSample":true,"currentTime":78.472,"duration":1420}""",5000)
        assertEquals(BigDecimal("78.472"),tracker.finalUpdate()?.positionSeconds)
        assertTrue(requireNotNull(tracker.acceptTrustedMessage("""{"type":"ended","novaSample":true}""",6000)).ended)
        assertNull(tracker.finalUpdate())
    }

    @Test fun rejectUnidentifiedSamplesAndProtectShortResume() {
        val tracker = AnimePlaybackProgress(BigDecimal("8"))
        for (raw in listOf(
            """{"type":"timeupdate","currentTime":18,"duration":600}""",
            """{"type":"timeupdate","event":"timeupdate","source":"jwplayer","currentTime":1,"duration":600}""",
            """{"type":"timeupdate","novaSample":true,"currentTime":15,"duration":30}""",
            """{"type":"timeupdate","novaSample":true,"currentTime":15}"""
        )) assertNull(tracker.acceptTrustedMessage(raw,0))
        assertNull(tracker.finalUpdate())
    }

    @Test fun silentAndUntrustedPayloadShapesCannotStartProgress() {
        val tracker = AnimePlaybackProgress(null)
        val samples = listOf(
            """{"type":"aniembed:ready"}""", """{"type":"aniembed:error"}""", """{"type":"aniembed:ended"}""",
            """{"type":"play","currentTime":12}""", """{"type":"aniembed:play","currentTime":"12"}""",
            """{"type":"aniembed:timeupdate","currentTime":0}""",
            """{"type":"aniembed:timeupdate","currentTime":86401}""",
            """{"type":"aniembed:timeupdate","currentTime":1e-100000}""",
            """{"type":"aniembed:timeupdate","currentTime":12,"duration":11}""",
            """{"type":"aniembed:timeupdate","currentTime":12,"duration":"unknown"}""",
            " ".repeat(4097),
        )
        for (sample in samples) assertNull(tracker.acceptTrustedMessage(sample, 0))
        assertNull(tracker.finalUpdate())
    }

    @Test fun resumeKeepsTheOldPositionUntilManualSeekOrExplicitRestart() {
        val tracker = AnimePlaybackProgress(BigDecimal("100"))
        assertNull(tracker.acceptTrustedMessage(event("play", "5"), 0))
        assertNull(tracker.acceptTrustedMessage(event("timeupdate", "89.9"), 50))
        assertNull(tracker.finalUpdate())
        val resumed = requireNotNull(tracker.acceptTrustedMessage(event("timeupdate", "90"), 100))
        assertEquals(BigDecimal("90"), resumed.positionSeconds)
        assertTrue(resumed.writeNow)
        assertNull(tracker.acceptTrustedMessage(event("timeupdate", "2"), 200))
        assertEquals(BigDecimal("90"), tracker.finalUpdate()?.positionSeconds)

        tracker.allowRestartFromBeginning()
        assertNull(tracker.finalUpdate())
        assertEquals(BigDecimal("2"), tracker.acceptTrustedMessage(event("play", "2"), 300)?.positionSeconds)
    }

    @Test fun queuesFirstPeriodicPauseAndExactlyOneTerminalUpdate() {
        val tracker = AnimePlaybackProgress(null)
        val first = requireNotNull(tracker.acceptTrustedMessage(event("play", "12.5"), 0))
        assertTrue(first.playing)
        assertTrue(first.writeNow)

        val early = requireNotNull(tracker.acceptTrustedMessage(event("timeupdate", "14"), 14999))
        assertFalse(early.writeNow)
        assertEquals(BigDecimal("14"), tracker.finalUpdate()?.positionSeconds)

        val periodic = requireNotNull(tracker.acceptTrustedMessage(event("timeupdate", "16"), 15000))
        assertTrue(periodic.writeNow)

        val pause = requireNotNull(tracker.acceptTrustedMessage(event("pause", "20"), 16000))
        assertFalse(pause.playing)
        assertTrue(pause.writeNow)

        val end = requireNotNull(tracker.acceptTrustedMessage("""{"type":"aniembed:ended"}""", 17000))
        assertEquals(BigDecimal("20"), end.positionSeconds)
        assertTrue(end.ended)
        assertTrue(end.writeNow)
        assertNull(tracker.finalUpdate())
        assertNull(tracker.acceptTrustedMessage(event("pause", "21"), 18000))
        assertNull(tracker.acceptTrustedMessage("""{"type":"aniembed:ended"}""", 18001))
    }

    @Test fun confirmsPlaybackWithoutReplacingPendingResume() {
        val tracker = AnimePlaybackProgress(BigDecimal("100"))
        assertFalse(tracker.hasPlayback)
        assertTrue(tracker.awaitingResume)
        assertNull(tracker.acceptTrustedMessage(event("play", "5"), 0))
        assertTrue(tracker.hasPlayback)
        assertTrue(tracker.awaitingResume)
        assertNull(tracker.finalUpdate())
        assertTrue(requireNotNull(tracker.acceptTrustedMessage(event("timeupdate", "100"), 100)).writeNow)
        assertFalse(tracker.awaitingResume)
    }

    @Test fun tvFailoverProtectsProgressUntilPlaybackRecovers() {
        val tracker = AnimePlaybackProgress(null)
        tracker.acceptTrustedMessage(event("play", "300"), 0)
        tracker.protectForFailover()
        assertNull(tracker.acceptTrustedMessage(event("timeupdate", "35"), 16000))
        assertNull(tracker.acceptTrustedMessage("""{"type":"aniembed:ended"}""", 17000))
        assertEquals(BigDecimal("300"), tracker.finalUpdate()?.positionSeconds)
        assertTrue(tracker.awaitingResume)
        assertEquals(BigDecimal("301"), tracker.acceptTrustedMessage(event("play", "301"), 18000)?.positionSeconds)
        assertFalse(tracker.awaitingResume)
    }

    private fun event(type: String, position: String) =
        """{"type":"aniembed:$type","currentTime":$position,"duration":600}"""
}
