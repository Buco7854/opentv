package com.buco7854.opentv.server

import java.nio.file.Files
import java.nio.file.Path
import java.util.BitSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * One prepared VOD HLS session: the playlist shape it published, the ffmpeg run currently
 * producing segments for it, and the provider connection that run holds.
 */
internal class RemuxSession(
    val id: String,
    val dir: Path,
    val url: String,
    // Groups sessions that share one provider's connection allowance.
    val providerKey: String,
    // The share group holding this session's one provider connection: a lone viewer's own
    // session id, or a watch-together room id shared by all its members (so a synced room
    // reads the file once). Two sessions with the same shareKey never double-count a seat.
    val shareKey: String,
    // How many reads that provider permits at once (its max_connections).
    @Volatile var connectionLimit: Int,
    val audioIndex: Int,
    val durationSec: Double,
    // Target segment length (ffmpeg -hls_time). Actual boundaries are in `starts`.
    val segLenSec: Double,
    // Start time (s) of each segment. For copied video these fall on real keyframes so
    // the playlist's durations match the media exactly; uniform otherwise.
    val starts: List<Double>,
    // A catch-up timeshift: the provider serves it sequentially and ffmpeg can't -ss
    // into it, so it's produced from the start with no restart/prune/read throttle.
    val timeshift: Boolean,
    val transcodeVideo: Boolean,
    val videoCodec: String,
    val audio: MediaStreamInfo,
    val subs: List<MediaStreamInfo>,
    val audioLabels: List<String>,
    val subLabels: List<String>,
    val nativeVideoCopy: Boolean,
    @Volatile var lastAccessMs: Long,
    /** Monotonic timings span /remux/start and the later HLS fragment request. */
    val startupStartedNs: Long,
    val connectionLimitMs: Long,
    val ffprobeMs: Long,
    @Volatile var playlistPreparationMs: Long = 0,
    // The running ffmpeg, and the first segment of the latest run (-1 before first launch).
    @Volatile var process: Process? = null,
    @Volatile var startNumber: Int = -1,
    // Highest segment index this run has written. Only moves forward within a run (reset
    // on each launch), so pruning segments behind the playhead can't drag it back.
    @Volatile var writtenHead: Int = -1,
) {
    // Keep progress scans and pruning consistent with the currently installed run.
    val fragmentLock = Any()
    val firstFragmentRequestNs = AtomicLong()
    // Accessed only under the remux launch lock.
    var lastLaunchNs: Long? = null
    val firstLaunchStartedNs = AtomicLong()
    val firstLaunchFinishedNs = AtomicLong()
    val firstInitReadyNs = AtomicLong()
    val firstSegmentReadyNs = AtomicLong()
    val firstLaunchSegment = AtomicLong(-1)
    val startupLogged = AtomicBoolean()

    val playlistFile: Path get() = dir.resolve("main.m3u8")
    val initFile: Path get() = dir.resolve("init.mp4")
    val logFile: Path get() = dir.resolve("ffmpeg.log")

    // Coverage belongs to one session and track. Disjoint FFmpeg runs cannot
    // establish whether a gap between them contains dialogue.
    val requestedSubtitles = ConcurrentHashMap.newKeySet<Int>()
    private val savedWindows = mutableMapOf<Int, BitSet>()

    fun rememberWindows(track: Int, first: Int, last: Int) = synchronized(fragmentLock) {
        savedWindows.getOrPut(track) { BitSet() }.set(first, last + 1)
    }

    fun hasSavedWindow(track: Int, n: Int) = synchronized(fragmentLock) {
        savedWindows[track]?.get(n) == true
    }

    fun subtitleFile(index: Int): Path = dir.resolve("sub_$index.vtt")
    fun segmentFile(n: Int): Path = dir.resolve("main$n.m4s")

    // A previous seek can finish after a rewind. Protect the file from its
    // pruning pass until all concurrent viewers have opened and served it.
    private val readers = mutableMapOf<Int, Int>()

    /** Both players may request different fragments around the same seek. Pick the first
     * missing one in that small window, even if the player buffering ahead arrived first. */
    fun firstMissing(target: Int?, n: Int): Int {
        if (target == null || n !in target..target + 2) return n
        return (target until n).firstOrNull { !Files.exists(segmentFile(it)) } ?: n
    }

    fun segmentAt(seconds: Double): Int {
        val index = starts.binarySearch(seconds)
        return if (index >= 0) index else (-index - 2).coerceAtLeast(0)
    }

    suspend fun withSegment(n: Int, serve: suspend (Path) -> Unit) {
        synchronized(fragmentLock) { readers[n] = (readers[n] ?: 0) + 1 }
        try {
            serve(segmentFile(n))
        } finally {
            synchronized(fragmentLock) {
                val remaining = readers.getValue(n) - 1
                if (remaining == 0) readers.remove(n) else readers[n] = remaining
            }
        }
    }

    fun pruneThrough(last: Int) = synchronized(fragmentLock) {
        for (n in last downTo 0) {
            if (n in readers || !Files.deleteIfExists(segmentFile(n))) break
        }
    }

    /** Real length of each segment, from the boundaries the playlist was built on. */
    fun segmentLengths(): List<Double> = starts.indices.map { n ->
        ((if (n + 1 < starts.size) starts[n + 1] else durationSec) - starts[n]).coerceAtLeast(0.001)
    }

    /** The media-time window segment [n] covers. */
    fun segmentWindow(n: Int): ClosedFloatingPointRange<Double> {
        val from = starts.getOrElse(n) { durationSec }
        val to = if (n + 1 < starts.size) starts[n + 1] else durationSec
        return from..to
    }
}
