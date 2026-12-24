package com.buco7854.opentv.ui.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.buco7854.opentv.data.net.Http
import com.buco7854.opentv.data.prefs.PlaybackChoices
import com.buco7854.opentv.data.prefs.SavedTrack
import com.buco7854.opentv.data.prefs.PlayerSettings
import com.buco7854.opentv.diag.ErrorLog
import com.buco7854.opentv.playback.PlaybackMonitor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class PlaybackUiState(
    val playing: Boolean = true,
    val buffering: Boolean = true,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val isLive: Boolean,
    val error: String? = null,
)

/**
 * Owns one ExoPlayer and all polling/persistence work attached to its lifetime.
 *
 * Compose only renders [state] and sends player commands. Closing the session
 * is idempotent and releases every listener, coroutine, and provider-budget
 * signal owned by playback.
 */
@OptIn(UnstableApi::class)
internal class PlayerSession(
    context: Context,
    url: String,
    title: String,
    settings: PlayerSettings,
    initialLive: Boolean,
    resumeTargetMs: Long,
    private val saveProgress: (positionMs: Long, durationMs: Long) -> Unit,
    private val markWatched: () -> Unit,
    choices: PlaybackChoices = PlaybackChoices(),
    private val saveChoices: (PlaybackChoices.() -> PlaybackChoices) -> Unit = {},
    dataSourceFactory: DataSource.Factory? = null,
    private val onMediaRequestFailed: (statusCode: Int) -> Boolean = { false },
) : AutoCloseable, WatchTogetherPlayer {

    private val closed = AtomicBoolean(false)
    private val playbackMonitorToken = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var resumeAfterStart = false
    private var currentUrl = url
    private var progressEnabled = !initialLive
    private var selectedAudio = choices.audio
    private var selectedSubtitle = choices.subtitle

    private val _state = MutableStateFlow(PlaybackUiState(isLive = initialLive))
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()
    private val playbackEvents = MutableSharedFlow<WatchTogetherPlaybackEvent>(
        extraBufferCapacity = 16,
    )
    override val events: Flow<WatchTogetherPlaybackEvent> = playbackEvents.asSharedFlow()

    val player: ExoPlayer = createPlayer(context, settings, dataSourceFactory)
    private val seeks = PlaybackSeeks(scope, resumeTargetMs, player::seekTo)
    override val positionMs: Long get() = currentPositionMs()
    override val paused: Boolean get() = closed.get() || !player.playWhenReady
    override val playbackRate: Double
        get() = if (closed.get()) 1.0 else player.playbackParameters.speed.toDouble()
    override val isLive: Boolean
        get() = if (closed.get()) {
            state.value.isLive
        } else {
            player.isCurrentMediaItemLive || player.isCurrentMediaItemDynamic
        }
    override val buffering: Boolean
        get() = !closed.get() && player.playbackState == Player.STATE_BUFFERING
    override val ready: Boolean
        get() = !closed.get() &&
            (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_ENDED)

    private val listener = object : Player.Listener {
        override fun onTracksChanged(tracks: Tracks) {
            restoreTrack(tracks, C.TRACK_TYPE_AUDIO, selectedAudio)
            restoreTrack(tracks, C.TRACK_TYPE_TEXT, selectedSubtitle)
        }

        override fun onPlayerError(playbackError: PlaybackException) {
            val responseCode = playbackError.responseCode()
            if (responseCode != null && onMediaRequestFailed(responseCode)) {
                update { copy(error = null, buffering = true) }
                player.prepare()
                player.play()
                return
            }
            ErrorLog.log("Playback: $title", playbackError)
            val cause = playbackError.cause?.message?.let { ": ${ErrorLog.redact(it)}" } ?: ""
            update { copy(error = playbackError.errorCodeName + cause) }
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE) {
                val live = isLive
                update { copy(isLive = live) }
                // Seek as soon as the manifest permits it, before buffering the opening
                // segment and fetching subtitles at the wrong end of a resumed title.
                seeks.resumeIfPossible(player.duration, player.isCurrentMediaItemSeekable, live)
                updatePosition()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            update { copy(playing = playWhenReady) }
            playbackEvents.tryEmit(WatchTogetherPlaybackEvent.Changed(seek = false))
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            playbackEvents.tryEmit(WatchTogetherPlaybackEvent.Changed(seek = false))
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            updatePosition()
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                playbackEvents.tryEmit(WatchTogetherPlaybackEvent.Changed(seek = true))
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            update { copy(buffering = playbackState == Player.STATE_BUFFERING) }
            if (playbackState == Player.STATE_READY) {
                seeks.resumeIfPossible(player.duration, player.isCurrentMediaItemSeekable, isLive)
                // A late resume can synchronously return the player to buffering.
                if (player.playbackState == Player.STATE_READY && seeks.pendingMs == null) {
                    playbackEvents.tryEmit(WatchTogetherPlaybackEvent.Ready)
                }
            } else if (playbackState == Player.STATE_ENDED) {
                if (seeks.pendingMs != null) return
                if (progressEnabled) markWatched()
                // playWhenReady remains true at end-of-stream unless we clear it, which
                // leaves the chrome/PiP showing Pause and makes a replay action ineffective.
                player.pause()
                update { copy(playing = false, buffering = false) }
            }
        }
    }

    init {
        player.addListener(listener)
        player.setPlaybackSpeed(choices.speed ?: 1f)
        restoreTrack(player.currentTracks, C.TRACK_TYPE_TEXT, selectedSubtitle)
        updatePlaybackMonitor(url)
        // Install listeners and saved subtitle policy before the first track selection.
        player.setMediaItem(MediaItem.fromUri(url))
        player.playWhenReady = true
        player.prepare()
        scope.launch {
            while (true) {
                updatePosition()
                delay(500)
            }
        }
        scope.launch {
            while (true) {
                delay(10_000)
                persistProgressIfNeeded(onlyWhilePlaying = true)
            }
        }
    }

    fun togglePlayback() {
        if (closed.get()) return
        when (playerToggleAction(player.playWhenReady, player.playbackState == Player.STATE_ENDED)) {
            PlayerToggleAction.PAUSE -> player.pause()
            PlayerToggleAction.PLAY -> player.play()
            PlayerToggleAction.RESTART -> restartPlayback()
        }
    }

    fun seekBack() = jump(forward = false)
    fun seekForward() = jump(forward = true)

    private fun jump(forward: Boolean) {
        if (closed.get()) return
        if (isLive || player.duration <= 0) {
            seeks.reset()
            if (forward) player.seekForward() else player.seekBack()
        } else {
            val step = if (forward) player.seekForwardIncrement else -player.seekBackIncrement
            scrubTo(currentPositionMs() + step)
        }
    }

    fun scrubTo(positionMs: Long) {
        if (closed.get()) return
        if (isLive || player.duration <= 0) return seekTo(positionMs)
        seeks.request(positionMs, player.duration)
        updatePosition()
    }

    override fun seekTo(positionMs: Long) {
        if (closed.get()) return
        // A room sync can arrive while the initial source is still preparing.
        // That explicit seek supersedes the stored solo resume point.
        seeks.reset()
        player.seekTo(positionMs)
    }

    fun currentPositionMs(): Long =
        if (closed.get()) state.value.positionMs else seeks.pendingMs ?: player.currentPosition.coerceAtLeast(0)

    private fun updatePosition() {
        val position = currentPositionMs()
        val duration = player.duration.coerceAtLeast(0)
        update { copy(positionMs = position, durationMs = duration) }
    }

    override fun play() {
        if (closed.get()) return
        if (player.playbackState == Player.STATE_ENDED) restartPlayback() else player.play()
    }

    override fun pause() {
        if (closed.get()) return
        player.pause()
    }

    override fun setPlaybackRate(rate: Double) {
        if (closed.get()) return
        player.setPlaybackSpeed(rate.toFloat())
    }

    fun playCatchup(url: String) {
        if (closed.get()) return
        seeks.reset()
        // In-screen live catch-up has no durable content identity of its own. Saving
        // it through the original callback would create a VOD resume on the live URL.
        progressEnabled = false
        currentUrl = url
        updatePlaybackMonitor(url)
        update { copy(error = null, isLive = false, buffering = true) }
        player.setMediaItem(MediaItem.fromUri(url))
        player.prepare()
        player.playWhenReady = true
    }

    fun replaceMediaItem(url: String, positionMs: Long?) {
        if (closed.get()) return
        if (url == currentUrl) return
        val resumePlayback = player.playWhenReady
        val resumePosition = seeks.pendingMs ?: positionMs ?: player.currentPosition
        currentUrl = url
        updatePlaybackMonitor(url)
        seeks.reset()
        update { copy(error = null, buffering = true) }
        val mediaItem = MediaItem.fromUri(url)
        if (positionMs == C.TIME_UNSET) {
            player.setMediaItem(mediaItem)
        } else {
            player.setMediaItem(mediaItem, resumePosition.coerceAtLeast(0))
        }
        player.prepare()
        player.playWhenReady = resumePlayback
    }

    fun stopWithError(message: String) {
        if (closed.get()) return
        seeks.reset()
        player.pause()
        player.stop()
        update { copy(playing = false, buffering = false, error = message) }
    }

    /** Explicit recovery after ExoPlayer has exhausted its automatic load retries. */
    fun retry() {
        if (closed.get()) return
        update { copy(error = null, buffering = true) }
        player.prepare()
        player.play()
    }

    fun selectTrack(group: Tracks.Group, index: Int) {
        val tracks = supportedTracks(player.currentTracks, group.type)
        val ordinal = tracks.indexOfFirst { it.group == group && it.index == index }
        if (ordinal < 0) return
        val choice = SavedTrack(ordinal, tracks[ordinal].signature)
        if (group.type == C.TRACK_TYPE_AUDIO) {
            selectedAudio = choice
            saveChoices { copy(audio = choice) }
        } else {
            selectedSubtitle = choice
            saveChoices { copy(subtitle = choice) }
        }
        applyTrack(group.type, tracks[ordinal])
    }

    fun disableSubtitles() {
        selectedSubtitle = SavedTrack.Off
        saveChoices { copy(subtitle = SavedTrack.Off) }
        applyTrack(C.TRACK_TYPE_TEXT, null)
    }

    fun pickSpeed(speed: Float) {
        player.setPlaybackSpeed(speed)
        saveChoices { copy(speed = speed) }
    }

    private fun restoreTrack(tracks: Tracks, type: Int, choice: SavedTrack?) {
        if (choice == null) return
        if (choice == SavedTrack.Off) {
            applyTrack(type, null)
            return
        }
        val supported = supportedTracks(tracks, type)
        val track = supported.getOrNull(choice.index)?.takeIf { it.signature == choice.signature }
            ?: supported.firstOrNull { it.signature == choice.signature }
            ?: supported.singleOrNull { it.matchesLanguageAndRole(choice) }
        if (track != null) applyTrack(type, track)
    }

    private fun applyTrack(type: Int, track: SupportedTrack?) {
        val next = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(type)
            .setTrackTypeDisabled(type, track == null)
            .apply {
                if (track != null) setOverrideForType(TrackSelectionOverride(track.group.mediaTrackGroup, track.index))
            }
            .build()
        if (next != player.trackSelectionParameters) player.trackSelectionParameters = next
    }

    private data class SupportedTrack(val group: Tracks.Group, val index: Int) {
        private val format get() = group.getTrackFormat(index)
        val signature: String get() =
            listOf(format.language.orEmpty(), format.label.orEmpty(), format.roleFlags.toString()).joinToString("|")

        fun matchesLanguageAndRole(choice: SavedTrack): Boolean {
            val language = choice.signature.substringBefore('|')
            return language.isNotBlank() && language != "und" &&
                language.equals(format.language, ignoreCase = true) &&
                choice.signature.substringAfterLast('|').toIntOrNull() == format.roleFlags
        }
    }

    private fun supportedTracks(tracks: Tracks, type: Int): List<SupportedTrack> =
        tracks.groups.filter { it.type == type }.flatMap { group ->
            (0 until group.length).filter(group::isTrackSupported).map { SupportedTrack(group, it) }
        }

    fun onHostStopped() {
        if (closed.get()) return
        resumeAfterStart = player.playWhenReady
        // A stopped process can be killed without another player callback. Save the
        // exact point now instead of losing the last polling interval (or a recent seek).
        persistProgressIfNeeded(onlyWhilePlaying = false)
        player.pause()
    }

    fun onHostStarted() {
        if (closed.get()) return
        if (resumeAfterStart) player.play()
        resumeAfterStart = false
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        persistProgressIfNeeded(onlyWhilePlaying = false)
        if (playbackMonitorOwner.compareAndSet(playbackMonitorToken, null)) {
            PlaybackMonitor.playbackStopped()
        }
        player.removeListener(listener)
        player.release()
        scope.cancel()
    }

    private fun persistProgressIfNeeded(onlyWhilePlaying: Boolean) {
        if (!progressEnabled) return
        if (onlyWhilePlaying && (!player.isPlaying || seeks.pendingMs != null)) return
        val live = player.isCurrentMediaItemLive || player.isCurrentMediaItemDynamic
        val durationMs = player.duration
        if (!shouldPersistProgress(durationMs, live)) return
        saveProgress(seeks.pendingMs ?: player.currentPosition.coerceAtLeast(0), durationMs)
    }

    private fun updatePlaybackMonitor(url: String) {
        playbackMonitorOwner.set(playbackMonitorToken)
        PlaybackMonitor.playbackStarted(url)
    }

    private fun restartPlayback() {
        seeks.reset()
        if (player.isCurrentMediaItemLive || player.isCurrentMediaItemDynamic) {
            player.seekToDefaultPosition()
        } else {
            player.seekTo(0)
        }
        player.play()
    }

    private inline fun update(transform: PlaybackUiState.() -> PlaybackUiState) {
        _state.value = _state.value.transform()
    }

    private companion object {
        /** Animated player-to-player navigation briefly composes both sessions. */
        val playbackMonitorOwner = AtomicReference<Any?>()
    }
}

@OptIn(UnstableApi::class)
private fun createPlayer(
    context: Context,
    settings: PlayerSettings,
    dataSourceFactoryOverride: DataSource.Factory?,
): ExoPlayer {
    val dataSourceFactory = dataSourceFactoryOverride ?: defaultPlayerDataSourceFactory(context)
    val renderersFactory = ToneMappingRenderersFactory(context, displayHdrTypes(context))
        .setEnableDecoderFallback(settings.decoderFallback)
    val loadControl = when (settings.bufferPreset) {
        PlayerSettings.BUFFER_FAST_START ->
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(10_000, 30_000, 1_000, 2_000)
                .build()

        PlayerSettings.BUFFER_STABLE ->
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(30_000, 120_000, 2_500, 5_000)
                .build()

        else -> DefaultLoadControl()
    }
    return ExoPlayer.Builder(context, renderersFactory)
        .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
        .setLoadControl(loadControl)
        .setSeekBackIncrementMs(settings.seekSeconds * 1_000L)
        .setSeekForwardIncrementMs(settings.seekSeconds * 1_000L)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            true,
        )
        .setHandleAudioBecomingNoisy(true)
        .build()
        .apply {
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setPreferredAudioLanguage(settings.preferredAudioLang.ifEmpty { null })
                .setPreferredTextLanguage(settings.preferredTextLang.ifEmpty { null })
                .build()
        }
}

@OptIn(UnstableApi::class)
internal fun defaultPlayerDataSourceFactory(context: Context): DataSource.Factory {
    val httpFactory = OkHttpDataSource.Factory(Http.ok).setUserAgent(Http.userAgent)
    return DefaultDataSource.Factory(context, httpFactory)
}

private fun Throwable.responseCode(): Int? {
    var current: Throwable? = this
    while (current != null) {
        if (current is HttpDataSource.InvalidResponseCodeException) {
            return current.responseCode
        }
        current = current.cause
    }
    return null
}
