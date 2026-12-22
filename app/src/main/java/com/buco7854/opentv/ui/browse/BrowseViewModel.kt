package com.buco7854.opentv.ui.browse

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.buco7854.opentv.AppGraph
import com.buco7854.opentv.OpenTvApp
import com.buco7854.opentv.R
import com.buco7854.opentv.core.model.ChannelKind
import com.buco7854.opentv.core.model.Download
import com.buco7854.opentv.core.model.DownloadStatus
import com.buco7854.opentv.core.model.Playlist
import com.buco7854.opentv.download.downloadIdentityKey
import com.buco7854.opentv.hub.HubUnauthorizedException
import com.buco7854.opentv.hub.HubUnreachableException
import com.buco7854.opentv.source.CatalogGateway
import com.buco7854.opentv.source.CatalogGroup
import com.buco7854.opentv.source.CatalogItem
import com.buco7854.opentv.source.CatalogLoadError
import com.buco7854.opentv.source.CatalogProgramme
import com.buco7854.opentv.source.CatalogResult
import com.buco7854.opentv.source.ContentRef
import com.buco7854.opentv.source.favoriteKey
import com.buco7854.opentv.source.ServerPageSnapshot
import com.buco7854.opentv.source.ServerPagedState
import com.buco7854.opentv.source.SourceId
import com.buco7854.opentv.source.SourceTraits
import com.buco7854.opentv.source.toCatalogItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class BrowseCatalogState(
    val groups: List<CatalogGroup> = emptyList(),
    val items: List<CatalogItem> = emptyList(),
    val total: Int = 0,
    val hasMore: Boolean = false,
    val loading: Boolean = true,
    val error: CatalogLoadError? = null,
)

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class BrowseViewModel private constructor(
    private val application: Application?,
    val sourceId: SourceId,
    private val gateway: CatalogGateway,
    private val graph: AppGraph?,
    private val initialTab: Int?,
    private val initialGroup: String?,
) : ViewModel() {
    /**
     * The route's tab and category are applied before any request starts, so a deep
     * link into a category does not first load (and then cancel) the default Live tab.
     */
    constructor(
        app: Application,
        sourceId: SourceId,
        initialTab: Int? = null,
        initialGroup: String? = null,
    ) : this(
        application = app,
        sourceId = sourceId,
        gateway = OpenTvApp.graph.catalogFor(sourceId),
        graph = OpenTvApp.graph,
        initialTab = initialTab,
        initialGroup = initialGroup,
    )

    internal constructor(
        sourceId: SourceId,
        gateway: CatalogGateway,
        initialTab: Int? = null,
        initialGroup: String? = null,
    ) : this(
        application = null,
        sourceId = sourceId,
        gateway = gateway,
        graph = null,
        initialTab = initialTab,
        initialGroup = initialGroup,
    )

    private val mutableTraits = MutableStateFlow<SourceTraits?>(null)
    val traits: StateFlow<SourceTraits?> = mutableTraits
    val tab = MutableStateFlow(ChannelKind.LIVE)
    val group = MutableStateFlow<String?>(null)
    val filter = MutableStateFlow("")

    private val mutableCatalog = MutableStateFlow(BrowseCatalogState())
    val catalog: StateFlow<BrowseCatalogState> = mutableCatalog

    private val mutablePlaylist = MutableStateFlow<Playlist?>(null)
    val playlist: StateFlow<Playlist?> = mutablePlaylist

    private val mutableFavoriteKeys = MutableStateFlow<Set<String>>(emptySet())
    val favoriteKeys: StateFlow<Set<String>> = mutableFavoriteKeys

    private val mutableNowAiring = MutableStateFlow<Map<String, CatalogProgramme>>(emptyMap())
    val nowAiring: StateFlow<Map<String, CatalogProgramme>> = mutableNowAiring

    private val mutableGuideIds = MutableStateFlow<Set<String>>(emptySet())
    val guideIds: StateFlow<Set<String>> = mutableGuideIds

    private val mutableMessage = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = mutableMessage

    private val mutableContentCounts = MutableStateFlow<Map<Int, Int>>(emptyMap())
    val contentCounts: StateFlow<Map<Int, Int>> = mutableContentCounts

    val downloadsByUrl: StateFlow<Map<String, Download>> =
        graph?.downloads?.downloads
            ?.map { list ->
                list.filter {
                    it.status != DownloadStatus.CANCELLED && it.status != DownloadStatus.FAILED
                }.associateBy { it.downloadIdentityKey() }
            }
            ?.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
            ?: MutableStateFlow(emptyMap())

    val gridView: StateFlow<Boolean> =
        graph?.playerPrefs?.settings
            ?.map { it.gridBrowse }
            ?.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)
            ?: MutableStateFlow(true)

    private var seeded = false
    private var pager: ServerPagedState<CatalogItem>? = null
    private var pagerCollection: Job? = null
    private var listingGeneration = 0L
    private var groupsGeneration = 0L
    private var groupsJob: Job? = null

    /** Null while a traits request is in flight; otherwise its last outcome. */
    private val traitsLoad = MutableStateFlow<CatalogResult<SourceTraits>?>(null)
    private var traitsJob: Job? = null

    init {
        if (initialTab != null || initialGroup != null) seedFromRoute(initialTab, initialGroup)
        val localSource = sourceId as? SourceId.LocalPlaylist
        if (graph != null && localSource != null) {
            viewModelScope.launch {
                val resolvedTraits = try {
                    gateway.traits()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    traitsLoad.value = CatalogResult.Failed(error)
                    fail(CatalogLoadError.Failed(error))
                    return@launch
                }
                applyTraits(resolvedTraits)
                traitsLoad.value = CatalogResult.Success(resolvedTraits)
                // Opening a catalog never refreshes it: maintenance is scheduled in the background.
                observeLocal(localSource.playlistId, resolvedTraits)
                observeAncillary()
            }
        } else {
            // A remote source's traits cost two or three server round trips (playlist detail,
            // capabilities, and the edit form for administrators). Categories, Live and Movie
            // listings and favourites need none of them, so they start now, alongside traits,
            // instead of queueing behind them. Only a Series listing waits, because it chooses
            // between the panel-series and grouped-series endpoints from those traits.
            observeGateway()
            observeAncillary()
            loadTraits()
        }
    }

    private fun loadTraits() {
        if (traitsJob?.isActive == true) return
        traitsLoad.value = null
        traitsJob = viewModelScope.launch {
            val result: CatalogResult<SourceTraits> = try {
                CatalogResult.Success(gateway.traits())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: HubUnauthorizedException) {
                CatalogResult.SignedOut
            } catch (_: HubUnreachableException) {
                CatalogResult.Unreachable
            } catch (error: Throwable) {
                CatalogResult.Failed(error)
            }
            if (result is CatalogResult.Success) applyTraits(result.value)
            // A failure here is not a catalog failure: categories and listings report their
            // own outcome. It only blocks the Series listing, which reports it from there.
            traitsLoad.value = result
        }
    }

    private fun applyTraits(resolved: SourceTraits) {
        mutableTraits.value = resolved
        // A category request that already answered is the fresher count for its kind.
        resolved.contentCounts.forEach { (kind, count) ->
            if (kind !in mutableContentCounts.value) setCount(kind, count)
        }
    }

    fun seedFromRoute(initialTab: Int?, initialGroup: String?) {
        if (seeded) return
        seeded = true
        if (initialTab != null) tab.value = initialTab
        if (initialGroup != null) group.value = initialGroup
    }

    /** Content kinds are local Browse tabs; switching never carries a category across kinds. */
    fun selectContentKind(kind: Int) {
        if (kind !in listOf(ChannelKind.LIVE, ChannelKind.MOVIE, ChannelKind.SERIES) || kind == tab.value) return
        groupsGeneration++
        clearListing()
        mutableCatalog.value = BrowseCatalogState()
        group.value = null
        filter.value = ""
        tab.value = kind
    }

    /** Reset only for a real category change, never merely when its screen resumes. */
    fun selectGroup(selected: String?) {
        if (selected == group.value) return
        filter.value = ""
        group.value = selected
    }

    fun consumeMessage() {
        mutableMessage.value = null
    }

    fun retry() {
        mutableCatalog.value = mutableCatalog.value.copy(error = null)
        // Set synchronously before the listing below reads it, so a Series listing waits for
        // the new attempt rather than replaying the failure that is being retried.
        if (isRemoteCatalog() && traitsLoad.value.let { it != null && it !is CatalogResult.Success }) {
            loadTraits()
        }
        loadGroups(tab.value)
        group.value?.let { loadGatewayListing(tab.value, it) }
        reloadFavorites()
    }

    fun loadMore() {
        pager?.loadMore()
    }

    fun toggleGridView() {
        val currentGraph = graph ?: return
        viewModelScope.launch {
            val current = currentGraph.playerPrefs.settings.first()
            currentGraph.playerPrefs.save(current.copy(gridBrowse = !current.gridBrowse))
        }
    }

    fun setGroupKind(groupTitle: String, kind: Int?) {
        when (val source = sourceId) {
            is SourceId.LocalPlaylist -> {
                val currentGraph = graph ?: return
                viewModelScope.launch {
                    currentGraph.playlists.setGroupOverride(source.playlistId, groupTitle, kind)
                    mutableMessage.value = categoryUpdatedMessage(kind)
                }
            }
            is SourceId.Hub -> viewModelScope.launch {
                when (val result = gateway.correctCategoryType(groupTitle, kind)) {
                    is CatalogResult.Success -> {
                        mutableMessage.value = categoryUpdatedMessage(kind)
                        loadGroups(tab.value)
                    }
                    CatalogResult.SignedOut -> fail(CatalogLoadError.SignedOut)
                    CatalogResult.Unreachable -> fail(CatalogLoadError.Unreachable)
                    is CatalogResult.Failed -> fail(CatalogLoadError.Failed(result.cause))
                }
            }
            is SourceId.HubConnection -> Unit
        }
    }

    private fun categoryUpdatedMessage(kind: Int?): String = if (kind == null) {
        str(R.string.browse_category_auto_message)
    } else {
        str(R.string.browse_category_updated_message)
    }

    fun toggleFavorite(item: CatalogItem) {
        viewModelScope.launch {
            when (val result = gateway.toggleFavorite(item.ref)) {
                is CatalogResult.Success -> {
                    val key = favoriteKey(item)
                    mutableFavoriteKeys.value = if (result.value) {
                        mutableFavoriteKeys.value + key
                    } else {
                        mutableFavoriteKeys.value - key
                    }
                }
                CatalogResult.SignedOut -> fail(CatalogLoadError.SignedOut)
                CatalogResult.Unreachable -> fail(CatalogLoadError.Unreachable)
                is CatalogResult.Failed -> fail(CatalogLoadError.Failed(result.cause))
            }
        }
    }

    fun download(item: CatalogItem) {
        val currentGraph = graph ?: return
        viewModelScope.launch {
            val blocked = when (val source = sourceId) {
                is SourceId.LocalPlaylist -> {
                    val ref = item.ref as? ContentRef.LocalUrl ?: return@launch
                    val channel = ref.channelId.takeIf { it != 0L }
                        ?.let { currentGraph.storage.channels.get(it) }
                        ?.takeIf {
                            it.playlistId == source.playlistId && it.url == ref.url
                        }
                        ?: currentGraph.storage.channels.getByUrl(source.playlistId, ref.url)
                        ?: return@launch
                    currentGraph.downloads.enqueue(channel)
                }
                is SourceId.Hub -> {
                    val ref = item.ref as? ContentRef.HubContent ?: return@launch
                    currentGraph.downloads.enqueueHub(source.hubId, ref.contentId, item.title)
                }
                is SourceId.HubConnection -> return@launch
            }
            mutableMessage.value = blocked ?: str(R.string.downloads_started, item.title)
        }
    }

    /**
     * Now-airing rows decorate a catalog that is already on screen, and the
     * browse screen refreshes them on a timer, so a lost poll reports nothing:
     * it must not replace the catalog with a failure state. Even an auth failure
     * here is only a failed decoration; the next foreground action owns sign-out.
     */
    fun reloadNowAiring() {
        val requested = decorationTvgIds()
        if (requested.isEmpty()) return
        viewModelScope.launch {
            when (val result = gateway.nowAiring(requested)) {
                is CatalogResult.Success -> {
                    mutableNowAiring.value =
                        (mutableNowAiring.value - requested) + result.value
                }
                CatalogResult.SignedOut,
                CatalogResult.Unreachable,
                is CatalogResult.Failed -> Unit
            }
        }
    }

    private fun observeLocal(playlistId: Long, traits: SourceTraits) {
        val currentGraph = graph ?: return
        viewModelScope.launch {
            currentGraph.storage.playlists.observe(playlistId).collect(mutablePlaylist::emit)
        }
        viewModelScope.launch {
            currentGraph.favorites.observeAll(playlistId).collect { favorites ->
                mutableFavoriteKeys.value = favorites.mapTo(mutableSetOf()) { it.key }
            }
        }
        viewModelScope.launch {
            currentGraph.epg.observeGuideIds(playlistId).collect(mutableGuideIds::emit)
        }
        viewModelScope.launch {
            tab.flatMapLatest { kind ->
                if (kind == ChannelKind.SERIES && traits.hasXtreamSeries) {
                    currentGraph.storage.xtreamSeries.observeCategories(playlistId)
                } else {
                    currentGraph.storage.channels.observeGroups(playlistId, kind)
                }
            }.collect { groups ->
                mutableCatalog.value = mutableCatalog.value.copy(
                    groups = groups.map { CatalogGroup(it.groupTitle, it.count) },
                    loading = false,
                    error = null,
                )
            }
        }
        viewModelScope.launch {
            combine(tab, group) { kind, selected -> kind to selected }
                .flatMapLatest { (kind, selected) ->
                    when {
                        selected == null -> flowOf(emptyList())
                        kind == ChannelKind.SERIES && traits.hasXtreamSeries ->
                            currentGraph.storage.xtreamSeries.observeInCategory(playlistId, selected)
                                .map { rows -> rows.map { it.toCatalogItem().copy(group = selected) } }
                        kind == ChannelKind.SERIES ->
                            currentGraph.storage.channels.observeSeriesInGroup(playlistId, selected)
                                .map { rows -> rows.map { it.toCatalogItem() } }
                        else -> currentGraph.storage.channels.observeInGroup(playlistId, kind, selected)
                            .map { rows -> rows.map { it.toCatalogItem() } }
                    }
                }
                .flowOn(Dispatchers.Default)
                .collect { items ->
                    mutableCatalog.value = mutableCatalog.value.copy(
                        items = items,
                        total = items.size,
                        loading = false,
                        error = null,
                    )
                    if (tab.value == ChannelKind.LIVE) reloadNowAiring()
                }
        }
        viewModelScope.launch {
            currentGraph.storage.channels.observeCount(playlistId, ChannelKind.LIVE)
                .collect { setCount(ChannelKind.LIVE, it) }
        }
        viewModelScope.launch {
            currentGraph.storage.channels.observeCount(playlistId, ChannelKind.MOVIE)
                .collect { setCount(ChannelKind.MOVIE, it) }
        }
        viewModelScope.launch {
            if (traits.hasXtreamSeries) {
                currentGraph.storage.xtreamSeries.observeCount(playlistId)
            } else {
                currentGraph.storage.channels.observeCount(playlistId, ChannelKind.SERIES)
            }.collect { setCount(ChannelKind.SERIES, it) }
        }
    }

    private fun observeGateway() {
        viewModelScope.launch {
            tab.collectLatest { kind ->
                loadGroups(kind)
            }
        }
        viewModelScope.launch {
            combine(tab, group) { kind, selected -> kind to selected }
                .collectLatest { (kind, selected) ->
                    if (selected == null) {
                        clearListing()
                    } else {
                        loadGatewayListing(kind, selected)
                    }
                }
        }
        viewModelScope.launch {
            filter.drop(1).debounce(250).collectLatest {
                group.value?.let { selected -> loadGatewayListing(tab.value, selected) }
            }
        }
    }

    private fun observeAncillary() {
        reloadFavorites()
    }

    private fun loadGroups(kind: Int) {
        val requestGeneration = ++groupsGeneration
        groupsJob?.cancel()
        groupsJob = viewModelScope.launch {
            mutableCatalog.value = mutableCatalog.value.copy(loading = true, error = null)
            when (val result = safeCall { gateway.groups(kind) }) {
                is CatalogResult.Success -> {
                    if (requestGeneration != groupsGeneration) return@launch
                    setCount(kind, result.value.sumOf(CatalogGroup::count))
                    val listingSelected = group.value != null
                    mutableCatalog.value = mutableCatalog.value.copy(
                        groups = result.value,
                        loading = if (listingSelected) mutableCatalog.value.loading else false,
                        error = if (listingSelected) mutableCatalog.value.error else null,
                    )
                }
                CatalogResult.SignedOut -> if (requestGeneration == groupsGeneration) {
                    fail(CatalogLoadError.SignedOut)
                }
                CatalogResult.Unreachable -> if (requestGeneration == groupsGeneration) {
                    fail(CatalogLoadError.Unreachable)
                }
                is CatalogResult.Failed -> if (requestGeneration == groupsGeneration) {
                    fail(CatalogLoadError.Failed(result.cause))
                }
            }
        }
    }

    private fun isRemoteCatalog(): Boolean = !(graph != null && sourceId is SourceId.LocalPlaylist)

    private fun loadGatewayListing(kind: Int, selected: String) {
        listingGeneration++
        pager?.cancel()
        pagerCollection?.cancel()
        val requestGeneration = listingGeneration
        mutableNowAiring.value = emptyMap()
        mutableGuideIds.value = emptySet()
        val next = ServerPagedState<CatalogItem>(viewModelScope, keyOf = { it.ref }) { offset, limit ->
            if (kind != ChannelKind.SERIES) {
                gateway.channels(kind, selected, offset, limit, filter.value.trim())
            } else {
                when (val resolved = traitsLoad.filterNotNull().first()) {
                    is CatalogResult.Success -> if (resolved.value.hasXtreamSeries) {
                        gateway.xtreamSeries(selected, offset, limit, filter.value.trim())
                    } else {
                        gateway.seriesGroups(selected, offset, limit, filter.value.trim())
                    }
                    CatalogResult.SignedOut -> CatalogResult.SignedOut
                    CatalogResult.Unreachable -> CatalogResult.Unreachable
                    is CatalogResult.Failed -> resolved
                }
            }
        }
        pager = next
        pagerCollection = viewModelScope.launch {
            next.state.collect { snapshot ->
                if (requestGeneration != listingGeneration) return@collect
                mutableCatalog.value = mutableCatalog.value.copy(
                    items = snapshot.items,
                    total = snapshot.total,
                    hasMore = snapshot.hasMore,
                    loading = snapshot.loading,
                    error = snapshot.error,
                )
                if (!snapshot.loading && snapshot.error == null && kind == ChannelKind.LIVE) {
                    reloadNowAiring()
                    reloadGuideIds()
                }
            }
        }
    }

    private fun clearListing() {
        listingGeneration++
        pager?.cancel()
        pager = null
        pagerCollection?.cancel()
        pagerCollection = null
        mutableCatalog.value = mutableCatalog.value.copy(
            items = emptyList(),
            total = 0,
            hasMore = false,
        )
        mutableNowAiring.value = emptyMap()
        mutableGuideIds.value = emptySet()
    }

    private fun reloadFavorites() {
        if (graph != null && sourceId is SourceId.LocalPlaylist) return
        viewModelScope.launch {
            when (val result = safeCall { gateway.favoriteKeys() }) {
                is CatalogResult.Success -> mutableFavoriteKeys.value = result.value
                CatalogResult.SignedOut -> if (sourceId is SourceId.Hub) fail(CatalogLoadError.SignedOut)
                CatalogResult.Unreachable, is CatalogResult.Failed -> Unit
            }
        }
    }

    private fun reloadGuideIds() {
        if (graph != null && sourceId is SourceId.LocalPlaylist) return
        val requested = decorationTvgIds()
        if (requested.isEmpty()) return
        viewModelScope.launch {
            when (val result = safeCall { gateway.guideIds(requested) }) {
                is CatalogResult.Success -> {
                    mutableGuideIds.value =
                        (mutableGuideIds.value - requested) + result.value
                }
                CatalogResult.SignedOut,
                CatalogResult.Unreachable,
                is CatalogResult.Failed -> Unit
            }
        }
    }

    private fun decorationTvgIds(): Set<String> {
        if (tab.value != ChannelKind.LIVE) return emptySet()
        return mutableCatalog.value.items.asReversed().asSequence()
            .mapNotNull(CatalogItem::tvgId)
            .distinct()
            .take(MAX_DECORATION_CHANNELS)
            .toSet()
    }

    private fun fail(error: CatalogLoadError) {
        mutableCatalog.value = mutableCatalog.value.copy(loading = false, error = error)
    }

    private fun setCount(kind: Int, count: Int) {
        mutableContentCounts.value = mutableContentCounts.value + (kind to count)
    }

    private fun str(resId: Int, vararg args: Any): String =
        application?.getString(resId, *args).orEmpty()

    private suspend fun <T> safeCall(
        call: suspend () -> CatalogResult<T>,
    ): CatalogResult<T> = try {
        call()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        CatalogResult.Failed(error)
    }
}

private const val MAX_DECORATION_CHANNELS = 1_000
