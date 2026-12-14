package com.buco7854.opentv.core.repo

import com.buco7854.opentv.core.model.Channel
import com.buco7854.opentv.core.model.ChannelKind
import com.buco7854.opentv.core.storage.ChannelStore

data class EpisodeNeighbors(val previous: Channel? = null, val next: Channel? = null)

/** Uses the same catalog ordering as the series screen, across seasons. */
suspend fun ChannelStore.episodeNeighbors(channel: Channel): EpisodeNeighbors {
    val seriesKey = channel.seriesKey ?: return EpisodeNeighbors()
    if (channel.kind != ChannelKind.SERIES) return EpisodeNeighbors()
    val episodes = episodes(channel.playlistId, seriesKey)
    val index = episodes.indexOfFirst { it.id == channel.id }
    if (index < 0) return EpisodeNeighbors()
    return EpisodeNeighbors(episodes.getOrNull(index - 1), episodes.getOrNull(index + 1))
}
