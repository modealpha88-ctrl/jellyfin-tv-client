package org.phoenicx.nova.data

import org.junit.Assert.*
import org.junit.Test

class EpisodeNavigationTest {
    @Test fun adjacentUsesAvailableNumbersAndStopsAtBoundaries() {
        val episodes = listOf("5", "1", "2.5", "3", "4").map {
            HubEpisode(it.toBigDecimal(), it, it == "1", it == "5")
        }
        assertEquals("5", episodes.adjacent("1.0".toBigDecimal(), true)?.title)
        assertEquals("1", episodes.adjacent("5".toBigDecimal(), false)?.title)
        assertNull(episodes.adjacent("5".toBigDecimal(), true))
        assertNull(episodes.adjacent("1".toBigDecimal(), false))
    }
}
