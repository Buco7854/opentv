package com.buco7854.opentv.server

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** Separate runtime key for the same lease after its solo proxy seat transfers to AAC rescue. */
internal fun transcodeGateId(leaseId: String): String = "transcode:$leaseId"

/**
 * Admits live streams into the shared [ProviderConnections] budget, so the backend enforces a
 * provider's concurrent-stream cap even if a client ignores the UI. Each player tab is one live
 * stream keyed by its session id (its own connection - only the remux shares one between two
 * viewers of the same file). A stream is kept alive by its ongoing requests, or a touch during
 * a continuous transport stream; one that goes quiet is reaped, freeing its slot. A new stream
 * is refused when the provider's other streams (live or remuxed VOD) already fill it - refusing
 * the newcomer rather than cutting off whoever is already watching.
 */
class StreamGate(
    private val connections: ProviderConnections,
    private val clock: ServerClock = ServerClock.SYSTEM,
) {

    private val lastSeen = ConcurrentHashMap<String, Long>()
    private val stateLock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val reaper = scope.launch {
        while (isActive) {
            delay(5_000)
            val cutoff = clock.nowMs() - IDLE_MS
            lastSeen.filterValues { it < cutoff }.forEach(::releaseIfStillIdle)
        }
    }

    /** Complete one reaper decision made from [observedLastSeenMs]. */
    internal fun releaseIfStillIdle(sid: String, observedLastSeenMs: Long) {
        synchronized(stateLock) {
            if (lastSeen[sid] == observedLastSeenMs) {
                lastSeen.remove(sid)
                connections.close(sid)
            }
        }
    }

    fun close() {
        reaper.cancel()
        scope.cancel()
        lastSeen.keys.toList().forEach(::release)
    }

    /** Register or refresh live stream [sid] on [providerKey]; false when the provider is full. */
    fun admit(sid: String, providerKey: String, limit: Int): Boolean =
        synchronized(stateLock) {
            if (refreshLocked(sid)) return@synchronized true
            // A live viewer's connection is its own (share key = the session id).
            if (!connections.tryOpenStream(sid, providerKey, sid, limit) { release(sid) }) {
                return@synchronized false
            }
            lastSeen[sid] = clock.nowMs()
            true
        }

    /** A segment of an existing read needs no new provider account lookup. */
    fun refresh(sid: String): Boolean = synchronized(stateLock) { refreshLocked(sid) }

    private fun refreshLocked(sid: String): Boolean {
        if (!lastSeen.containsKey(sid) || !connections.isOpen(sid)) return false
        lastSeen[sid] = clock.nowMs()
        connections.touch(sid)
        return true
    }

    fun touch(sid: String) { refresh(sid) }

    fun release(sid: String) {
        synchronized(stateLock) {
            lastSeen.remove(sid)
            connections.close(sid)
        }
    }

    /** Count other reads. A direct VOD or solo audio rescue can have a different key from the room. */
    fun otherStreams(providerKey: String, leaseId: String, group: String): Int =
        connections.distinctStreams(providerKey, setOf(leaseId, transcodeGateId(leaseId), group))

    companion object {
        /** Reap a stream this long after its last request/touch (segments arrive far faster). */
        private const val IDLE_MS = 20_000L
    }
}
