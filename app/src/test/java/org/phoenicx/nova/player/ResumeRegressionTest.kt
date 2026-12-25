package org.phoenicx.nova.player

import org.junit.Assert.*
import org.junit.Test
import org.phoenicx.nova.data.Item
import org.phoenicx.nova.data.uniqueMovie

class ResumeRegressionTest {
    private val movie = Item("library-id", "Doomsday", "Movie", tmdbId = "123", imdbId = "tt1234567")

    @Test fun matchesOnlyOneAccessibleMovieByExactProviderId() {
        assertEquals(movie, uniqueMovie("123", listOf(movie)))
        assertEquals(movie, uniqueMovie("tt1234567", listOf(movie)))
        assertNull(uniqueMovie("124", listOf(movie)))
        assertNull(uniqueMovie("123", listOf(movie, movie.copy(id = "other"))))
        assertNull(uniqueMovie("123", listOf(movie.copy(type = "Series"))))
        assertNull(uniqueMovie("123", emptyList()))
        assertNull(uniqueMovie("Doomsday", listOf(movie)))
    }

    @Test fun acceptsClockAndNestedTimestampsButRejectsStartupAndReset() {
        val gate = EmbedResumeGate(6000000000L)
        val sample = EmbedProgress.parse("""{"novaSample":true,"type":"timeupdate","currentTime":612.5,"duration":7200}""")!!
        assertEquals(6125000000L, sample.ticks)
        val early = EmbedProgress.parse("""{"event":"playing","currentTime":2}""")!!
        assertFalse(gate.accept(early))
        assertTrue(gate.accept(sample))
        val paused = EmbedProgress.parse("""{"type":"PLAYER_EVENT","data":{"event":"pause","data":{"currentTime":617}}}""")!!
        assertEquals(6170000000L, paused.ticks)
        assertTrue(paused.paused)
        assertNull(EmbedProgress.parse("""{"type":"timeupdate","currentTime":0}"""))
        assertNull(EmbedProgress.parse("""{"type":"timeupdate","data":{"currentTime":999},"duration":200}"""))
    }

    @Test fun stopNotificationsRemainObservableAcrossNavigation() {
        val first = ResumeRefresh.revision.value
        ResumeRefresh.saved()
        assertTrue(ResumeRefresh.revision.value > first)
    }
}
