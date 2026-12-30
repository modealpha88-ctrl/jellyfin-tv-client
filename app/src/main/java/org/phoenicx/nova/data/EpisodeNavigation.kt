package org.phoenicx.nova.data

import java.math.BigDecimal

internal fun List<HubEpisode>.adjacent(current: BigDecimal, forward: Boolean): HubEpisode? {
    val playable = filter { it.number.signum() > 0 && it.number < BigDecimal("10000") &&
        it.number.stripTrailingZeros().scale() <= 0 && (it.sub || it.dub) }
    return if (forward) playable.filter { it.number > current }.minByOrNull { it.number }
        else playable.filter { it.number < current }.maxByOrNull { it.number }
}
