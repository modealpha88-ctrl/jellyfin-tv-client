package org.phoenicx.nova.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.phoenicx.nova.data.Item

class DetailMegaPlayActionTest {
    @Test fun movieUsesItsOwnIdAndSavedPosition() {
        val movie = Item("movie", "Fixture Movie", "Movie", playbackPositionTicks = 420000L)
        assertEquals(DetailMegaPlayAction("movie", 420000L), detailMegaPlayAction(movie, null))
    }

    @Test fun completedMovieStartsFromBeginning() {
        val movie = Item("movie", "Fixture Movie", "Movie", played = true, playbackPositionTicks = 420000L)
        assertEquals(DetailMegaPlayAction("movie", 0L), detailMegaPlayAction(movie, null))
    }

    @Test fun episodeUsesItsOwnIdAndSeriesUsesNextEpisode() {
        val series = Item("series", "Fixture Series", "Series")
        val episode = Item("episode", "Episode 1", "Episode", playbackPositionTicks = 50L)
        assertEquals(DetailMegaPlayAction("episode", 50L), detailMegaPlayAction(episode, null))
        assertEquals(DetailMegaPlayAction("episode", 50L), detailMegaPlayAction(series, episode))
        assertNull(detailMegaPlayAction(series, null))
    }

    @Test fun nonPlayableItemsDoNotExposeMegaPlay() {
        assertNull(detailMegaPlayAction(Item("collection", "Collection", "BoxSet"), null))
        assertNull(detailMegaPlayAction(Item("music", "Music", "Audio"), null))
    }
}
