package com.buco7854.opentv.core.repo

import com.buco7854.opentv.core.model.ResumePoint
import com.buco7854.opentv.core.storage.ResumeStore
import com.buco7854.opentv.core.util.nowMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Persists VOD playback positions. Saves are fire-and-forget on an internal
 * scope so they complete even while the player screen is being disposed.
 */
class ResumeRepository(
    private val store: ResumeStore,
    private val scope: CoroutineScope,
    private val clock: () -> Long = ::nowMs,
) {

    companion object {
        /** Don't store trivially-short progress, or resume right before the end. */
        const val MIN_POSITION_MS = 10_000L
        const val END_GUARD_MS = 15_000L
        private const val MAX_AGE_MS = 90L * 24 * 60 * 60 * 1000
        fun progress(positionMs: Long, durationMs: Long): Float? {
            if (durationMs <= 0 || positionMs <= 0) return null
            val fraction = positionMs.toDouble() / durationMs
            return when {
                fraction >= 0.95 -> 1f
                positionMs < MIN_POSITION_MS -> null
                durationMs - positionMs < END_GUARD_MS -> 1f
                else -> fraction.toFloat()
            }
        }

        // A 0/0 row represents completion without inventing a playback duration.
        fun storedProgress(positionMs: Long, durationMs: Long): Float? =
            if (positionMs == 0L && durationMs == 0L) 1f else progress(positionMs, durationMs)
    }

    /** Fraction watched keyed by stream URL. A value of 1 represents a watched title. */
    val progressByUrl: Flow<Map<String, Float>> = store.observeAll().map { points ->
        buildMap {
            for (p in points) {
                storedProgress(p.positionMs, p.durationMs)?.let { put(p.url, it) }
            }
        }
    }

    suspend fun resumePositionFor(url: String): Long? {
        val point = store.get(url) ?: return null
        return point.positionMs.takeIf { storedProgress(it, point.durationMs)?.let { value -> value < 1f } == true }
    }

    /** Save a position or record completion for [url]. */
    fun save(url: String, positionMs: Long, durationMs: Long) {
        scope.launch { saveNow(url, positionMs, durationMs) }
    }

    fun clear(url: String) {
        scope.launch { clearNow(url) }
    }

    /** Persists before returning, for callers that must publish a completed write. */
    suspend fun saveNow(url: String, positionMs: Long, durationMs: Long): Float? {
        val progress = progress(positionMs, durationMs)
        if (progress == 1f) {
            markWatched(url)
            return progress
        }
        val point = progress?.let { ResumePoint(url, positionMs, durationMs, clock()) }
        return if (store.writeIncomplete(url, point)) progress else 1f
    }

    suspend fun markWatched(url: String) = store.upsert(ResumePoint(url, 0, 0, clock()))

    suspend fun clearNow(url: String) = store.delete(url)

    /** Wipes all saved progress for a playlist's channels. */
    suspend fun clearForPlaylist(playlistId: Long) = store.deleteForPlaylist(playlistId)

    fun pruneOld() {
        scope.launch { store.prune(clock() - MAX_AGE_MS) }
    }
}
