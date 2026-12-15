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
    private val resumeTargetMs: Long,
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
    private var resumeApplied = false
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

    val player: ExoPlayer = createPlayer(context, url, settings, dataSourceFactory)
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
                update {
                    copy(isLive = player.isCurrentMediaItemDynamic || player.isCurrentMediaItemLive)
                }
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
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                playbackEvents.tryEmit(WatchTogetherPlaybackEvent.Changed(seek = true))
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            update { copy(buffering = playbackState == Player.STATE_BUFFERING) }
            val live = player.isCurrentMediaItemLive || player.isCurrentMediaItemDynamic
            if (playbackState == Player.STATE_READY) {
                playbackEvents.tryEmit(WatchTogetherPlaybackEvent.Ready)
                if (!resumeApplied && !live) {
                    resumeApplied = true
                    if (shouldApplyResume(resumeTargetMs, player.duration)) {
                        player.seekTo(resumeTargetMs)
                    }
                }
            } else if (playbackState == Player.STATE_ENDED) {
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
        scope.launch {
            while (true) {
                update {
                    copy(
                        positionMs = player.currentPosition.coerceAtLeast(0),
                        durationMs = player.duration.takeIf { it > 0 } ?: 0,
                    )
                }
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

    fun seekBack() {
        if (closed.get()) return
        resumeApplied = true
        player.seekBack()
    }

    fun seekForward() {
        if (closed.get()) return
        resumeApplied = true
        player.seekForward()
    }

    override fun seekTo(positionMs: Long) {
        if (closed.get()) return
        // A room sync can arrive while the initial source is still preparing.
        // That explicit seek supersedes the stored solo resume point.
        resumeApplied = true
        player.seekTo(positionMs)
    }

    fun currentPositionMs(): Long =
        if (closed.get()) state.value.positionMs else player.currentPosition.coerceAtLeast(0)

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
        resumeApplied = true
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
        currentUrl = url
        updatePlaybackMonitor(url)
        resumeApplied = true
        update { copy(error = null, buffering = true) }
        val mediaItem = MediaItem.fromUri(url)
        if (positionMs == C.TIME_UNSET) {
            player.setMediaItem(mediaItem)
        } else {
            val restorePositionMs = (positionMs ?: player.currentPosition).coerceAtLeast(0)
            player.setMediaItem(mediaItem, restorePositionMs)
        }
        player.prepare()
        player.playWhenReady = resumePlayback
    }

    fun stopWithError(message: String) {
        if (closed.get()) return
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
        if (onlyWhilePlaying && !player.isPlaying) return
        val live = player.isCurrentMediaItemLive || player.isCurrentMediaItemDynamic
        val durationMs = player.duration
        if (!shouldPersistProgress(durationMs, live)) return
        saveProgress(player.currentPosition.coerceAtLeast(0), durationMs)
    }

    private fun updatePlaybackMonitor(url: String) {
        playbackMonitorOwner.set(playbackMonitorToken)
        PlaybackMonitor.playbackStarted(url)
    }

    private fun restartPlayback() {
        resumeApplied = true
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
    url: String,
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
            setMediaItem(MediaItem.fromUri(url))
            playWhenReady = true
            prepare()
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
