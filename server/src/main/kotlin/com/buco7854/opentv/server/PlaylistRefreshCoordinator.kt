package com.buco7854.opentv.server

import com.buco7854.opentv.core.repo.RefreshBackoff
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One unit of catalog and/or guide maintenance for a playlist. */
internal data class RefreshRequest(
    val playlistId: Long,
    val catalog: Boolean,
    val guide: Boolean,
    val force: Boolean = false,
    /** Automatic due work: the repositories relax their interactive throttles for it. */
    val scheduled: Boolean = false,
) {
    /** A running request that already does at least this work can answer this caller too. */
    fun coveredBy(running: RefreshRequest): Boolean =
        (!catalog || running.catalog) && (!guide || running.guide) && (!force || running.force)
}

internal data class RefreshOutcome(
    val catalogChanged: Boolean,
    /** One of [com.buco7854.opentv.contract.PlaylistEpgRefreshStatus]. */
    val epgStatus: String,
    /** Some requested part failed without aborting the whole request (the guide). */
    val partialFailure: Boolean = false,
)

/**
 * The single execution path for manual and scheduled refreshes.
 *
 * - Per playlist, work never overlaps: an equivalent in-flight request is joined and
 *   any other request queues behind it.
 * - Across playlists, heavy work is serialized so two large sources never compete for
 *   the one SQLite writer or the provider budget at once.
 * - Work runs in a scope owned here, so a caller leaving (closed tab, timeout) never
 *   cancels a catalog swap halfway; only [close] does.
 * - [authorize] runs after the job reaches the front of the queue, so an authority
 *   revoked while waiting stops it before any provider or database work.
 */
internal class PlaylistRefreshCoordinator(
    private val backoff: RefreshBackoff,
    private val clock: ServerClock,
    private val execute: suspend (RefreshRequest) -> RefreshOutcome,
) : AutoCloseable {
    private class Flight(val request: RefreshRequest, val result: Deferred<RefreshOutcome>)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val heavy = Mutex()
    private val lock = Any()
    private val flights = HashMap<Long, Flight>()
    private val failed = HashSet<Long>()

    suspend fun run(
        request: RefreshRequest,
        authorize: suspend () -> Unit = {},
    ): RefreshOutcome = submit(request, authorize).await()

    fun submit(
        request: RefreshRequest,
        authorize: suspend () -> Unit = {},
    ): Deferred<RefreshOutcome> = synchronized(lock) {
        val previous = flights[request.playlistId]
        if (previous != null && request.coveredBy(previous.request)) return previous.result
        lateinit var flight: Flight
        val result = scope.async(start = CoroutineStart.LAZY) {
            try {
                previous?.result?.join()
                heavy.withLock {
                    authorize()
                    record(request.playlistId) { execute(request) }
                }
            } finally {
                synchronized(lock) {
                    if (flights[request.playlistId] === flight) flights.remove(request.playlistId)
                }
            }
        }
        flight = Flight(request, result)
        flights[request.playlistId] = flight
        result.start()
        result
    }

    fun isRunning(playlistId: Long): Boolean = synchronized(lock) { playlistId in flights }

    fun lastFailed(playlistId: Long): Boolean = synchronized(lock) { playlistId in failed }

    /** Forget a deleted playlist's failure state. */
    fun forget(playlistId: Long) = synchronized(lock) {
        failed.remove(playlistId)
        backoff.succeeded(playlistId)
    }

    private suspend fun record(
        playlistId: Long,
        work: suspend () -> RefreshOutcome,
    ): RefreshOutcome {
        val outcome = try {
            work()
        } catch (failure: Exception) {
            currentCoroutineContext().ensureActive()
            markFailed(playlistId, true)
            throw failure
        }
        markFailed(playlistId, outcome.partialFailure)
        return outcome
    }

    private fun markFailed(playlistId: Long, value: Boolean) = synchronized(lock) {
        if (value) {
            failed += playlistId
            backoff.failed(playlistId, clock.nowMs())
        } else {
            failed -= playlistId
            backoff.succeeded(playlistId)
        }
    }

    override fun close() {
        scope.cancel()
    }
}
