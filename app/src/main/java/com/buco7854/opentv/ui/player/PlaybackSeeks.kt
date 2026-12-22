package com.buco7854.opentv.ui.player

import com.buco7854.opentv.core.repo.ResumeRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Main-thread seek state for one player. Ordinary first jumps start immediately. While the
 * viewer is repeating a key or tapping the timeline, keep only the latest destination
 * so intermediate positions don't each tear down an in-flight segment and its cues.
 */
internal class PlaybackSeeks(
    private val scope: CoroutineScope,
    private var resumeMs: Long,
    private val seek: (Long) -> Unit,
) {
    private var trailing: Job? = null
    var pendingMs: Long? = null
        private set

    fun resumeIfPossible(durationMs: Long, seekable: Boolean, live: Boolean) {
        if (resumeMs <= 0 || !seekable || live || durationMs <= 0) return
        val target = resumeMs
        resumeMs = 0
        if (shouldApplyResume(target, durationMs)) seek(target)
    }

    fun request(positionMs: Long, durationMs: Long) {
        resumeMs = 0
        val target = positionMs.coerceIn(0, durationMs)
        // A transient jump into the credits can permanently mark the title watched
        // on a progress tick, or pause ExoPlayer at EOF before a rewind arrives.
        val immediate = trailing == null && ResumeRepository.progress(target, durationMs) != 1f
        trailing?.cancel()
        pendingMs = if (immediate) null else target
        trailing = scope.launch {
            delay(150)
            trailing = null
            val latest = pendingMs ?: return@launch
            pendingMs = null
            seek(latest)
        }
        if (immediate) seek(target)
    }

    /** A room sync, media replacement or replay owns the new timeline immediately. */
    fun reset() {
        resumeMs = 0
        pendingMs = null
        trailing?.cancel()
        trailing = null
    }
}
