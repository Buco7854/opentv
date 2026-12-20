package com.buco7854.opentv.ui.home

import com.buco7854.opentv.AppGraph
import com.buco7854.opentv.contract.ChannelDto
import com.buco7854.opentv.core.log.rethrowCancellation
import com.buco7854.opentv.core.model.ChannelKind
import com.buco7854.opentv.hub.HubClient
import com.buco7854.opentv.hub.HubEndpoints
import com.buco7854.opentv.hub.HubUnauthorizedException
import com.buco7854.opentv.source.CatalogItem
import com.buco7854.opentv.source.CatalogResumePoint
import com.buco7854.opentv.source.ContentRef
import com.buco7854.opentv.source.SourceId
import com.buco7854.opentv.source.toCatalogItem
import com.buco7854.opentv.source.valueOrNull
import com.buco7854.opentv.ui.components.isWatched
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first

private const val ROW_SIZE = 6

// Room row ids change when the catalog is refreshed. Key by the same durable
// identity as playback progress, always inside a single selected source.
internal val ContentRef.homeKey: String
    get() = when (this) {
        is ContentRef.LocalUrl -> url
        is ContentRef.HubContent -> contentId
    }

internal data class HomeTitle(val item: CatalogItem, val remainingMs: Long? = null, val description: String? = null)

internal data class HomeFeed(
    val source: SourceId,
    val recent: List<HomeTitle> = emptyList(),
    val movies: List<HomeTitle> = emptyList(),
    val live: List<CatalogItem> = emptyList(),
    val favorites: Set<String>? = null,
    val loading: Boolean = true,
    val loadingLive: Boolean = loading,
    val signedOut: Boolean = false,
    val failed: Boolean = false,
) {
    val featured: List<HomeTitle>
        get() = (recent + movies).distinctBy { it.item.ref.homeKey }.take(3)
            .ifEmpty { if (loading) emptyList() else live.take(3).map { HomeTitle(it) } }
}

internal fun incomplete(points: List<CatalogResumePoint>): List<CatalogResumePoint> =
    points.asSequence()
        .filter { it.positionMs > 0 && it.progress != null && !isWatched(it.progress) }
        .sortedByDescending { it.updatedMs }
        .distinctBy { it.ref.homeKey }
        .toList()

internal data class HomeFavorites(val keys: Set<String>, val live: List<CatalogItem>)

/**
 * The resume list contains references, not titles. Resolve only the newest
 * unfinished entries. No provider, metadata enrichment or guide call is needed
 * to display a title. The server resume list spans every entitled playlist.
 */
internal class HomeCatalog(private val graph: AppGraph, private val source: SourceId) {
    private val gateway = graph.catalogFor(source)

    private suspend fun client(hub: SourceId.Hub) = checkNotNull(graph.hubs.clientFor(hub.hubId))

    private fun ChannelDto.item(client: HubClient, progress: Float? = null) =
        toCatalogItem(progress, logo?.let { HubEndpoints.image(client.baseUrl, it) })

    suspend fun recent(): List<HomeTitle> = when (source) {
        is SourceId.LocalPlaylist -> {
            val points = incomplete(graph.storage.resume.getAll().map {
                CatalogResumePoint(ContentRef.LocalUrl(it.url, 0), it.positionMs, it.durationMs, it.updatedMs)
            })
            // Two bounded batch queries instead of checking each resume URL in Room.
            val urls = points.take(100).map { it.ref.homeKey }
            if (urls.isEmpty()) emptyList() else {
                val rows = listOf(ChannelKind.MOVIE, ChannelKind.SERIES).flatMap { kind ->
                    graph.storage.channels.observeByUrls(source.playlistId, kind, urls).first()
                }.associateBy { it.url }
                points.mapNotNull { point ->
                    rows[point.ref.homeKey]?.let { channel ->
                        HomeTitle(channel.toCatalogItem(point.progress), point.durationMs - point.positionMs, channel.description)
                    }
                }.take(ROW_SIZE)
            }
        }
        is SourceId.Hub -> {
            val hub = client(source)
            val points = hub.call { resume(it) }.map {
                CatalogResumePoint(ContentRef.HubContent(it.contentId), it.positionMs, it.durationMs, it.updatedMs, it.watched)
            }
            coroutineScope {
                incomplete(points).take(ROW_SIZE).map { point ->
                    async {
                        val channel = try {
                            hub.call { content(it, point.ref.homeKey) }
                        } catch (e: Exception) {
                            e.rethrowCancellation()
                            if (e is HubUnauthorizedException) throw e
                            // A removed title should not suppress the rest of the row.
                            return@async null
                        }
                        if (channel.playlistId != source.playlistId || channel.kind == ChannelKind.LIVE) null
                        else HomeTitle(channel.item(hub, point.progress), point.durationMs - point.positionMs, channel.description)
                    }
                }.awaitAll().filterNotNull()
            }
        }
        is SourceId.HubConnection -> emptyList()
    }

    suspend fun favorites(): HomeFavorites = when (source) {
        is SourceId.LocalPlaylist -> {
            val favorites = graph.storage.favorites.getAll(source.playlistId)
            val urls = favorites.filter { it.kind == ChannelKind.LIVE }.map { it.key }.take(ROW_SIZE)
            val live = if (urls.isEmpty()) emptyList() else {
                val rows = graph.storage.channels.observeByUrls(source.playlistId, ChannelKind.LIVE, urls)
                    .first().associateBy { it.url }
                urls.mapNotNull { rows[it]?.toCatalogItem() }
            }
            HomeFavorites(favorites.mapTo(mutableSetOf()) { it.key }, live)
        }
        is SourceId.Hub -> {
            val hub = client(source)
            val favorites = hub.call { favoritesResolved(it, source.playlistId) }
            HomeFavorites(
                (favorites.live + favorites.movies).mapTo(mutableSetOf()) { it.contentId },
                favorites.live.take(ROW_SIZE).map { it.item(hub) },
            )
        }
        is SourceId.HubConnection -> HomeFavorites(emptySet(), emptyList())
    }

    suspend fun firstPage(kind: Int): List<CatalogItem> {
        val group = checkNotNull(gateway.groups(kind).valueOrNull()).firstOrNull { it.count > 0 }
            ?: return emptyList()
        val limit = if (kind == ChannelKind.LIVE) ROW_SIZE else 3
        if (source is SourceId.Hub) {
            // The general catalog listing also loads all resume points for a
            // progress overlay. Home has already requested them independently.
            val hub = client(source)
            return hub.call { channels(it, source.playlistId, kind, group.name, 0, limit) }.items.map {
                CatalogItem(
                    ref = ContentRef.HubContent(it.contentId),
                    title = it.name,
                    imageUrl = it.logo?.let { token -> HubEndpoints.image(hub.baseUrl, token) },
                    kind = it.kind,
                    group = group.name,
                    tvgId = it.tvgId,
                )
            }
        }
        return checkNotNull(gateway.channels(kind, group.name, limit = limit).valueOrNull()).items
    }

    suspend fun withGuide(items: List<CatalogItem>): List<CatalogItem> {
        val ids = items.mapNotNull { it.tvgId }.toSet()
        if (ids.isEmpty()) return items
        val now = gateway.nowAiring(ids).valueOrNull() ?: return items
        return items.map { it.copy(nowAiring = now[it.tvgId]) }
    }
}
