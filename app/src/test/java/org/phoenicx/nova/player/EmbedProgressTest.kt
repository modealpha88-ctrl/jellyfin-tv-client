package org.phoenicx.nova.player

import org.junit.Assert.*
import org.junit.Test

class EmbedProgressTest {
    @Test fun parsesActualTimestampAndConvertsSecondsToTicks() {
        val event = EmbedProgress.parse("""{"source":"vidspark-player","type":"timeupdate","currentTime":3262.5,"duration":7479}""")
        assertEquals(32625000000L, event?.ticks)
        assertEquals(false, event?.paused)
    }
    @Test fun rejectsStartupZeroAndUnrelatedMessages() {
        assertNull(EmbedProgress.parse("""{"type":"timeupdate","currentTime":0,"duration":7479}"""))
        assertNull(EmbedProgress.parse("""{"type":"advertisement","currentTime":30}"""))
        assertNull(EmbedProgress.parse("""{"type":"timeupdate","currentTime":100,"duration":20}"""))
        assertNull(EmbedProgress.parse("""{"type":"timeupdate"}"""))
    }
    @Test fun protectsSavedPositionUntilResumeAndAllowsBackwardSeekAfterward() {
        val gate = EmbedResumeGate(32_620_000_000L)
        assertFalse(gate.accept(EmbedProgress(10_000_000L, false, false)))
        assertTrue(gate.accept(EmbedProgress(32_620_000_000L, false, false)))
        assertTrue(gate.accept(EmbedProgress(12_000_000_000L, false, true)))
    }
    @Test fun acceptsNewPlaybackAndNestedPause() {
        val event = EmbedProgress.parse("""{"event":"pause","data":{"currentTime":12.5,"duration":90}}""")!!
        assertTrue(EmbedResumeGate(0).accept(event))
        assertTrue(event.paused)
        assertTrue(event.immediate)
    }
}
