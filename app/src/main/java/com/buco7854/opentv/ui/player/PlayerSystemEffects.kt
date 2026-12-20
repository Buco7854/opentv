package com.buco7854.opentv.ui.player

import android.app.Activity
import androidx.activity.compose.LocalActivity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import android.view.WindowManager
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.annotation.RequiresApi
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import com.buco7854.opentv.R

private const val PIP_ACTION_TOGGLE = "com.buco7854.opentv.player.PIP_TOGGLE"

internal class PlayerSystemController(
    private val context: Context,
    private val activity: Activity?,
    private val player: Player,
    val pipSupported: Boolean,
) {
    fun enterPictureInPicture() {
        val host = activity ?: return
        if (!pipSupported) return
        runCatching { host.enterPictureInPictureMode(pictureInPictureParams()) }
    }

    fun refreshPictureInPicture() {
        val host = activity ?: return
        if (!pipSupported) return
        runCatching { host.setPictureInPictureParams(pictureInPictureParams()) }
    }

    fun toggleOrientation(isLandscape: Boolean) {
        activity?.requestedOrientation =
            if (isLandscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    private fun pictureInPictureParams(): PictureInPictureParams =
        PictureInPictureParams.Builder()
            .apply {
                pipAspectRatio(player.videoSize.width, player.videoSize.height)?.let { ratio ->
                    setAspectRatio(Rational((ratio * 1_000).toInt(), 1_000))
                }
                // The action toggles playWhenReady, so its icon must represent that same
                // intent. isPlaying also becomes false while buffering or focus-suppressed.
                setActions(listOf(playPauseAction(context, player.playWhenReady)))
            }
            .build()
}

@Composable
internal fun rememberPlayerSystemController(player: Player): PlayerSystemController {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val pipSupported = remember(context) {
        context.packageManager.hasSystemFeature(
            android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE,
        )
    }
    return remember(context, activity, player, pipSupported) {
        PlayerSystemController(
            context = context,
            activity = activity,
            player = player,
            pipSupported = pipSupported,
        )
    }
}

@Composable
internal fun PlayerSystemEffects(
    session: PlayerSession,
    controller: PlayerSystemController,
    onHostStopped: () -> Unit = {},
    onHostStarted: () -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(session, lifecycleOwner, onHostStopped, onHostStarted) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    session.onHostStopped()
                    onHostStopped()
                }
                Lifecycle.Event.ON_START -> {
                    session.onHostStarted()
                    onHostStarted()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(session.player, controller) {
        val listener = object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (PipController.isInPip.value) controller.refreshPictureInPicture()
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (PipController.isInPip.value) controller.refreshPictureInPicture()
            }
        }
        session.player.addListener(listener)
        onDispose { session.player.removeListener(listener) }
    }

    DisposableEffect(session, controller, controller.pipSupported) {
        val unregister = if (controller.pipSupported) {
            PipController.registerOnUserLeave {
                val playback = session.state.value
                if (shouldAutoEnterPip(playback.playing, playback.error != null)) {
                    controller.enterPictureInPicture()
                }
            }
        } else {
            {}
        }
        onDispose(unregister)
    }

    DisposableEffect(session.player) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context?, intent: Intent?) {
                if (intent?.action == PIP_ACTION_TOGGLE) session.togglePlayback()
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(PIP_ACTION_TOGGLE),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }
}

/** Window settings belong to the playback destination, across individual episode sessions. */
@Composable
internal fun PlayerWindowEffects() {
    val activity = LocalActivity.current
    val view = LocalView.current
    DisposableEffect(activity, view) {
        val window = activity?.window
        val insetsController = window?.let { WindowInsetsControllerCompat(it, view) }
        val previousCutoutMode = if (window != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            replaceDisplayCutoutMode(window, playerDisplayCutoutMode(Build.VERSION.SDK_INT)!!)
        } else null
        insetsController?.hide(WindowInsetsCompat.Type.systemBars())
        insetsController?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        window?.let { WindowCompat.setDecorFitsSystemWindows(it, false) }
        onDispose {
            insetsController?.show(WindowInsetsCompat.Type.systemBars())
            if (window != null && previousCutoutMode != null &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
            ) {
                replaceDisplayCutoutMode(window, previousCutoutMode)
            }
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
}

/**
 * Full-screen video owns the pixels around a display cutout as well as the ordinary canvas.
 *
 * Without this opt-in Android reserves the camera edge on some phones. The player then shows
 * the Activity's dark-gray launch background beside an otherwise black video surface, which
 * looks like an unexplained gray strip around the notch or punch hole.
 */
@SuppressLint("InlinedApi")
internal fun playerDisplayCutoutMode(sdkInt: Int): Int? = when {
    sdkInt >= Build.VERSION_CODES.R -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    sdkInt >= Build.VERSION_CODES.P -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    else -> null
}

@RequiresApi(Build.VERSION_CODES.P)
private fun replaceDisplayCutoutMode(window: Window, mode: Int): Int {
    val previous = window.attributes.layoutInDisplayCutoutMode
    window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = mode }
    return previous
}

private fun playPauseAction(context: Context, playWhenReady: Boolean): RemoteAction {
    val icon = Icon.createWithResource(
        context,
        if (playWhenReady) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
    )
    val label = context.getString(
        if (playWhenReady) R.string.common_pause else R.string.common_play,
    )
    val pendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent(PIP_ACTION_TOGGLE).setPackage(context.packageName),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    return RemoteAction(icon, label, label, pendingIntent)
}
