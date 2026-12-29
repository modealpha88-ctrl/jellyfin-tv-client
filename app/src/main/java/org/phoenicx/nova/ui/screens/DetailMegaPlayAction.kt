package org.phoenicx.nova.ui.screens

import org.phoenicx.nova.data.Item

/** The same explicit MegaPlay entry point for phone, tablet and TV. */
internal data class DetailMegaPlayAction(val itemId: String, val startTicks: Long)

internal fun detailMegaPlayAction(item: Item, nextUp: Item?): DetailMegaPlayAction? {
    val target = if (item.isSeries) nextUp else item
    if (target == null || (!target.isEpisode && target.type != "Movie")) return null
    return DetailMegaPlayAction(
        target.id,
        if (target.played) 0L else target.playbackPositionTicks.coerceAtLeast(0L),
    )
}
