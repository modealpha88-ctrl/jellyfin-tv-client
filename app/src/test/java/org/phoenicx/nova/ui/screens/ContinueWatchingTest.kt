package org.phoenicx.nova.ui.screens

import org.junit.Assert.*
import org.junit.Test
import org.phoenicx.nova.data.Item
import androidx.compose.foundation.lazy.LazyListState

class ContinueWatchingTest {
    private val movie = Item("movie", "Movie", "Movie", playbackPositionTicks = 784720000L)
    private val episode = Item("episode", "Pilot", "Episode", seriesName = "Series",
        parentIndexNumber = 1, indexNumber = 1, playbackPositionTicks = 667120000L)

    @Test fun episodePrependedAheadOfAnExistingMovieIsVisibleOnReturn() {
        for (tv in listOf(false, true)) {
            val home = HomeState(tv)
            home.applyPlayback(1, listOf(movie))
            home.rowStates["resume"] = LazyListState(1, 48)
            home.rowStates["m"] = LazyListState(3, 12)
            home.lastFocusKey = "resume/movie"
            assertTrue(home.applyPlayback(2, listOf(episode, movie, episode)))
            assertEquals(listOf(episode, movie), home.rows.single().items)
            assertEquals(0, home.rowState("resume").firstVisibleItemIndex)
            assertEquals(0, home.rowState("resume").firstVisibleItemScrollOffset)
            assertEquals("resume/episode", home.lastFocusKey)
            assertEquals(667120000L, home.focusedItem?.playbackPositionTicks)
            assertEquals(3, home.rowState("m").firstVisibleItemIndex)
        }
    }

    @Test fun olderOrDuplicateUpdatesCannotDisplaceNewerProgress() {
        val home = HomeState(false)
        home.applyPlayback(3, listOf(episode))
        assertFalse(home.applyPlayback(2, listOf(movie)))
        assertFalse(home.applyPlayback(3, emptyList()))
        assertEquals(episode, home.rows.single().items.single())
        assertTrue(home.applyPlayback(4, emptyList()))
        assertTrue(home.rows.isEmpty())
    }
}
