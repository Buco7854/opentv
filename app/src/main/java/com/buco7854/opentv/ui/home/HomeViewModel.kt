package com.buco7854.opentv.ui.home

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.buco7854.opentv.core.log.rethrowCancellation
import com.buco7854.opentv.OpenTvApp
import com.buco7854.opentv.R
import com.buco7854.opentv.core.model.Playlist
import com.buco7854.opentv.core.model.ChannelKind
import com.buco7854.opentv.diag.ErrorLog
import com.buco7854.opentv.hub.HubUnauthorizedException
import com.buco7854.opentv.source.CatalogItem
import com.buco7854.opentv.source.SourceId
import com.buco7854.opentv.source.valueOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CatalogSourceEntry(
    val sourceId: SourceId,
    val title: String,
    val hubName: String? = null,
    val itemCount: Int? = null,
)

class HomeViewModel(app: Application) : AndroidViewModel(app) {

    private val graph = OpenTvApp.graph

    private fun str(resId: Int, vararg args: Any) =
        getApplication<Application>().getString(resId, *args)

    private suspend fun <T> importLines(uri: Uri, block: suspend (Sequence<String>) -> T): T {
        val stream = getApplication<Application>().contentResolver.openInputStream(uri)
            ?: throw java.io.IOException("Could not open the selected file")
        return stream.bufferedReader().use { block(it.lineSequence()) }
    }

    // Nullable presentation types preserve an explicit loading state before
    // either cold persistence flow has emitted its first value.
    val playlists: Flow<List<Playlist>?> = graph.playlists.playlists

    private val _catalogSources = MutableStateFlow<List<CatalogSourceEntry>>(emptyList())
    val catalogSources: StateFlow<List<CatalogSourceEntry>> = _catalogSources
    private val _catalogSourcesLoading = MutableStateFlow(true)
    val catalogSourcesLoading: StateFlow<Boolean> = _catalogSourcesLoading

    /**
     * How many connected servers refused to list their playlists this round.
     *
     * A server we could not reach is not a server holding nothing, and the difference
     * matters: someone whose playlists all live on one server would otherwise be shown
     * the first-run welcome, telling them they have no playlists and inviting them to
     * add one they added long ago.
     */
    private val _unreachableHubs = MutableStateFlow(0)
    val unreachableHubs: StateFlow<Int> = _unreachableHubs
    private val _unreachableHubIds = MutableStateFlow<Set<Long>>(emptySet())
    val unreachableHubIds: StateFlow<Set<Long>> = _unreachableHubIds

    private val retryNonce = MutableStateFlow(0)

    /** Ask the connected servers again, without waiting for a stored value to change. */
    fun retryCatalogSources() {
        retryNonce.value += 1
    }

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    private val feedState = MutableStateFlow<HomeFeed?>(null)
    internal val feed: StateFlow<HomeFeed?> = feedState

    // The shell retains this ViewModel for playlist management. Only an active
    // Home destination should resolve its rows or collect playback changes.
    internal fun watchHome(source: SourceId): Job {
        feedState.value = HomeFeed(source)
        val catalog = HomeCatalog(graph, source)
        return viewModelScope.launch(Dispatchers.IO) {
            suspend fun change(block: (HomeFeed) -> HomeFeed) {
                currentCoroutineContext().ensureActive()
                feedState.update { if (it?.source == source) block(it) else it }
            }
            suspend fun <T> read(block: suspend () -> T): T? = try {
                block()
            } catch (e: Exception) {
                e.rethrowCancellation()
                change { it.copy(failed = true, signedOut = it.signedOut || e is HubUnauthorizedException) }
                null
            }
            launch {
                val favorites = read { catalog.favorites() }
                change { it.copy(favorites = favorites?.keys) }
                val live = favorites?.live.orEmpty().ifEmpty {
                    read { catalog.firstPage(ChannelKind.LIVE) }.orEmpty()
                }.distinctBy { it.ref.homeKey }
                change { it.copy(live = live) }
                // Schedule text is optional, and never holds back the channel logos.
                val decorated = read { catalog.withGuide(live) } ?: live
                change { it.copy(live = decorated) }
            }
            graph.catalogProgressUpdates.updates.filter { it.source == source }
                .map { Unit }.onStart { emit(Unit) }.collectLatest {
                    val recent = read { catalog.recent() }.orEmpty()
                    val movies = if (recent.isEmpty()) {
                        read { catalog.firstPage(ChannelKind.MOVIE) }.orEmpty().map { HomeTitle(it) }
                    } else emptyList()
                    change { it.copy(recent = recent, movies = movies, loading = false) }
                }
        }
    }

    internal fun setHomeFavorite(source: SourceId, item: CatalogItem, favorite: Boolean) {
        viewModelScope.launch {
            val saved = graph.catalogFor(source).setFavorite(item.ref, favorite).valueOrNull()
            if (saved == null) {
                _message.value = str(R.string.home_favorite_error)
                return@launch
            }
            val key = item.ref.homeKey
            feedState.update { current ->
                if (current?.source != source || current.favorites == null) current
                else current.copy(favorites = if (saved) current.favorites + key else current.favorites - key)
            }
        }
    }

    init {
        viewModelScope.launch {
            combine(
                graph.playlists.playlists,
                graph.hubAccounts.sources,
                retryNonce,
            ) { local, hubs, _ -> local to hubs }.collectLatest { (local, hubs) ->
                _catalogSourcesLoading.value = true
                val entries = local.map {
                    CatalogSourceEntry(SourceId.LocalPlaylist(it.id), it.name, itemCount = it.channelCount)
                }.toMutableList()
                _catalogSources.value = entries.toList()
                var unreachable = 0
                val unavailableIds = mutableSetOf<Long>()
                hubs.forEach { hub ->
                    val client = graph.hubs.clientFor(hub.id)
                    if (client == null) {
                        unreachable += 1
                        unavailableIds += hub.id
                        return@forEach
                    }
                    val playlists = try {
                        client.call { playlists(it) }
                    } catch (_: HubUnauthorizedException) {
                        // HubRegistry owns the one redirect to reauthentication. Do not also
                        // present an expired credential as an unreachable server while that
                        // navigation event is being delivered.
                        emptyList()
                    } catch (error: Exception) {
                        error.rethrowCancellation()
                        ErrorLog.log("Hub playlists", error)
                        unreachable += 1
                        unavailableIds += hub.id
                        emptyList()
                    }
                    playlists
                        .forEach { playlist ->
                            entries += CatalogSourceEntry(
                                sourceId = SourceId.Hub(hub.id, playlist.id),
                                title = playlist.name,
                                hubName = hub.name,
                                itemCount = playlist.channelCount,
                            )
                        }
                    _catalogSources.value = entries.toList()
                }
                _catalogSources.value = entries
                _unreachableHubs.value = unreachable
                _unreachableHubIds.value = unavailableIds
                _catalogSourcesLoading.value = false
            }
        }
    }

    fun consumeMessage() {
        _message.value = null
    }

    fun addXtream(name: String, server: String, username: String, password: String) {
        viewModelScope.launch {
            _busy.value = true
            try {
                graph.playlists.addFromXtream(name, server, username, password)
                _message.value = str(R.string.playlist_xtream_added)
            } catch (e: Exception) {
                e.rethrowCancellation()
                ErrorLog.log("Xtream login", e)
                _message.value = str(R.string.playlist_xtream_failed, ErrorLog.describe(e))
            } finally {
                _busy.value = false
            }
        }
    }

    fun addFromUrl(name: String, url: String, epgUrl: String) {
        viewModelScope.launch {
            _busy.value = true
            try {
                graph.playlists.addFromUrl(name, url, epgUrl)
                _message.value = str(R.string.playlist_added)
            } catch (e: Exception) {
                e.rethrowCancellation()
                ErrorLog.log("Add playlist", e)
                _message.value = str(R.string.playlist_add_failed, ErrorLog.describe(e))
            } finally {
                _busy.value = false
            }
        }
    }

    fun addFromFile(name: String, uri: Uri) {
        viewModelScope.launch {
            _busy.value = true
            try {
                importLines(uri) { graph.playlists.importFromLines(name, it) }
                _message.value = str(R.string.playlist_imported)
            } catch (e: Exception) {
                e.rethrowCancellation()
                ErrorLog.log("Import playlist", e)
                _message.value = str(R.string.playlist_import_failed, ErrorLog.describe(e))
            } finally {
                _busy.value = false
            }
        }
    }

    fun editXtream(id: Long, name: String, server: String, username: String, password: String) {
        viewModelScope.launch {
            _busy.value = true
            try {
                graph.playlists.updateXtream(id, name, server, username, password)
                _message.value = str(R.string.playlist_updated)
            } catch (e: Exception) {
                e.rethrowCancellation()
                ErrorLog.log("Edit Xtream", e)
                _message.value = str(R.string.playlist_update_failed, ErrorLog.describe(e))
            } finally {
                _busy.value = false
            }
        }
    }

    fun editUrl(id: Long, name: String, url: String, epgUrl: String) {
        viewModelScope.launch {
            _busy.value = true
            try {
                graph.playlists.updateUrl(id, name, url, epgUrl)
                _message.value = str(R.string.playlist_updated)
            } catch (e: Exception) {
                e.rethrowCancellation()
                ErrorLog.log("Edit playlist", e)
                _message.value = str(R.string.playlist_update_failed, ErrorLog.describe(e))
            } finally {
                _busy.value = false
            }
        }
    }

    fun rename(id: Long, name: String) {
        viewModelScope.launch {
            try {
                graph.playlists.rename(id, name)
                _message.value = str(R.string.playlist_renamed)
            } catch (e: Exception) {
                e.rethrowCancellation()
                ErrorLog.log("Rename playlist", e)
                _message.value = str(R.string.playlist_rename_failed, ErrorLog.describe(e))
            }
        }
    }

    fun replaceFile(id: Long, name: String, uri: Uri) {
        viewModelScope.launch {
            _busy.value = true
            try {
                importLines(uri) { graph.playlists.replaceFromLines(id, name, it) }
                _message.value = str(R.string.playlist_replaced)
            } catch (e: Exception) {
                e.rethrowCancellation()
                ErrorLog.log("Replace playlist file", e)
                _message.value = str(R.string.playlist_replace_failed, ErrorLog.describe(e))
            } finally {
                _busy.value = false
            }
        }
    }

    /** Refresh one playlist's M3U list and EPG (not account status). */
    fun refresh(playlistId: Long) {
        viewModelScope.launch {
            _busy.value = true
            try {
                graph.playlists.refresh(playlistId, force = true)
                runCatching { graph.epg.refresh(playlistId, force = true) }
                    .onFailure { it.rethrowCancellation(); ErrorLog.log("EPG refresh", it) }
                _message.value = str(R.string.playlist_refreshed)
            } catch (e: Exception) {
                e.rethrowCancellation()
                ErrorLog.log("Playlist refresh", e)
                _message.value = str(R.string.playlist_refresh_failed, ErrorLog.describe(e))
            } finally {
                _busy.value = false
            }
        }
    }

    fun delete(playlistId: Long) {
        viewModelScope.launch { graph.playlists.delete(playlistId) }
    }

    /** Wipes saved watch progress for this playlist's channels (only). */
    fun clearProgress(playlistId: Long) {
        viewModelScope.launch {
            graph.resume.clearForPlaylist(playlistId)
            _message.value = str(R.string.playlist_progress_cleared)
        }
    }
}
