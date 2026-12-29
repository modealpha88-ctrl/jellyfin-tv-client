package org.phoenicx.nova.player

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class EmbedSyncSampleTest {
    private fun state() = JSONObject().put("novaSync", true).put("syncGeneration", 9)
        .put("time", 0.0).put("duration", 3600.0).put("ready", true)
        .put("paused", true).put("ended", false).put("seeking", false)
    @Test fun initialZeroIsValidForGroupReadiness() {
        val sample = requireNotNull(EmbedSyncSample.parse(state(),9))
        assertEquals(0L,sample.positionMs)
        assertTrue(sample.ready)
    }
    @Test fun staleOrInvalidSamplesAreIgnored() {
        assertNull(EmbedSyncSample.parse(state(),8))
        assertNull(EmbedSyncSample.parse(state().put("time",4000.0),9))
        assertNull(EmbedSyncSample.parse(state().put("duration",10.0),9))
    }
    @Test fun bufferingAndSeekingAreNeverReady() {
        assertFalse(requireNotNull(EmbedSyncSample.parse(state().put("ready",false),9)).ready)
        assertFalse(requireNotNull(EmbedSyncSample.parse(state().put("seeking",true),9)).ready)
        assertFalse(requireNotNull(EmbedSyncSample.parse(state().put("ended",true),9)).ready)
    }
}
