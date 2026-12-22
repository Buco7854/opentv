package com.buco7854.opentv.server

import com.buco7854.opentv.contract.*
import com.buco7854.opentv.core.log.ProviderSecrets
import com.buco7854.opentv.core.log.rethrowCancellation
import com.buco7854.opentv.core.model.ChannelKind
import com.buco7854.opentv.core.model.Playlist
import com.buco7854.opentv.core.model.SeriesGroup
import com.buco7854.opentv.core.repo.AccountInfoResult
import com.buco7854.opentv.core.repo.AccountRepository
import com.buco7854.opentv.core.repo.EpgRepository
import com.buco7854.opentv.core.repo.PlaylistRepository
import com.buco7854.opentv.core.repo.RefreshBackoff
import com.buco7854.opentv.core.repo.RefreshSchedule
import com.buco7854.opentv.core.repo.dueFor
import com.buco7854.opentv.core.repo.XtreamRepository
import com.buco7854.opentv.core.repo.XtreamUnreachableException
import com.buco7854.opentv.core.repo.xtreamSeriesKey
import com.buco7854.opentv.core.storage.SEARCH_RESULTS_PER_KIND
import com.buco7854.opentv.core.storage.Storage
import com.buco7854.opentv.core.util.nowMs
import com.buco7854.opentv.core.xtream.XtreamAuthException
import com.buco7854.opentv.serverdata.db.PlaylistDeletionRow
import com.buco7854.opentv.serverdata.db.OpenTvServerDatabase
import com.buco7854.opentv.serverdata.db.deleteCatalogPlaylist
import com.buco7854.opentv.serverdata.db.favoriteSeriesListings
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Playlist/catalog use cases with explicit actor and entitlement checks. */
class PlaylistApplicationService(
    private val storage: Storage,
    private val playlists: PlaylistRepository,
    private val epg: EpgRepository,
    private val xtream: XtreamRepository,
    private val account: AccountRepository,
    private val cipher: StreamCipher,
    private val auth: AuthService,
    private val content: ContentIdentityService,
    private val activity: UserActivityService,
    private val userDatabase: OpenTvServerDatabase,
    private val downloads: DownloadManager,
    private val cleanup: UserStateCleanupCoordinator = NoopUserStateCleanupCoordinator,
    private val schedules: PlaylistScheduleStore = InMemoryPlaylistScheduleStore(),
    /** Scheduled maintenance yields to playback, within the scheduler's starvation bound. */
    playbackBusy: () -> Boolean = { false },
    clock: ServerClock = ServerClock.SYSTEM,
) : AutoCloseable {
    private data class RefreshJob(
        val playlistId: Long,
        val status: String,
        val result: PlaylistRefreshResultDto? = null,
    )

    private val refreshBackoff = RefreshBackoff()
    private val refreshes = PlaylistRefreshCoordinator(refreshBackoff, clock, ::executeRefresh)
    private val scheduler = PlaylistRefreshScheduler(
        storage, schedules, refreshes, refreshBackoff, playbackBusy, clock,
    )
    private val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val refreshJobsMutex = Mutex()
    private val refreshJobs = LinkedHashMap<String, RefreshJob>()

    suspend fun list(actor: Actor): List<PlaylistDto> {
        val access = auth.playlistAccess(actor)
        return storage.playlists.getAll()
            .filter { access.allows(it.id) }
            .map(Playlist::toApiDto)
    }

    suspend fun create(actor: Actor, request: PlaylistUpsertRequest): PlaylistDto {
        requireAdmin(actor)
        val id = when (request.mode) {
            "xtream" -> playlists.addFromXtream(
                request.name, request.server, request.username, request.password,
            )
            "url" -> playlists.addFromUrl(request.name, request.url, request.epgUrl)
            "file" -> playlists.importFromLines(request.name, request.content.lineSequence())
            else -> throw IllegalArgumentException("Unknown mode")
        }
        content.reconcilePlaylist(id)
        val created = playlist(id)
        // The catalog is ready. Don't hold the response behind a provider's first guide download.
        if (created.epgUrl != null) {
            refreshes.submit(RefreshRequest(id, catalog = false, guide = true))
        }
        return created.toApiDto()
    }

    suspend fun edit(actor: Actor, id: Long): PlaylistEditDto {
        requireAdmin(actor)
        return playlist(id).toEditDto()
    }

    suspend fun update(actor: Actor, id: Long, request: PlaylistUpdateRequest): PlaylistDto {
        requireAdmin(actor)
        content.updatePlaylist(id) {
            val existing = playlist(id)
            request.requireApplicableTo(existing.mode)
            when (existing.mode) {
                "xtream" -> playlists.updateXtream(
                    id,
                    request.name.orKeeping(existing.name),
                    request.server.orKeeping(existing.xtreamBase),
                    request.username.orKeeping(existing.xtreamUser),
                    request.password.orKeeping(existing.xtreamPass),
                )
                "url" -> playlists.updateUrl(
                    id,
                    request.name.orKeeping(existing.name),
                    request.url.orKeeping(existing.url),
                    request.epgUrl.orKeeping(existing.epgUrl),
                )
                "file" -> if (!request.content.isNullOrBlank()) {
                    val replacement = requireNotNull(request.content)
                    playlists.replaceFromLines(
                        id,
                        request.name.orKeeping(existing.name),
                        replacement.lineSequence(),
                    )
                } else {
                    playlists.rename(id, request.name.orKeeping(existing.name))
                }
                else -> throw IllegalArgumentException("Unknown mode")
            }
        }
        return playlist(id).toApiDto()
    }

    suspend fun delete(actor: Actor, id: Long) {
        requireAdmin(actor)
        userDatabase.maintenance().beginPlaylistDeletion(
            PlaylistDeletionRow(id, System.currentTimeMillis()),
        )
        completePlaylistDeletion(id)
    }

    suspend fun deleteInfo(actor: Actor, id: Long): PlaylistDeleteInfoDto {
        requireAdmin(actor)
        val playlist = playlist(id)
        return PlaylistDeleteInfoDto(
            id = playlist.id,
            name = playlist.name,
            warning = "\"${playlist.name}\" and its cached guide data will be removed, " +
                "along with every user's favorites, watch progress and downloads for it. " +
                "This cannot be undone.",
            effects = listOf(
                PlaylistDeleteEffect.CACHED_GUIDE_DATA,
                PlaylistDeleteEffect.USER_FAVORITES,
                PlaylistDeleteEffect.USER_WATCH_PROGRESS,
                PlaylistDeleteEffect.USER_DOWNLOADS,
            ),
        )
    }

    suspend fun reconcilePendingDeletions() {
        userDatabase.maintenance().pendingPlaylistDeletions().forEach {
            completePlaylistDeletion(it.playlistId)
        }
        // A process can die after a channel swap commits but before identity reconciliation.
        // Rebind the stored catalog at startup without treating a partial swap as retirement.
        storage.playlists.getAll().forEach { content.repairPlaylist(it.id) }
    }

    suspend fun refresh(actor: Actor, id: Long, force: Boolean): PlaylistRefreshResultDto {
        requireAdmin(actor)
        playlist(id)
        val outcome = refreshes.run(manualRefresh(id, force)) { requireAdmin(actor) }
        return PlaylistRefreshResultDto(playlist(id).toApiDto(), outcome.catalogChanged, outcome.epgStatus)
    }

    /** Begin background maintenance. Bootstrap calls this once storage is consistent. */
    fun startScheduledMaintenance() = scheduler.start()

    suspend fun refreshState(actor: Actor, id: Long): PlaylistRefreshStateDto {
        requireAdmin(actor)
        return refreshState(playlist(id))
    }

    suspend fun updateSchedule(
        actor: Actor,
        id: Long,
        request: PlaylistScheduleDto,
    ): PlaylistRefreshStateDto {
        requireAdmin(actor)
        val schedule = validRefreshSchedule(
            request.intervalHours, request.guideIntervalHours, request.preferredHour,
        )
        playlist(id)
        schedules.setRefreshSchedule(id, schedule)
        // A deletion may have committed between the existence check and the write.
        val current = storage.playlists.get(id) ?: run {
            schedules.removeRefreshSchedule(id)
            throw ResourceNotFound("playlist")
        }
        return refreshState(current)
    }

    private fun refreshState(playlist: Playlist): PlaylistRefreshStateDto {
        val schedule = schedules.refreshSchedule(playlist.id)
        val due = schedule.dueFor(playlist, refreshBackoff.eligibleAt(playlist.id))
        return PlaylistRefreshStateDto(
            schedule = schedule.toDto(),
            lastRefreshedMs = playlist.lastRefreshedMs,
            guideLastRefreshedMs = playlist.epgLastRefreshedMs,
            nextRefreshMs = due.catalogMs,
            nextGuideMs = due.guideMs,
            running = refreshes.isRunning(playlist.id),
            failed = refreshes.lastFailed(playlist.id),
        )
    }

    private fun manualRefresh(id: Long, force: Boolean) =
        RefreshRequest(id, catalog = true, guide = true, force = force)

    /** The one refresh body shared by manual, creation and scheduled maintenance. */
    private suspend fun executeRefresh(request: RefreshRequest): RefreshOutcome {
        val id = request.playlistId
        val catalogChanged = if (request.catalog) {
            playlists.prepareRefresh(id, request.force, scheduled = request.scheduled)
                ?.let { prepared -> content.refreshPlaylist(id) { playlists.applyRefresh(prepared) } }
                ?: false
        } else false
        val epgStatus = when {
            !request.guide || storage.playlists.get(id)?.epgUrl == null ->
                PlaylistEpgRefreshStatus.NOT_CONFIGURED
            else -> try {
                epg.refresh(id, request.force, scheduled = request.scheduled)
                PlaylistEpgRefreshStatus.SUCCEEDED
            } catch (failure: Throwable) {
                failure.rethrowCancellation()
                PlaylistEpgRefreshStatus.FAILED
            }
        }
        return RefreshOutcome(
            catalogChanged,
            epgStatus,
            partialFailure = epgStatus == PlaylistEpgRefreshStatus.FAILED,
        )
    }

    suspend fun startRefresh(actor: Actor, id: Long, force: Boolean): PlaylistRefreshJobDto {
        requireAdmin(actor)
        playlist(id)
        val refreshId = UUID.randomUUID().toString()
        val queued = RefreshJob(id, PlaylistRefreshJobStatus.QUEUED)
        refreshJobsMutex.withLock {
            refreshJobs[refreshId] = queued
            pruneRefreshJobs()
        }
        val flight = refreshes.submit(manualRefresh(id, force)) {
            requireAdmin(actor)
            setRefreshJob(refreshId, queued.copy(status = PlaylistRefreshJobStatus.RUNNING))
        }
        // Only observes the shared flight; leaving or failing here never cancels the refresh.
        refreshScope.launch {
            try {
                val outcome = flight.await()
                val result = PlaylistRefreshResultDto(
                    playlist(id).toApiDto(), outcome.catalogChanged, outcome.epgStatus,
                )
                setRefreshJob(
                    refreshId,
                    queued.copy(
                        status = PlaylistRefreshJobStatus.SUCCEEDED,
                        result = result,
                    ),
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                refreshJobsMutex.withLock { refreshJobs.remove(refreshId) }
                throw cancelled
            } catch (_: Throwable) {
                setRefreshJob(
                    refreshId,
                    queued.copy(status = PlaylistRefreshJobStatus.FAILED),
                )
            }
        }
        return PlaylistRefreshJobDto(refreshId, queued.status, queued.result)
    }

    suspend fun refreshStatus(actor: Actor, id: Long, refreshId: String): PlaylistRefreshJobDto {
        requireAdmin(actor)
        val job = refreshJobsMutex.withLock { refreshJobs[refreshId] }
            ?.takeIf { it.playlistId == id }
            ?: throw ResourceNotFound("playlist refresh")
        return PlaylistRefreshJobDto(refreshId, job.status, job.result)
    }

    suspend fun clearProgress(actor: Actor, id: Long) = activity.clearResume(actor, id)

    suspend fun capabilities(actor: Actor, id: Long): PlaylistCapabilitiesDto {
        requireAccess(actor, id)
        val playlist = playlist(id)
        val operations = buildList {
            add(inAppOperation(PlaylistOperation.CLEAR_WATCH_PROGRESS))
            if (auth.hasCurrentAdminAuthority(actor)) {
                if (!playlist.isXtreamNative) {
                    add(inAppOperation(PlaylistOperation.CORRECT_CATEGORY_TYPE))
                }
                if (playlist.url != null || playlist.xtreamBase != null || playlist.epgUrl != null) {
                    add(inAppOperation(PlaylistOperation.REFRESH))
                }
                add(inAppOperation(PlaylistOperation.EDIT))
                add(inAppOperation(PlaylistOperation.DELETE))
                if (playlist.xtreamBase != null) {
                    add(inAppOperation(PlaylistOperation.VIEW_PROVIDER_ACCOUNT))
                }
            }
        }
        return PlaylistCapabilitiesDto(operations)
    }

    // Counts and categories must name the same published version as the rows they open.
    private suspend fun <T> readSummary(actor: Actor, id: Long, read: suspend () -> T): T {
        requireAccess(actor, id)
        return content.withStablePlaylist(id, read)
    }

    suspend fun detail(actor: Actor, id: Long): PlaylistDetailDto =
        readSummary(actor, id) {
            val playlist = playlist(id)
            val nativeXtream = playlist.isXtreamNative
            val seriesCount = if (nativeXtream) storage.xtreamSeries.count(id)
            else storage.channels.count(id, ChannelKind.SERIES)
            PlaylistDetailDto(
                playlist.toApiDto(),
                nativeXtream,
                storage.channels.count(id, ChannelKind.LIVE),
                storage.channels.count(id, ChannelKind.MOVIE),
                seriesCount,
            )
        }

    suspend fun groups(actor: Actor, id: Long, kind: Int): List<GroupCountDto> =
        readSummary(actor, id) {
            val groups = if (kind == ChannelKind.SERIES && playlist(id).isXtreamNative) {
                storage.xtreamSeries.categories(id)
            } else storage.channels.groups(id, kind)
            groups.map { it.toDto() }
        }

    suspend fun channels(
        actor: Actor,
        id: Long,
        kind: Int,
        group: String,
        page: ListingRequest,
    ): ChannelPageDto {
        requireAccess(actor, id)
        return content.withStablePlaylist(id) {
            val result = storage.channels.pageInGroup(
                id, kind, group, page.filter, page.limit, page.offset,
            )
            val identities = content.channelListings(result.items)
            ChannelPageDto(
                result.items.map {
                    it.toChannelListItemDto(
                        cipher,
                        requireNotNull(identities[it.id]).contentId,
                        actor.userId,
                    )
                },
                result.total,
                page.offset,
                page.limit,
            )
        }
    }

    suspend fun seriesGroups(
        actor: Actor,
        id: Long,
        group: String,
        page: ListingRequest,
    ): SeriesGroupPageDto {
        requireAccess(actor, id)
        return content.withStablePlaylist(id) {
            val result = storage.channels.pageSeriesInGroup(
                id, group, page.filter, page.limit, page.offset,
            )
            val identities = content.m3uSeriesIdentities(id, result.items)
            SeriesGroupPageDto(
                result.items.map {
                    it.toDto(
                        cipher,
                        requireNotNull(identities[it.seriesKey]).contentId,
                        actor.userId,
                        id,
                    )
                },
                result.total,
                page.offset,
                page.limit,
            )
        }
    }

    suspend fun xtreamSeries(
        actor: Actor,
        id: Long,
        category: String,
        page: ListingRequest,
    ): XtreamSeriesPageDto {
        requireAccess(actor, id)
        return content.withStablePlaylist(id) {
            val result = storage.xtreamSeries.pageInCategory(
                id, category, page.filter, page.limit, page.offset,
            )
            val identities = content.xtreamSeriesListingIdentities(result.items)
            XtreamSeriesPageDto(
                result.items.map {
                    it.toListItemDto(
                        cipher,
                        requireNotNull(identities[it.seriesId]).contentId,
                        actor.userId,
                    )
                },
                result.total,
                page.offset,
                page.limit,
            )
        }
    }

    suspend fun nowAiring(
        actor: Actor,
        id: Long,
        request: ChannelDecorationRequestDto,
    ): Map<String, ProgrammeDto> {
        requireAccess(actor, id)
        val tvgIds = request.validTvgIds()
        if (tvgIds.isEmpty()) return emptyMap()
        return userDatabase.guideDecorations().nowAiring(id, tvgIds, nowMs())
            .associate { row ->
                row.tvgId to ProgrammeDto(
                    row.id,
                    row.playlistId,
                    row.tvgId,
                    row.title,
                    row.description,
                    row.startMs,
                    row.endMs,
                )
            }
    }

    suspend fun guideIds(
        actor: Actor,
        id: Long,
        request: ChannelDecorationRequestDto,
    ): Set<String> {
        requireAccess(actor, id)
        val tvgIds = request.validTvgIds()
        if (tvgIds.isEmpty()) return emptySet()
        return userDatabase.guideDecorations().guideIds(id, tvgIds).toSet()
    }

    suspend fun search(actor: Actor, id: Long, query: String): SearchResultsDto {
        requireAccess(actor, id)
        return content.withStablePlaylist(id) {
            val term = query.trim().take(MAX_SEARCH_QUERY_CHARS)
            if (term.length < 2) return@withStablePlaylist SearchResultsDto()
            // A published WAL snapshot has one SQLite connection. Never issue concurrent
            // statements on it, even when the searches target separate FTS tables.
            val rows = storage.channels.search(id, term)
            val panelHits = storage.xtreamSeries.search(id, term)
            val m3uGroups = rows.filter { it.kind == ChannelKind.SERIES }
                .filterNot { it.seriesKey?.startsWith("xs:") == true }
                .groupBy { it.seriesKey ?: it.name }
                .map { (key, episodes) ->
                    SeriesGroup(
                        key,
                        episodes.size,
                        episodes.firstOrNull { it.logo != null }?.logo,
                        episodes.first().groupTitle,
                    )
                }
            val m3uIdentities = content.m3uSeriesIdentities(id, m3uGroups)
            val m3uSeries = m3uGroups.map { group ->
                SeriesHitDto(
                    requireNotNull(m3uIdentities[group.seriesKey]).contentId,
                    group.seriesKey,
                    group.count,
                    cipher.encryptOrNull(group.logo, actor.userId, id),
                    group.groupTitle,
                )
            }
            val panelIdentities = content.xtreamSeriesIdentities(panelHits)
            val panelSeries = panelHits.map {
                SeriesHitDto(
                    requireNotNull(panelIdentities[it.seriesId]).contentId,
                    it.name,
                    0,
                    cipher.encryptOrNull(it.cover, actor.userId, id),
                    it.categoryName,
                    it.seriesId.toString(),
                )
            }
            SearchResultsDto(
                live = channelDtos(actor, rows.filter { it.kind == ChannelKind.LIVE }),
                movies = channelDtos(actor, rows.filter { it.kind == ChannelKind.MOVIE }),
                series = (panelSeries + m3uSeries)
                    .sortedWith(seriesSearchComparator(term))
                    .take(SEARCH_RESULTS_PER_KIND),
            )
        }
    }

    suspend fun account(actor: Actor, id: Long, force: Boolean): AccountInfoDto {
        requireAdmin(actor)
        return when (val result = account.accountInfo(playlist(id), force)) {
            is AccountInfoResult.Fresh ->
                result.info.toDto(result.fetchedAtMs, stale = false)
            is AccountInfoResult.Stale ->
                result.info.toDto(result.fetchedAtMs, stale = true)
            is AccountInfoResult.Unavailable -> when (val cause = result.cause) {
                null -> throw ResourceNotFound("account", "No account API for this playlist")
                is XtreamAuthException -> throw cause
                else -> throw XtreamUnreachableException("Could not reach the provider account API")
            }
        }
    }

    suspend fun setGroupKind(actor: Actor, id: Long, request: GroupKindRequest) {
        // Admin, not merely granted. A category override is stored on the playlist and
        // re-applied at every refresh, so it changes what the catalog looks like for
        // everyone who can see it -- that is administration, however small the edit.
        requireAdmin(actor)
        require(!playlist(id).isXtreamNative) {
            "Native Xtream categories cannot be reclassified"
        }
        require(request.groupTitle.length <= MAX_GROUP_TITLE_CHARS) {
            "groupTitle must be at most $MAX_GROUP_TITLE_CHARS characters"
        }
        require(
            request.kind == null ||
                request.kind == ChannelKind.LIVE ||
                request.kind == ChannelKind.MOVIE ||
                request.kind == ChannelKind.SERIES,
        ) { "Unknown category type" }
        content.mutatePlaylist(id) {
            playlists.setGroupOverride(id, request.groupTitle, request.kind)
        }
    }

    suspend fun favorites(actor: Actor, id: Long): List<FavoriteDto> =
        activity.favorites(actor, id)

    suspend fun addFavorite(actor: Actor, id: Long, request: FavoriteRequest) {
        requireAccess(actor, id)
        require(content.identity(request.contentId).playlistId == id) {
            "Content does not belong to playlist"
        }
        activity.addFavorite(actor, request.contentId)
    }

    suspend fun removeFavorite(actor: Actor, id: Long, contentId: String) {
        requireAccess(actor, id)
        require(content.identity(contentId).playlistId == id) {
            "Content does not belong to playlist"
        }
        activity.removeFavorite(actor, contentId)
    }

    suspend fun resolvedFavorites(actor: Actor, id: Long): FavoritesResolvedDto {
        val result = resolveFavorites(actor, id)
        return FavoritesResolvedDto(result.live, result.movies, result.series.map { entry ->
            SeriesHitDto(entry.contentId, entry.seriesKey, entry.count, entry.logo, entry.groupTitle, entry.xtreamSeriesId)
        })
    }

    suspend fun resolvedFavorites(actor: Actor): UserFavoritesResolvedDto = resolveFavorites(actor, null)

    private suspend fun resolveFavorites(actor: Actor, id: Long?): UserFavoritesResolvedDto {
        val access = auth.playlistAccess(actor)
        if (id != null && !access.allows(id)) throw ForbiddenApiException()
        // Acquire only the sources the user has saved. Resolve bindings inside the
        // published generation. A concurrent save to a new source joins the next read.
        val sources = userDatabase.activity().favoriteIdentities(actor.userId)
            .map { it.playlistId }
            .filterTo(mutableSetOf()) { (id == null || it == id) && access.allows(it) }
        if (sources.isEmpty()) return UserFavoritesResolvedDto()
        return content.withStablePlaylists(sources) {
            val favorites = activity.authorizedFavorites(actor.userId, access).filter { it.playlistId in sources }
            resolveUserFavorites(actor, favorites, sources, id)
        }
    }

    private suspend fun resolveUserFavorites(
        actor: Actor,
        favorites: List<AuthorizedFavorite>,
        sources: Set<Long>,
        id: Long?,
    ): UserFavoritesResolvedDto {
        val channels = favorites.mapNotNull { it.currentChannelId }
            .distinct()
            .chunked(FAVORITE_RESOLUTION_BATCH_SIZE)
            .flatMap { storage.channels.getMany(it) }
            .associateBy { it.id }
        val resolved = favorites.mapNotNull { favorite ->
            channels[favorite.currentChannelId]
                ?.takeIf { it.playlistId == favorite.playlistId && it.kind == favorite.kind && it.kind != ChannelKind.SERIES }
                ?.let { favorite to it }
        }
        val series = if (favorites.any { it.kind == ChannelKind.SERIES }) {
            userDatabase.favoriteSeriesListings(actor.userId, id).filter { it.playlistId in sources }
        } else emptyList()
        fun entries(kind: Int) = resolved.filter { it.second.kind == kind }.map { (favorite, channel) ->
            channel.toDto(cipher, favorite.contentId, actor.userId)
        }
        val shows = series.map { entry ->
            UserFavoriteSeriesDto(
                contentId = entry.contentId,
                playlistId = entry.playlistId,
                seriesKey = entry.seriesKey,
                count = entry.count,
                logo = cipher.encryptOrNull(entry.logo, actor.userId, entry.playlistId),
                groupTitle = entry.groupTitle,
                xtreamSeriesId = entry.xtreamSeriesId,
            )
        }
        return UserFavoritesResolvedDto(entries(ChannelKind.LIVE), entries(ChannelKind.MOVIE), shows)
    }

    suspend fun episodes(
        actor: Actor,
        id: Long,
        seriesKey: String,
        season: Int?,
        page: ListingRequest,
    ): EpisodePageDto {
        requireAccess(actor, id)
        return content.withStablePlaylist(id) {
            val result = storage.channels.pageEpisodes(
                id, seriesKey, season, page.limit, page.offset,
            )
            val seasons = storage.channels.episodeSeasons(id, seriesKey)
            val identities = content.channelListings(result.items)
            EpisodePageDto(
                result.items.map {
                    it.toEpisodeListItemDto(
                        cipher,
                        requireNotNull(identities[it.id]).contentId,
                        actor.userId,
                    )
                },
                result.total,
                page.offset,
                page.limit,
                seasons,
                if (result.total > 0 || seasons.isNotEmpty()) {
                    content.m3uSeries(id, seriesKey).contentId
                } else null,
                result.items.firstOrNull()?.groupTitle,
            )
        }
    }

    /** Episode pages only need the parent title and cast. Never refresh the panel or load its episodes here. */
    suspend fun xtreamSeriesSummary(actor: Actor, id: Long, seriesId: Long): XtreamSeriesDto {
        requireAccess(actor, id)
        return content.withStablePlaylist(id) { seriesSummary(actor, id, seriesId) }
    }

    private suspend fun seriesSummary(actor: Actor, id: Long, seriesId: Long): XtreamSeriesDto {
        val series = storage.xtreamSeries.get(id, seriesId) ?: throw ResourceNotFound("series")
        return series.toDto(cipher, content.xtreamSeries(series).contentId, actor.userId)
    }

    suspend fun xtreamSeriesDetail(actor: Actor, id: Long, seriesId: Long): XtreamSeriesDetailDto {
        requireAccess(actor, id)
        val failure = try {
            xtream.ensureEpisodes(id, seriesId, withCatalogWrite = { commit ->
                content.mutatePlaylist(id) {
                    // Once admitted, complete the local swap and rebind together even if the
                    // requesting tab leaves. Provider work remains cancellable outside the gate.
                    withContext(NonCancellable) {
                        try {
                            commit()
                            content.channels(storage.channels.episodes(id, xtreamSeriesKey(seriesId)))
                        } catch (failure: Throwable) {
                            try {
                                content.repairPlaylist(id)
                            } catch (repairFailure: Throwable) {
                                failure.addSuppressed(repairFailure)
                            }
                            throw failure
                        }
                    }
                }
            })
            null
        } catch (error: Exception) {
            error.rethrowCancellation()
            error
        }
        requireAccess(actor, id)
        return content.withStablePlaylist(id) {
            val series = seriesSummary(actor, id, seriesId)
            val episodes = storage.channels.episodes(id, xtreamSeriesKey(seriesId))
            XtreamSeriesDetailDto(
                series,
                channelDtos(actor, episodes),
                failure?.let { "Couldn't load episodes: ${ProviderSecrets.redact(it)}" }
                    ?.takeIf { episodes.isEmpty() },
            )
        }
    }

    private suspend fun channelDtos(
        actor: Actor,
        rows: List<com.buco7854.opentv.core.model.Channel>,
    ): List<ChannelDto> {
        val identities = content.channels(rows)
        return rows.map {
            it.toDto(cipher, requireNotNull(identities[it.id]).contentId, actor.userId)
        }
    }

    private suspend fun requireAccess(actor: Actor, id: Long) {
        if (!auth.hasPlaylistAccess(actor, id)) throw ForbiddenApiException()
    }

    private suspend fun requireAdmin(actor: Actor) {
        if (!auth.hasCurrentAdminAuthority(actor)) throw ForbiddenApiException()
    }

    private suspend fun playlist(id: Long): Playlist =
        storage.playlists.get(id) ?: throw ResourceNotFound("playlist")

    private suspend fun completePlaylistDeletion(id: Long) {
        cleanup.playlistDeleting(id)
        schedules.removeRefreshSchedule(id)
        refreshes.forget(id)
        content.deletePlaylist(id) {
            // Blob records cascade through content identities when the playlist disappears, so
            // delete their files first. The tombstone makes this external cleanup crash-safe.
            downloads.deletePlaylist(id)
            if (storage.playlists.get(id) != null) userDatabase.deleteCatalogPlaylist(id)
            userDatabase.maintenance().finishPlaylistDeletion(id)
        }
    }

    private suspend fun setRefreshJob(id: String, job: RefreshJob) {
        refreshJobsMutex.withLock {
            if (id in refreshJobs) refreshJobs[id] = job
        }
    }

    /** Retain bounded terminal history without ever evicting a refresh in flight. */
    private fun pruneRefreshJobs() {
        while (refreshJobs.size > MAX_REFRESH_JOBS) {
            val completed = refreshJobs.entries.firstOrNull {
                it.value.status == PlaylistRefreshJobStatus.SUCCEEDED ||
                    it.value.status == PlaylistRefreshJobStatus.FAILED
            } ?: return
            refreshJobs.remove(completed.key)
        }
    }

    override fun close() {
        scheduler.close()
        refreshes.close()
        refreshScope.cancel()
    }
}

data class ListingRequest(
    val offset: Int,
    val limit: Int,
    val filter: String = "",
)

private val Playlist.isXtreamNative: Boolean get() = url == null && xtreamBase != null

private fun seriesSearchComparator(term: String): Comparator<SeriesHitDto> =
    compareBy<SeriesHitDto>(
        { searchMatchTier(it.seriesKey, term) },
        { it.seriesKey.lowercase() },
        { it.xtreamSeriesId ?: Long.MAX_VALUE },
        { it.seriesKey },
    )

private fun searchMatchTier(name: String, term: String): Int {
    val normalizedName = name.lowercase()
    val normalizedTerm = term.lowercase()
    val index = normalizedName.indexOf(normalizedTerm)
    return when {
        index == 0 && normalizedName.length == normalizedTerm.length -> 0
        index == 0 -> 1
        index > 0 && !normalizedName[index - 1].isLetterOrDigit() -> 2
        else -> 3
    }
}

private const val MAX_SEARCH_QUERY_CHARS = 80
private const val MAX_GROUP_TITLE_CHARS = 500
private const val FAVORITE_RESOLUTION_BATCH_SIZE = 500
private val Playlist.mode: String get() = when {
    url != null -> "url"
    xtreamBase != null -> "xtream"
    else -> "file"
}

private fun Playlist.toApiDto() = PlaylistDto(
    id, name, mode, xtreamBase != null, lastRefreshedMs, channelCount,
)

private fun Playlist.toEditDto(): PlaylistEditDto {
    val fields = when (mode) {
        "xtream" -> listOf(
            PlaylistEditField.NAME,
            PlaylistEditField.SERVER,
            PlaylistEditField.USERNAME,
            PlaylistEditField.PASSWORD,
        )
        "url" -> listOf(
            PlaylistEditField.NAME,
            PlaylistEditField.URL,
            PlaylistEditField.EPG_URL,
        )
        else -> listOf(PlaylistEditField.NAME, PlaylistEditField.CONTENT)
    }
    val storedFields = buildList {
        if (!xtreamBase.isNullOrBlank()) add(PlaylistEditField.SERVER)
        if (!xtreamUser.isNullOrBlank()) add(PlaylistEditField.USERNAME)
        if (!xtreamPass.isNullOrBlank()) add(PlaylistEditField.PASSWORD)
        if (!url.isNullOrBlank()) add(PlaylistEditField.URL)
        if (!epgUrl.isNullOrBlank()) add(PlaylistEditField.EPG_URL)
        if (mode == "file" && channelCount > 0) add(PlaylistEditField.CONTENT)
    }
    return PlaylistEditDto(id, name, mode, fields, storedFields)
}

private fun RefreshSchedule.toDto() =
    PlaylistScheduleDto(intervalHours, guideIntervalHours, preferredHour)

private fun inAppOperation(operation: String) = PlaylistOperationCapabilityDto(
    operation = operation,
    execution = PlaylistOperationExecution.IN_APP,
)

private fun PlaylistUpdateRequest.requireApplicableTo(mode: String) {
    when (mode) {
        "xtream" -> require(url == null && epgUrl == null && content == null) {
            "M3U and file fields do not apply to an Xtream playlist"
        }
        "url" -> require(
            server == null && username == null && password == null && content == null,
        ) { "Xtream and file fields do not apply to an M3U playlist" }
        "file" -> require(
            server == null && username == null && password == null &&
                url == null && epgUrl == null,
        ) { "Provider fields do not apply to a file playlist" }
        else -> throw IllegalArgumentException("Unknown mode")
    }
}

private fun String?.orKeeping(existing: String?): String =
    this?.trim()?.takeIf(String::isNotEmpty) ?: existing.orEmpty()

private fun ChannelDecorationRequestDto.validTvgIds(): List<String> {
    require(tvgIds.size <= MAX_DECORATION_CHANNELS) {
        "tvgIds must contain at most $MAX_DECORATION_CHANNELS entries"
    }
    return tvgIds.distinct()
}

internal const val MAX_DECORATION_CHANNELS = 1_000
private const val MAX_REFRESH_JOBS = 128
