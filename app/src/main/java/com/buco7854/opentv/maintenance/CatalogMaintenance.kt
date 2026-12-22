package com.buco7854.opentv.maintenance

import com.buco7854.opentv.core.model.Playlist
import com.buco7854.opentv.core.repo.RefreshBackoff
import com.buco7854.opentv.core.repo.dueFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the management UI shows quietly beside a local playlist. */
data class MaintenanceState(
    val runningPlaylistId: Long? = null,
    val failedPlaylistIds: Set<Long> = emptySet(),
)

enum class ScheduledRunOutcome { COMPLETED, DEFERRED_FOR_PLAYBACK }

sealed interface ManualRefreshResult {
    data object Refreshed : ManualRefreshResult
    data object RefreshedWithoutGuide : ManualRefreshResult
    data class GuideFailed(val error: Throwable) : ManualRefreshResult
    data class Failed(val error: Throwable) : ManualRefreshResult
}

/**
 * When scheduled work should wake next. Wi-Fi-only playlists get their own wake time so
 * waiting for an unmetered network never delays a playlist allowed on any network.
 */
data class MaintenancePlan(val anyNetworkAtMs: Long?, val unmeteredAtMs: Long?)

/** The refresh entry points, injected so the coordinator owns policy but not transport. */
interface MaintenanceRefresher {
    suspend fun catalog(playlistId: Long, manual: Boolean)
    suspend fun guide(playlistId: Long, manual: Boolean)
}

/**
 * The single owner of local-playlist maintenance: WorkManager's scheduled runs and the
 * user's manual refresh share one lock, so at most one catalog or guide job runs at a time.
 * Browsing never triggers maintenance.
 */
class CatalogMaintenance(
    private val playlists: suspend () -> List<Playlist>,
    private val playlist: suspend (Long) -> Playlist?,
    private val refresher: MaintenanceRefresher,
    private val settings: LocalRefreshSettingsStore,
    private val backoff: RefreshBackoff,
    private val playbackActive: () -> Boolean,
    private val networkMetered: () -> Boolean,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val log: (String, Throwable) -> Unit = { _, _ -> },
) {
    private val lock = Mutex()
    private val mutableState = MutableStateFlow(MaintenanceState())
    val state: StateFlow<MaintenanceState> = mutableState

    /** True while any job holds the lock; callers must not replace the work that owns it. */
    val busy: Boolean get() = lock.isLocked

    /** Runs every due part, yielding to playback before each playlist. */
    suspend fun runDue(): ScheduledRunOutcome = lock.withLock {
        for (candidate in playlists()) {
            val id = candidate.id
            val now = nowMs()
            if (settings.get(id).wifiOnly && networkMetered()) continue
            if (backoff.eligibleAt(id) > now) continue
            val due = dueParts(candidate, settings.get(id), now)
            if (!due.any) continue
            // A refresh shares the provider's connection budget and the device's bandwidth.
            if (playbackActive()) return@withLock ScheduledRunOutcome.DEFERRED_FOR_PLAYBACK
            runJob(id) {
                if (due.catalog) refresher.catalog(id, manual = false)
                // A catalog refresh can discover the guide URL, so re-read before the guide.
                val fresh = playlist(id) ?: return@runJob
                if (dueParts(fresh, settings.get(id), now).guide) {
                    refresher.guide(id, manual = false)
                }
                // A throttled or silent no-op leaves the part due; back off instead of spinning.
                val after = playlist(id) ?: return@runJob
                if (dueParts(after, settings.get(id), now).any) throw NoProgress()
            }
        }
        ScheduledRunOutcome.COMPLETED
    }

    /** A user-requested refresh: forced, any network, not deferred for playback. */
    suspend fun refreshNow(playlistId: Long): ManualRefreshResult = lock.withLock {
        var result: ManualRefreshResult = ManualRefreshResult.Refreshed
        runJob(playlistId) {
            try {
                refresher.catalog(playlistId, manual = true)
            } catch (error: Exception) {
                rethrowIfCancelled(error)
                result = ManualRefreshResult.Failed(error)
                throw error
            }
            if (playlist(playlistId)?.epgUrl == null) {
                result = ManualRefreshResult.RefreshedWithoutGuide
                return@runJob
            }
            try {
                refresher.guide(playlistId, manual = true)
            } catch (error: Exception) {
                rethrowIfCancelled(error)
                result = ManualRefreshResult.GuideFailed(error)
                throw error
            }
        }
        result
    }

    /** Next wake times, honouring schedules and per-playlist backoff. Null means nothing scheduled. */
    suspend fun plan(): MaintenancePlan {
        var any: Long? = null
        var unmetered: Long? = null
        for (candidate in playlists()) {
            val choice = settings.get(candidate.id)
            val due = choice.schedule.dueFor(candidate, backoff.eligibleAt(candidate.id))
            val at = listOfNotNull(due.catalogMs, due.guideMs).minOrNull() ?: continue
            if (choice.wifiOnly) unmetered = minOf(unmetered ?: at, at)
            else any = minOf(any ?: at, at)
        }
        return MaintenancePlan(any, unmetered)
    }

    private suspend fun runJob(playlistId: Long, block: suspend () -> Unit): Boolean {
        mutableState.update { it.copy(runningPlaylistId = playlistId) }
        return try {
            block()
            backoff.succeeded(playlistId)
            mutableState.update { it.copy(failedPlaylistIds = it.failedPlaylistIds - playlistId) }
            true
        } catch (_: NoProgress) {
            // Throttled by the repository (e.g. just after a manual attempt): retry later quietly.
            backoff.failed(playlistId, nowMs())
            false
        } catch (error: Exception) {
            rethrowIfCancelled(error)
            log("Playlist maintenance", error)
            backoff.failed(playlistId, nowMs())
            mutableState.update { it.copy(failedPlaylistIds = it.failedPlaylistIds + playlistId) }
            false
        } finally {
            mutableState.update { it.copy(runningPlaylistId = null) }
        }
    }

    private fun rethrowIfCancelled(error: Exception) {
        if (error is CancellationException) throw error
    }
}

private class NoProgress : Exception()

internal data class DueParts(val catalog: Boolean, val guide: Boolean) {
    val any: Boolean get() = catalog || guide
}

private fun dueParts(playlist: Playlist, choice: LocalRefreshSettings, nowMs: Long): DueParts {
    val due = choice.schedule.dueFor(playlist)
    return DueParts(
        catalog = due.catalogMs?.let { it <= nowMs } == true,
        guide = due.guideMs?.let { it <= nowMs } == true,
    )
}
