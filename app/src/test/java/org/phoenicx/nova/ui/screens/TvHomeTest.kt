package org.phoenicx.nova.ui.screens

import org.junit.Assert.*
import org.junit.Test

class TvHomeTest {
    @Test fun demandStartsSmallAndPaginatesBeforeTheLastRow() {
        assertEquals(3, tvPageSize(12, 0, -1))
        assertEquals(0, tvPageSize(9, 5, 0))
        assertEquals(3, tvPageSize(9, 5, 4))
        assertEquals(1, tvPageSize(1, 12, 14))
        assertEquals(0, tvPageSize(0, 0, 0))
    }

    @Test fun shortOrEmptyRowsCannotStrandTheRestOfTheCatalog() {
        var remaining = 13
        while (remaining > 0) {
            val take = tvPageSize(remaining, 0, 1)
            assertTrue(take in 1..3)
            remaining -= take
        }
        assertEquals(0, remaining)
    }

    @Test fun tvArtworkUsesPhysicalPixelsAndCapsOversizedRequests() {
        assertEquals(240, tvArtWidth(140, 1.5f, 360))
        assertEquals(360, tvArtWidth(200, 3f, 360))
        assertEquals(480, tvArtWidth(300, 1.5f, 640))
    }
}
