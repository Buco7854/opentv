package com.buco7854.opentv.server

import com.buco7854.opentv.contract.*
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.http.content.LocalFileContent
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import com.buco7854.opentv.core.log.ProviderSecrets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal fun remuxSessionId(
    url: String,
    capabilities: MediaCapabilities,
    audioIndex: Int,
    group: String,
    timeshift: Boolean = false,
): String = shortSha1("$url@${capabilities.fingerprint}@$audioIndex@$group@timeshift:$timeshift")

private val PROVIDER_USER_INFO = Regex("""(?i)(https?://)[^/@\s"'<>]+@""")

/** [ProviderSecrets] covers Xtream path/query credentials; URI user-info needs masking too. */
internal fun redactProviderMediaText(text: String): String =
    ProviderSecrets.redact(
        PROVIDER_USER_INFO.replace(text) { match -> "${match.groupValues[1]}•••@" }
    )

/**
 * ffmpeg-backed VOD playback for browsers.
 *
 * A file is served as a VOD HLS playlist (all segments listed up front from the known
 * duration) played by hls.js; one long ffmpeg produces segments on demand, and a
 * backward or far-forward seek kills it and restarts at the target segment. Video is
 * copied when the lease's client capabilities can decode it and transcoded to H.264
 * otherwise; audio in an exposed remux is normalized to AAC.
 *
 * This class owns session lifetime, segment production and HTTP serving; the pipeline it
 * runs lives in [RemuxCommandBuilder], the documents it publishes in [RemuxPlaylists], and
 * the cues it accumulates in [SubtitleCueStore].
 *
 * Provider connections: one read per session (a seek kills the previous first),
 * concurrent reads per provider capped at its max_connections (LRU-evicted past that),
 * and an idle session's ffmpeg reaped quickly.
 */
class RemuxService(
    private val http: ServerHttp,
    private val connections: ProviderConnections,
    private val videoEncoder: String = "libx264",
    x264Preset: String = "veryfast",
    private val processRunner: MediaProcessRunner = JvmMediaProcessRunner,
) {
    private val log = LoggerFactory.getLogger("opentv")

    // Encoder for non-browser-playable video (HEVC...). Software libx264 by default;
    // OPENTV_VIDEO_ENCODER selects a hardware encoder, or "copy"/none/off to never
    // transcode. OPENTV_X264_PRESET trades software speed against size.
    private val videoTranscodeOff = videoEncoder.lowercase() in setOf("copy", "none", "off", "disabled")

    /** The file has one audio track and no text subtitles: nothing to expose. */
    class NoExtraTracksException : Exception("This file has no additional tracks to expose")

    /** The provider's other active streams already fill its connection allowance. */
    class ConnectionLimitException(val limit: Int) :
        Exception("The provider allows only $limit connection${if (limit == 1) "" else "s"} at once, all in use")

    class StartResult(
        val id: String,
        val playlistUrl: String,
        val durationSec: Double?,
        val audioIndex: Int,
        val audioTracks: List<String>,
        val subtitleTracks: List<String>,
        /** Non-H.264 video that will be copied (not transcoded). */
        val nativeVideoCopy: Boolean,
    )

    private val sessions = ConcurrentHashMap<String, RemuxSession>()
    /** Serializes every start/stop of a read, so the per-provider connection cap holds
     *  and there is no per-session lock-ordering hazard. */
    private val launchLock = Any()
    private val root: Path = Files.createTempDirectory("opentv-remux")
    private val subtitles = SubtitleCueStore(root)
    private val mediaProbe = MediaProbe(http, processRunner, root)
    private val ffmpeg = FfmpegSupport(processRunner)
    private val commands = RemuxCommandBuilder({ http.userAgent }, videoEncoder, x264Preset, ffmpeg)

    companion object {
        private const val IDLE_TIMEOUT_MS = 30_000L
        private const val EVICT_TIMEOUT_MS = 10 * 60_000L
        /** How long a segment/init request waits for ffmpeg to write it. */
        private const val SEGMENT_WAIT_MS = 20_000L
        /** Maximum wait for a subtitle window that hasn't been extracted yet. */
        private const val SUBTITLE_WAIT_MS = 8_000L
        private const val SUBTITLE_SETTLE_MS = 500L
        /** Segments kept behind the current one before deletion, to bound disk use. */
        private const val KEEP_BEHIND = 4
        // Nothing is decodable until one whole fragment closes, so this is the floor on
        // time-to-first-frame. Copied video can only cut on a source keyframe, so a shorter
        // target helps exactly as far as the provider's GOP allows and costs more segments.
        private const val COPY_SEGMENT_SEC = 2
        private const val TRANSCODE_SEGMENT_SEC = 3
        /** Subtitle codecs ffmpeg can convert to WebVTT (bitmap subs cannot). */
        private val TEXT_SUB_CODECS = setOf("subrip", "srt", "ass", "ssa", "webvtt", "mov_text", "text")
        // Our fMP4 segments start at clock 0, so a cue's local time is the media time as-is.
        private const val TIMESTAMP_MAP = "X-TIMESTAMP-MAP=MPEGTS:0,LOCAL:00:00:00.000"
    }

    /** ffmpeg+ffprobe presence, re-checked periodically after a negative result. */
    val available: Boolean get() = ffmpeg.available

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var running = true
    private val reaper = scope.launch {
        while (isActive) {
            delay(5_000)
            val now = System.currentTimeMillis()
            sessions.values.forEach { session ->
                // Free the provider connection once the player stops asking for segments.
                if (session.process != null && now - session.lastAccessMs > IDLE_TIMEOUT_MS) {
                    stopReading(session)
                }
                if (now - session.lastAccessMs > EVICT_TIMEOUT_MS) evict(session)
            }
        }
    }

    /** Stop all processes and remove the temporary artifact tree. */
    fun close() {
        if (!running) return
        running = false
        reaper.cancel()
        scope.cancel()
        sessions.values.toList().forEach(::evict)
        runCatching { deleteTree(root) }
    }

    private fun deleteTree(dir: Path) =
        Files.walk(dir).use { tree ->
            tree.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }

    /** Kill a session's ffmpeg and wait for it to exit; leaves the connection reservation. */
    private fun killProcess(session: RemuxSession) {
        synchronized(launchLock) {
            session.process?.let { process ->
                runCatching { process.destroyForcibly() }
                runCatching {
                    if (!process.waitFor(3, TimeUnit.SECONDS)) {
                        process.destroyForcibly()
                        process.waitFor(3, TimeUnit.SECONDS)
                    }
                }
            }
            synchronized(session.fragmentLock) {
                // The playlist and sidecars remain available while playback is paused.
                // Keep this run's coverage until the next launch replaces it.
                session.process = null
            }
        }
    }

    /** Stop a session's read and release its provider connection (idle reap, close, or an
     *  eviction by another stream). */
    private fun stopReading(session: RemuxSession) {
        try {
            killProcess(session)
        } finally {
            connections.close(session.id)
        }
    }

    // Under launchLock so it can't race a launch into a half-deleted dir.
    private fun evict(session: RemuxSession) {
        synchronized(launchLock) {
            if (sessions[session.id] !== session) return
            stopReading(session)
            sessions.remove(session.id)
            runCatching { deleteTree(session.dir) }
        }
    }

    fun stop(id: String) {
        sessions[id]?.let { evict(it) }
    }

    /** Stop only reads owned by this playback lease/share group. */
    fun stopGroup(group: String) {
        sessions.values.filter { it.shareKey == group }.forEach { evict(it) }
    }

    /** Only a preparation still owned by the current room may retire the previous reads. */
    internal fun retireSuperseded(id: String, groups: Set<String>) {
        sessions.values.filter { it.id != id && it.shareKey in groups }.forEach { evict(it) }
    }

    /** Read-only snapshot of a live session's ffmpeg pipeline, for the admin dashboard's
     *  "why is this transcoding/remuxing" panel. Null when the session is gone. */
    data class RemuxDiagnostics(
        val videoCodec: String,
        val transcodeVideo: Boolean,
        val videoEncoder: String,
        val nativeVideoCopy: Boolean,
        val audioCodec: String,
        val audioChannels: Int?,
        val audioLabel: String?,
        val subtitleCount: Int,
        val segmentCount: Int,
        val timeshift: Boolean,
        val providerKey: String,
        val connectionLimit: Int,
        val ffmpegRunning: Boolean,
        val durationSec: Double?,
        val lastLog: String?,
    )

    fun diagnostics(id: String): RemuxDiagnostics? {
        val session = sessions[id] ?: return null
        return RemuxDiagnostics(
            videoCodec = session.videoCodec,
            transcodeVideo = session.transcodeVideo,
            videoEncoder = videoEncoder,
            nativeVideoCopy = session.nativeVideoCopy,
            audioCodec = session.audio.codec,
            audioChannels = session.audio.channels,
            audioLabel = session.audioLabels.getOrNull(session.audioIndex),
            subtitleCount = session.subLabels.size,
            segmentCount = session.starts.size,
            timeshift = session.timeshift,
            providerKey = session.providerKey,
            connectionLimit = session.connectionLimit,
            ffmpegRunning = session.process?.isAlive == true,
            durationSec = session.durationSec.takeIf { it > 0 },
            lastLog = lastLogLine(session),
        )
    }

    /** ffmpeg echoes the input URL in its errors, and that URL carries the provider's
     *  credentials - this line is served to the viewer and shown on the admin dashboard. */
    private fun lastLogLine(session: RemuxSession): String? = runCatching {
        Files.readString(session.logFile).trim().lines().lastOrNull { it.isNotBlank() }
    }.getOrNull()?.let(::redactProviderMediaText)

    // ---- start / playlist ----

    /**
     * Prepare an HLS session for [url] with audio track [audioIndex], writing its VOD
     * playlist. ffmpeg is not started until the first segment is fetched. [connectionLimit]
     * is how many concurrent reads the provider permits (its max_connections).
     */
    internal fun start(
        url: String,
        audioIndex: Int,
        capabilities: MediaCapabilities,
        timeshift: Boolean,
        connectionLimit: Int,
        group: String,
        supersede: Set<String>,
        startupStartedNs: Long = System.nanoTime(),
        connectionLimitMs: Long = 0,
        audioLabel: String? = null,
    ): StartResult {
        val cap = connectionLimit.coerceAtLeast(1)
        val requestedId = remuxSessionId(url, capabilities, audioIndex, group, timeshift)
        if (audioLabel == null) prepared(requestedId, cap)?.let { return it }

        // Refuse a new stream when the provider's other streams (live or other VOD) already
        // fill its connection allowance, so the viewer sees a clear message instead of bumping
        // someone else off. Reads owned by this room's members are the transition's inputs: a
        // required remux replaces them, while fully capable direct-play VOD retains them and lets
        // the newcomer's later /stream request receive provider_capacity if no seat is free.
        // Checked before probing, since ffprobe itself may open one provider connection.
        val providerKey = providerKeyOf(url)
        if (connections.distinctStreams(providerKey, supersede + group) >= cap) {
            throw ConnectionLimitException(connectionLimit)
        }

        val probeStartedNs = System.nanoTime()
        val probed = mediaProbe.inspect(url) { reserveProbeConnection(requestedId, url, providerKey, connectionLimit) }
        val probeFinishedNs = System.nanoTime()
        val ffprobeMs = elapsedMs(probeStartedNs, probeFinishedNs)
        val audios = probed.streams.filter { it.type == "audio" }
        val subs = probed.streams.filter { it.type == "subtitle" && it.codec.lowercase() in TEXT_SUB_CODECS }
        val video = probed.streams.firstOrNull { it.type == "video" }
            ?: throw IllegalStateException("No video stream found")
        if (audios.isEmpty()) throw IllegalStateException("No audio stream found")
        val decodableVideo = capabilities.videoDecodable(video.codec)
        val decodableAudio = if (capabilities.selectsTracksInBand) {
            // An in-band player may select any language, so direct play is safe only when none
            // of the source's audio choices would disappear behind an unsupported codec.
            audios.all { capabilities.audioDecodable(it.codec) }
        } else {
            // Browser playback exposes only the first muxed audio stream without remuxing.
            capabilities.audioDecodable(audios.firstOrNull()?.codec)
        }
        val tracksDirectlySelectable = capabilities.selectsTracksInBand ||
            audios.size <= 1 && subs.isEmpty()
        if (!timeshift && decodableVideo && decodableAudio && tracksDirectlySelectable) {
            throw NoExtraTracksException()
        }
        val duration = probed.durationSec?.takeIf { it.isFinite() && it > 0 }
            ?: throw IllegalStateException("The source has no known duration")

        val audioLabels = MediaTrackLabels.audio(audios)
        val selectedAudio = if (audioLabel == null) {
            audioIndex.takeIf { it in audios.indices } ?: 0
        } else {
            val exact = audioLabels.indexOfFirst { it.equals(audioLabel, ignoreCase = true) }
            val baseLabel = audioLabel.substringBefore(" · ")
            val sameLanguage = audioLabels.indices.singleOrNull {
                audioLabels[it].substringBefore(" · ").equals(baseLabel, ignoreCase = true)
            }
            if (exact >= 0) exact else sameLanguage ?: 0
        }
        val id = remuxSessionId(url, capabilities, selectedAudio, group, timeshift)
        prepared(id, cap)?.let { return it }

        // Copy any video the client reported as decodable; transcode the rest unless disabled.
        val transcode = !decodableVideo && !videoTranscodeOff
        val nativeVideoCopy = !video.codec.equals("h264", ignoreCase = true) && !transcode
        // Transcoded video has keyframes forced on every boundary, so uniform segments are
        // exact. For a copied local file, reading its keyframes lists each segment's true
        // length cheaply. Reading them off a remote stream means downloading the whole file
        // (tens of seconds), so there we take uniform segments — hls.js re-anchors each one by
        // its own timestamps, so the small drift from real keyframe cuts is invisible.
        val segLen = if (transcode) TRANSCODE_SEGMENT_SEC.toDouble() else COPY_SEGMENT_SEC.toDouble()
        val useKeyframes = !transcode && !isProviderUrl(url)
        val starts = mediaProbe.segmentStarts(
            if (useKeyframes) mediaProbe.keyframes(url) else null,
            segLen,
            duration,
        )
        val audio = audios.getOrElse(selectedAudio) { audios.first() }
        val dir = Files.createDirectories(root.resolve(id))

        val session = RemuxSession(
            id, dir, url, providerKey, group, cap, selectedAudio,
            duration, segLen, starts, timeshift, transcode, video.codec, audio, subs,
            audioLabels, MediaTrackLabels.subtitles(subs), nativeVideoCopy,
            System.currentTimeMillis(),
            startupStartedNs,
            connectionLimitMs,
            ffprobeMs,
        )
        // Publish the viable replacement before retiring old reads. Preparation failures leave
        // existing viewers untouched.
        return synchronized(launchLock) {
            prepared(id, cap)?.let { return@synchronized it }
            try {
                Files.writeString(session.playlistFile, RemuxPlaylists.media(session))
            } catch (error: Throwable) {
                runCatching { deleteTree(session.dir) }
                throw error
            }
            session.playlistPreparationMs = elapsedMs(probeFinishedNs)
            sessions[id] = session
            log.debug("remux {}: prepared ({}s, {} segs, video {} [{}], {} audio, {} subs)",
                id, duration, starts.size, video.codec,
                if (transcode) "->h264/$videoEncoder" else "copy", audios.size, subs.size)
            StartResult(id, playlistUrl(id, subs.isNotEmpty()), duration, session.audioIndex, session.audioLabels,
                session.subLabels, nativeVideoCopy)
        }
    }

    /** ffprobe opens one of the provider's connections; hold a slot for the length of the probe
     *  so it can't push the provider over its cap. Local files touch no provider. */
    private fun reserveProbeConnection(
        id: String,
        url: String,
        providerKey: String,
        connectionLimit: Int,
    ): AutoCloseable? {
        if (!isProviderUrl(url)) return null
        val probeId = "probe:$id"
        if (!connections.tryOpenStream(probeId, providerKey, probeId, connectionLimit, {})) {
            throw ConnectionLimitException(connectionLimit)
        }
        return AutoCloseable { connections.close(probeId) }
    }

    private fun prepared(id: String, connectionLimit: Int? = null): StartResult? =
        sessions[id]?.let { session ->
            connectionLimit?.let { session.connectionLimit = it }
            session.lastAccessMs = System.currentTimeMillis()
            StartResult(
                id,
                playlistUrl(id, session.subLabels.isNotEmpty()),
                session.durationSec.takeIf { duration -> duration > 0 },
                session.audioIndex,
                session.audioLabels,
                session.subLabels,
                session.nativeVideoCopy,
            )
        }

    // Subtitles live in a master playlist as WebVTT renditions; without them the media playlist serves directly.
    private fun playlistUrl(id: String, hasSubs: Boolean) =
        "/api/v1/remux/$id/${if (hasSubs) "master.m3u8" else "main.m3u8"}"

    // ---- on-demand segments ----

    // A seek overwrites the sidecars, even when the browser still has video
    // buffered from that run. Move used tracks aside before launching FFmpeg.
    // Parse and persist outside the launch lock, never opening another provider read.
    private fun preserveSubtitles(session: RemuxSession) {
        val first = session.startNumber
        if (first < 0 || session.requestedSubtitles.isEmpty()) return
        val last = synchronized(session.fragmentLock) { writtenThrough(session) }
        if (last < first) return
        for (track in session.requestedSubtitles) {
            val file = session.subtitleFile(track)
            val archived = file.resolveSibling("saved_${track}_${System.nanoTime()}.vtt")
            if (runCatching { Files.move(file, archived) }.isFailure) continue
            scope.launch {
                try {
                    val text = runCatching { Files.readString(archived) }.getOrNull() ?: return@launch
                    val snapshot = subtitles.merge(session.url, track, text)
                    val until = session.starts.binarySearch(snapshot.extractedThrough)
                    val beforeLastCue = if (until >= 0) until - 1 else -until - 3
                    // hls.js asks for the previous window first, just as on a fresh seek.
                    session.rememberWindows(track, maxOf(0, first - 1), maxOf(last, beforeLastCue))
                } finally {
                    runCatching { Files.deleteIfExists(archived) }
                }
            }
        }
    }

    // Always called under launchLock (from ensureReaching), so it can't race evict.
    private fun launch(session: RemuxSession, startNumber: Int) {
        if (sessions[session.id] !== session) return // evicted; don't spawn an orphan
        killProcess(session)
        preserveSubtitles(session)
        Files.createDirectories(session.dir)
        // Reserve the provider slot (this file's connection, shared with any other viewer of
        // it, evicting background downloads if need be); the callback stops this session if
        // we're ever bumped.
        if (!connections.tryOpenStream(
                session.id,
                session.providerKey,
                session.shareKey,
                session.connectionLimit,
                { stopReading(session) },
            )
        ) {
            throw ConnectionLimitException(session.connectionLimit)
        }
        val launchStartedNs = System.nanoTime()
        if (session.firstLaunchStartedNs.compareAndSet(0, launchStartedNs)) {
            session.firstLaunchSegment.set(startNumber.toLong())
        }
        val rapidRestart = isProviderUrl(session.url) && session.lastLaunchNs?.let {
            launchStartedNs - it < TimeUnit.SECONDS.toNanos(5)
        } == true
        val process = try {
            processRunner.start(
                MediaProcessRequest(
                    command = commands.build(session, startNumber, rapidRestart),
                    // Bare fMP4 init filenames land in the session directory on every OS.
                    workingDirectory = session.dir,
                    appendStderrFile = session.logFile,
                    // This pipeline writes only files. Never leave an unread child pipe.
                    discardStdout = true,
                )
            )
        } catch (error: Throwable) {
            // Command construction and ProcessBuilder.start both happen after reservation.
            // Without a process, no later request or reaper could release this seat.
            connections.close(session.id)
            throw error
        }
        session.lastLaunchNs = launchStartedNs
        if (isProviderUrl(session.url)) http.traffic.remuxStarted(restart = session.startNumber >= 0)
        session.firstLaunchFinishedNs.compareAndSet(0, System.nanoTime())
        synchronized(session.fragmentLock) {
            session.process = process
            session.startNumber = startNumber
            session.writtenHead = startNumber - 1
        }
        // Reap natural completion immediately. Waiting only for a later segment request or the
        // 30-second idle sweep leaves a finished ffmpeg's provider seat artificially occupied.
        scope.launch {
            runCatching { process.waitFor() }
            synchronized(launchLock) {
                if (session.process === process) {
                    // Close while holding the same lock used by relaunch: an old completion
                    // must not decide to close, lose the lock to a replacement launch, and
                    // then remove the replacement process's newly registered provider seat.
                    connections.close(session.id)
                }
            }
        }
        log.debug("remux {}: ffmpeg from segment {} ({})", session.id, startNumber,
            if (session.transcodeVideo) "transcode" else "copy")
    }

    /** Under the session's fragment lock, return the highest complete segment, or -1.
     *  FFmpeg renames complete segments into place. Start from the last recorded head
     *  because video buffering can already have pruned the files behind it. */
    private fun writtenThrough(session: RemuxSession): Int {
        if (session.startNumber < 0) return -1
        var n = maxOf(session.startNumber, session.writtenHead + 1)
        while (Files.exists(session.segmentFile(n))) n++
        session.writtenHead = n - 1
        return session.writtenHead
    }

    /** Decide whether the running ffmpeg can reach segment [n] soon, or restart it there. */
    private fun ensureReaching(session: RemuxSession, n: Int, roomSeekMs: Long? = null): Process? =
        synchronized(launchLock) {
            if (sessions[session.id] !== session) return@synchronized null
            val process = session.process
            val alive = process != null && process.isAlive
            if (session.timeshift) {
                // Can't seek a timeshift; it only plays forward from the start. Relaunch
                // from 0 if the read was reaped; otherwise wait for it to reach [n].
                if (!alive) launch(session, 0)
                return@synchronized session.process
            }
            // A concurrent request can finish the fragment while we wait for launchLock.
            if (alive && Files.exists(session.segmentFile(n))) return@synchronized process
            // ffmpeg will deliver it only if it's just ahead of what's written. Anything else - a
            // seek back to a pruned segment, or far past the write head - needs a restart.
            val written = synchronized(session.fragmentLock) { writtenThrough(session) }
            // Keep sequential and adjacent pipelined reads together. Waiting for
            // FFmpeg to crawl across skipped fragments at 1.5x can stall a seek.
            val target = roomSeekMs?.let { session.segmentAt(it / 1000.0) }
            val start = session.firstMissing(target, n)
            // A deliberate seek just beyond the current buffer can take several seconds at
            // FFmpeg's paced read rate. Restart once there, then share its initial burst.
            val jumping = target == start && start > session.startNumber + 2
            val willReachSoon = alive && !jumping && start > written && start <= written + 2
            if (!willReachSoon) launch(session, start)
            session.process
        }

    private enum class Production { READY, SUPERSEDED, FAILED }

    /** Follow a replacement run that can still satisfy this request. A displaced reader
     * must never kill the new process or restart at its old position. */
    private suspend fun produce(
        session: RemuxSession,
        n: Int,
        file: Path,
        roomSeekMs: Long?,
    ): Production {
        session.firstFragmentRequestNs.compareAndSet(0, System.nanoTime())
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SEGMENT_WAIT_MS)
        var process = ensureReaching(session, n, roomSeekMs) ?: return Production.SUPERSEDED
        var retried = false
        while (true) {
            awaitFile(session, process, file, deadline)
            if (Files.exists(file)) {
                recordStartupReady(session)
                return Production.READY
            }
            synchronized(launchLock) {
                val current = session.process
                if (current !== process) {
                    // A second player may have asked for the previous fragment slightly later.
                    // It owns the restart. Only wait if our fragment is still on its path.
                    if (current == null || n < session.startNumber || n > session.writtenHead + 3 ||
                        System.nanoTime() >= deadline
                    ) return Production.SUPERSEDED
                    process = current
                } else {
                    stopReading(session)
                    if (retried || System.nanoTime() >= deadline) return Production.FAILED
                    // A stale single-connection provider can drop the first open.
                    retried = true
                    process = ensureReaching(session, n) ?: return Production.SUPERSEDED
                }
            }
        }
    }

    /** Emit one correlated record once both init and the first media fragment are usable. */
    private fun recordStartupReady(session: RemuxSession) {
        val now = System.nanoTime()
        recordInitReady(session, now)
        session.firstSegmentReadyNs.compareAndSet(0, now)
        val initReadyNs = session.firstInitReadyNs.get()
        val segmentReadyNs = session.firstSegmentReadyNs.get()
        if (initReadyNs == 0L || segmentReadyNs == 0L ||
            !session.startupLogged.compareAndSet(false, true)
        ) return
        val launchStartedNs = session.firstLaunchStartedNs.get()
        val launchFinishedNs = session.firstLaunchFinishedNs.get()
        log.debug(
            "media_start id={} connection_limit_ms={} ffprobe_ms={} playlist_ms={} " +
                "ffmpeg_launch_ms={} init_ms={} first_segment_ms={} fragment_wait_ms={} " +
                "total_ms={} segment_target_s={} first_segment={} video_mode={} audio_codec={}",
            session.id,
            session.connectionLimitMs,
            session.ffprobeMs,
            session.playlistPreparationMs,
            elapsedMs(launchStartedNs, launchFinishedNs),
            elapsedMs(launchFinishedNs, initReadyNs),
            elapsedMs(launchFinishedNs, segmentReadyNs),
            elapsedMs(session.firstFragmentRequestNs.get(), segmentReadyNs),
            elapsedMs(session.startupStartedNs, segmentReadyNs),
            session.segLenSec,
            session.firstLaunchSegment.get(),
            if (session.transcodeVideo) "transcode" else "copy",
            session.audio.codec,
        )
    }

    private fun recordInitReady(session: RemuxSession, now: Long = System.nanoTime()) {
        if (session.firstInitReadyNs.get() == 0L && hasContent(session.initFile)) {
            session.firstInitReadyNs.compareAndSet(0, now)
        }
    }

    /** False if the caller has already been answered. A seek that moved the shared
     * read elsewhere is retryable, unlike a provider capacity refusal. */
    private suspend fun produceOrRefuse(
        session: RemuxSession,
        n: Int,
        file: Path,
        call: ApplicationCall,
        roomSeekMs: Long? = null,
    ): Boolean {
        try {
            val result = withContext(Dispatchers.IO) { produce(session, n, file, roomSeekMs) }
            when (result) {
                Production.READY -> return true
                Production.FAILED -> failed(session, call)
                Production.SUPERSEDED -> {
                    call.response.header(HttpHeaders.CacheControl, "no-store")
                    call.response.header(HttpHeaders.RetryAfter, "1")
                    call.respond(HttpStatusCode.ServiceUnavailable, ApiErrorDto("seek_superseded", "Playback moved"))
                }
            }
        } catch (error: ConnectionLimitException) {
            call.respond(
                HttpStatusCode.TooManyRequests,
                ApiErrorDto("provider_capacity", error.message ?: "Provider connection limit reached"),
            )
        }
        return false
    }

    /** Wait (bounded) for ffmpeg to write [file], failing fast if it dies first. */
    private suspend fun awaitFile(session: RemuxSession, process: Process, file: Path, deadline: Long) {
        // Check a freshly launched seek promptly, then return to the steady polling interval.
        var intervalMs = 25L
        while (session.process === process && process.isAlive && !Files.exists(file) && System.nanoTime() < deadline) {
            recordInitReady(session)
            delay(intervalMs)
            intervalMs = minOf(100L, intervalMs * 2)
        }
        recordInitReady(session)
    }

    /** Delete segments well behind the one being served, bounding disk without disturbing
     *  the ffmpeg that is writing ahead. */
    private fun pruneBehind(session: RemuxSession, current: Int) {
        // A timeshift can't be re-produced (no -ss), so keep everything already streamed.
        if (session.timeshift) return
        val lastToPrune = current - KEEP_BEHIND - 1
        if (lastToPrune < 0) return
        synchronized(session.fragmentLock) {
            // Buffered video can advance while subtitles are off or still loading.
            // Record the write head before deleting files the next scan depends on.
            val pruneThrough = if (session.startNumber < 0 || lastToPrune <= session.writtenHead) {
                lastToPrune
            } else {
                minOf(lastToPrune, writtenThrough(session))
            }
            session.pruneThrough(pruneThrough)
        }
    }

    // ---- HTTP ----

    // hls.js fetches the init file before the first media fragment. Forward a validated
    // resume hint only along master -> video playlist -> init, never to individual fragments.
    private fun RemuxSession.openingPosition(call: ApplicationCall): Double? =
        call.request.queryParameters["start"]?.toDoubleOrNull()?.takeIf {
            !timeshift && it > 0 && it < durationSec
        }

    private fun RemuxSession.openingQuery(call: ApplicationCall, mediaQuery: String): String {
        val position = openingPosition(call) ?: return mediaQuery
        val separator = if (mediaQuery.isEmpty()) "?" else "&"
        return "$mediaQuery${separator}start=$position"
    }

    suspend fun playlist(id: String, call: ApplicationCall, mediaQuery: String = "") {
        val session = touched(id) ?: return notFound(call)
        val stored = withContext(Dispatchers.IO) { Files.readString(session.playlistFile) }
        respondPlaylist(call, RemuxPlaylists.withMediaQuery(stored, mediaQuery, session.openingQuery(call, mediaQuery)))
    }

    suspend fun master(id: String, call: ApplicationCall, mediaQuery: String = "") {
        val session = touched(id) ?: return notFound(call)
        respondPlaylist(call, RemuxPlaylists.master(session, mediaQuery, session.openingQuery(call, mediaQuery)))
    }

    suspend fun subtitlePlaylist(id: String, index: Int, call: ApplicationCall, mediaQuery: String = "") {
        val session = touched(id) ?: return notFound(call)
        if (index !in session.subs.indices) return notFound(call)
        respondPlaylist(call, RemuxPlaylists.subtitles(session, index, mediaQuery))
    }

    suspend fun initSegment(id: String, call: ApplicationCall) {
        val session = touched(id) ?: return notFound(call)
        connections.touch(id)
        val init = session.initFile
        // ffmpeg leaves init.mp4 empty until the first segment is written; wait for that,
        // not init's mere existence, or hls.js gets a 0-byte init and can't decode.
        if (!hasContent(init)) {
            val start = session.startNumber.takeIf { it >= 0 } ?: session.openingPosition(call)?.let {
                session.segmentAt(it)
            } ?: 0
            if (!produceOrRefuse(session, start, session.segmentFile(start), call)) return
        }
        if (!hasContent(init)) return failed(session, call)
        respondFile(call, init, ContentType.parse("video/mp4"))
    }

    suspend fun segment(id: String, n: Int, call: ApplicationCall, roomSeekMs: Long? = null) {
        val session = touched(id) ?: return notFound(call)
        if (n !in session.starts.indices) return notFound(call)
        connections.touch(id)
        session.withSegment(n) { segment ->
            if (!withContext(Dispatchers.IO) { Files.exists(segment) } &&
                !produceOrRefuse(session, n, segment, call, roomSeekMs)
            ) return@withSegment
            if (!withContext(Dispatchers.IO) { Files.exists(segment) }) return@withSegment failed(session, call)
            withContext(Dispatchers.IO) { pruneBehind(session, n) }
            respondFile(call, segment, ContentType.parse("video/iso.segment"))
        }
    }

    /** One subtitle segment: the store's cues overlapping this video segment, timestamp-mapped. */
    suspend fun subtitleSegment(id: String, index: Int, n: Int, call: ApplicationCall) {
        val session = touched(id) ?: return notFound(call)
        if (index !in session.subs.indices || n !in session.starts.indices) return notFound(call)
        val body = withContext(Dispatchers.IO) {
            val cues = awaitSubtitleWindow(session, index, n)
            buildString {
                append("WEBVTT\n").append(TIMESTAMP_MAP).append("\n\n")
                cues.forEach { append(it.block).append("\n\n") }
            }
        }
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.respondText(body, ContentType.parse("text/vtt"))
    }

    private suspend fun awaitSubtitleWindow(
        session: RemuxSession,
        index: Int,
        n: Int,
    ): List<SubtitleCue> {
        val window = session.segmentWindow(n)
        session.requestedSubtitles.add(index)
        val file = session.subtitleFile(index)
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SUBTITLE_WAIT_MS)
        var intervalMs = 50L
        var previousSize = -1L
        var settledAt = Long.MAX_VALUE
        var previousProcess: Process? = null
        var extractedThrough = 0.0
        var cues = emptyList<SubtitleCue>()
        while (true) {
            if (sessions[session.id] !== session) return emptyList()
            val process: Process?
            val start: Int
            val written: Int
            synchronized(session.fragmentLock) {
                process = session.process
                start = session.startNumber
                written = writtenThrough(session)
            }
            // A backward seek can request subtitles before the new video run starts.
            // hls.js also asks for the segment immediately preceding its seek target.
            val complete = process != null && !process.isAlive && process.exitValue() == 0
            val videoReady = start >= 0 && n >= start - 1 && (written >= n || complete)
            val finished = videoReady || session.hasSavedWindow(index, n) || System.nanoTime() >= deadline
            val size = if (finished) 0L else runCatching { Files.size(file) }.getOrDefault(0L)
            if (finished || size != previousSize || process !== previousProcess) {
                val fresh = runCatching { Files.readString(file) }.getOrNull()
                val snapshot = subtitles.merge(session.url, index, fresh)
                cues = snapshot.cues.filter { it.start < window.endInclusive && it.end > window.start }
                extractedThrough = snapshot.extractedThrough
                previousSize = size
                previousProcess = process
                settledAt = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SUBTITLE_SETTLE_MS)
            }
            // Copied video can cut only every few target durations. The sidecar may
            // already cover this window while video fragment n is still far ahead.
            val extracted = start >= 0 && n >= start && written >= start && extractedThrough >= window.endInclusive
            // hls.js caches this entire window. When subtitles lead the video and only
            // part of the window is available, allow successive lines to flush together.
            // A tail from the preceding window alone says nothing about new dialogue.
            if (finished || extracted) return cues
            if (System.nanoTime() >= settledAt &&
                cues.any { it.start >= window.start || it.end >= window.endInclusive }
            ) return cues
            delay(intervalMs)
            intervalMs = minOf(200L, intervalMs * 2)
        }
    }

    private fun touched(id: String): RemuxSession? =
        sessions[id]?.also { it.lastAccessMs = System.currentTimeMillis() }

    private fun hasContent(path: Path): Boolean = Files.exists(path) && Files.size(path) > 0L

    private suspend fun respondPlaylist(call: ApplicationCall, body: String) {
        call.response.header(HttpHeaders.CacheControl, "no-store")
        call.respondText(body, ContentType.parse("application/vnd.apple.mpegurl"))
    }

    /** Surface ffmpeg's last log line when it produced nothing, instead of a silent 404. */
    private suspend fun failed(session: RemuxSession, call: ApplicationCall) {
        val tail = withContext(Dispatchers.IO) { lastLogLine(session) }?.takeIf { it.isNotBlank() }
        log.warn("remux {}: ffmpeg produced no output{}", session.id, tail?.let { " - $it" } ?: "")
        call.respondText(tail ?: "ffmpeg produced no output", ContentType.Text.Plain, HttpStatusCode.BadGateway)
    }

    private suspend fun respondFile(call: ApplicationCall, path: Path, type: ContentType) {
        if (!Files.exists(path)) return notFound(call)
        val (size, modifiedMs) = withContext(Dispatchers.IO) {
            Files.size(path) to Files.getLastModifiedTime(path).toMillis()
        }
        val etag = "\"${shortSha1("${path.fileName}:$size:$modifiedMs")}\""
        call.response.header(HttpHeaders.CacheControl, "private, no-cache")
        call.response.header(HttpHeaders.ETag, etag)
        if (call.request.headers[HttpHeaders.IfNoneMatch]
                ?.split(',')
                ?.any { it.trim().removePrefix("W/") == etag } == true
        ) {
            call.respond(HttpStatusCode.NotModified)
            return
        }
        // LocalFileContent streams from disk and lets PartialContent satisfy a seek range
        // without first allocating and reading the entire fragment.
        call.respond(LocalFileContent(path.toFile(), type))
    }

    private suspend fun notFound(call: ApplicationCall) =
        call.respondText("Not found", ContentType.Text.Plain, HttpStatusCode.NotFound)

    private fun elapsedMs(startNs: Long, endNs: Long = System.nanoTime()): Long =
        if (startNs <= 0L || endNs < startNs) 0 else (endNs - startNs) / 1_000_000
}
