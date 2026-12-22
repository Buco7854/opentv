package com.buco7854.opentv.server

import com.buco7854.opentv.core.model.Playlist
import com.buco7854.opentv.core.repo.RefreshBackoff
import com.buco7854.opentv.core.repo.RefreshSchedule
import com.buco7854.opentv.core.repo.dueFor
import com.buco7854.opentv.core.storage.Storage
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory

/** Per-playlist maintenance schedules, kept outside the catalog database. */
interface PlaylistScheduleStore {
    fun refreshSchedule(playlistId: Long): RefreshSchedule
    fun setRefreshSchedule(playlistId: Long, schedule: RefreshSchedule)
    fun removeRefreshSchedule(playlistId: Long)
}

class InMemoryPlaylistScheduleStore : PlaylistScheduleStore {
    private val schedules = ConcurrentHashMap<Long, RefreshSchedule>()
    override fun refreshSchedule(playlistId: Long) = schedules[playlistId] ?: RefreshSchedule()
    override fun setRefreshSchedule(playlistId: Long, schedule: RefreshSchedule) {
        schedules[playlistId] = schedule
    }
    override fun removeRefreshSchedule(playlistId: Long) {
        schedules.remove(playlistId)
    }
}

/** [RefreshSchedule] with field-specific messages for the API's 400 response. */
fun validRefreshSchedule(intervalHours: Int, guideIntervalHours: Int, preferredHour: Int): RefreshSchedule {
    require(intervalHours in RefreshSchedule.intervals) {
        "intervalHours must be one of ${RefreshSchedule.intervals}"
    }
    require(guideIntervalHours in RefreshSchedule.intervals) {
        "guideIntervalHours must be one of ${RefreshSchedule.intervals}"
    }
    require(preferredHour in 0..23) { "preferredHour must be between 0 and 23" }
    return RefreshSchedule(intervalHours, guideIntervalHours, preferredHour)
}

/**
 * Background maintenance, independent of anyone browsing. Each tick submits only the
 * parts that are due, through the same [PlaylistRefreshCoordinator] as a manual refresh.
 * While anyone is playing, due work waits, but never longer than [maxDeferMs]: a
 * permanently busy server still gets its catalogs refreshed.
 */
internal class PlaylistRefreshScheduler(
    private val storage: Storage,
    private val schedules: PlaylistScheduleStore,
    private val refreshes: PlaylistRefreshCoordinator,
    private val backoff: RefreshBackoff,
    private val playbackBusy: () -> Boolean,
    private val clock: ServerClock,
    private val tickMs: Long = DEFAULT_TICK_MS,
    private val maxDeferMs: Long = DEFAULT_MAX_DEFER_MS,
) : AutoCloseable {
    private val log = LoggerFactory.getLogger("opentv.refresh")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val startLock = Any()
    private var loop: Job? = null
    @Volatile private var deferredSinceMs: Long? = null

    fun start(): Unit = synchronized(startLock) {
        if (loop != null) return
        loop = scope.launch {
            while (isActive) {
                try {
                    tick()
                } catch (failure: Exception) {
                    currentCoroutineContext().ensureActive()
                    log.warn("Scheduled refresh pass failed: {}", failure.javaClass.simpleName)
                }
                delay(tickMs)
            }
        }
    }

    /** One pass; returns the requests that ran. Exposed for deterministic tests. */
    internal suspend fun tick(): List<RefreshRequest> {
        val now = clock.nowMs()
        val due = storage.playlists.getAll().mapNotNull { dueRequest(it, now) }
        if (due.isEmpty()) {
            deferredSinceMs = null
            return emptyList()
        }
        if (playbackBusy()) {
            val since = deferredSinceMs ?: now.also { deferredSinceMs = it }
            if (now - since < maxDeferMs) return emptyList()
        }
        deferredSinceMs = null
        return due.mapNotNull { candidate ->
            // Another source may have taken minutes. An admin could have disabled
            // this schedule, refreshed the source manually or deleted it meanwhile.
            val current = storage.playlists.get(candidate.playlistId) ?: return@mapNotNull null
            val request = dueRequest(current, clock.nowMs()) ?: return@mapNotNull null
            try {
                refreshes.run(request)
            } catch (failure: Exception) {
                // A provider timeout can cancel its own operation without stopping maintenance.
                currentCoroutineContext().ensureActive()
                log.warn(
                    "Scheduled refresh of playlist {} failed: {}",
                    request.playlistId,
                    failure.javaClass.simpleName,
                )
            }
            request
        }
    }

    private fun dueRequest(playlist: Playlist, now: Long): RefreshRequest? {
        if (refreshes.isRunning(playlist.id)) return null
        val due = schedules.refreshSchedule(playlist.id)
            .dueFor(playlist, backoff.eligibleAt(playlist.id))
        val catalog = due.catalogMs?.let { it <= now } == true
        val guide = due.guideMs?.let { it <= now } == true
        if (!catalog && !guide) return null
        return RefreshRequest(playlist.id, catalog = catalog, guide = guide, scheduled = true)
    }

    override fun close() {
        scope.cancel()
    }

    companion object {
        const val DEFAULT_TICK_MS = 60_000L
        const val DEFAULT_MAX_DEFER_MS = 2 * 60 * 60_000L
    }
}
