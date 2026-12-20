package com.buco7854.opentv.ui.components

import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DownloadDone
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.buco7854.opentv.R
import com.buco7854.opentv.core.model.Download
import com.buco7854.opentv.core.model.DownloadStatus
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.buco7854.opentv.OpenTvApp
import com.buco7854.opentv.download.DownloadRepository.UnconfirmedDeletion
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

private const val POST_NOTIFICATIONS_PERMISSION = "android.permission.POST_NOTIFICATIONS"

class DownloadActionsViewModel(app: Application) : AndroidViewModel(app) {
    private val downloads = OpenTvApp.graph.downloads

    fun pause(download: Download) {
        viewModelScope.launch { downloads.pause(download) }
    }

    fun resume(download: Download) {
        viewModelScope.launch { downloads.resume(download) }
    }

    // Finish a confirmed delete even if the user leaves the dialog during storage I/O.
    fun delete(download: Download) = viewModelScope.async { downloads.delete(download) }

    fun removeFromList(failure: UnconfirmedDeletion) {
        viewModelScope.launch { downloads.removeFromList(failure) }
    }
}

internal enum class DownloadControl {
    ACTIVE,
    RESUME,
    RETRY,
    DOWNLOADED,
    DOWNLOAD,
}

internal fun downloadControl(status: Int?): DownloadControl = when (status) {
    DownloadStatus.RUNNING,
    DownloadStatus.QUEUED,
    DownloadStatus.PREPARING -> DownloadControl.ACTIVE
    DownloadStatus.PAUSED -> DownloadControl.RESUME
    DownloadStatus.HUB_SIGNED_OUT,
    DownloadStatus.HUB_UNREACHABLE,
    DownloadStatus.HUB_CAPACITY,
    DownloadStatus.HUB_GONE,
    DownloadStatus.FAILED,
    DownloadStatus.CANCELLED -> DownloadControl.RETRY
    DownloadStatus.DONE -> DownloadControl.DOWNLOADED
    else -> DownloadControl.DOWNLOAD
}

internal fun launchDownloadWithNotificationPermission(
    sdkInt: Int,
    permissionGranted: Boolean,
    requestPermission: () -> Unit,
    enqueue: () -> Unit,
) {
    if (sdkInt >= Build.VERSION_CODES.TIRAMISU && !permissionGranted) {
        requestPermission()
    }
    // Notification permission affects visibility, not whether the transfer is allowed.
    enqueue()
}

@Composable
internal fun rememberDownloadWithNotificationPermission(): ((() -> Unit) -> Unit) {
    val context = LocalContext.current
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* The download was already enqueued; refusal only hides its notification. */ }
    return { enqueue ->
        launchDownloadWithNotificationPermission(
            sdkInt = Build.VERSION.SDK_INT,
            permissionGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(
                    context,
                    POST_NOTIFICATIONS_PERMISSION,
                ) == PackageManager.PERMISSION_GRANTED,
            requestPermission = {
                notificationPermission.launch(POST_NOTIFICATIONS_PERMISSION)
            },
            enqueue = enqueue,
        )
    }
}

/**
 * Stateful download control: tap toggles download/pause/resume, long-press deletes.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun DownloadStateIcon(
    state: Download?,
    onDownload: () -> Unit,
    viewModel: DownloadActionsViewModel = viewModel(),
) {
    var confirmDelete by remember(state?.id) { mutableStateOf(false) }
    val launchDownload = rememberDownloadWithNotificationPermission()

    fun longPress(): (() -> Unit)? = state?.let { { confirmDelete = true } }

    if (state == null) {
        IconButton(
            onClick = { launchDownload(onDownload) },
            modifier = Modifier.focusHighlight(),
        ) {
            Icon(
                Icons.Outlined.Download,
                contentDescription = stringResource(R.string.downloads_download),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        return
    }

    when (downloadControl(state.status)) {
        DownloadControl.ACTIVE -> Box(
            Modifier
                .size(48.dp)
                .focusHighlight(CircleShape)
                .dpadLongClick(longPress())
                .clip(CircleShape)
                .combinedClickable(
                    onClick = { viewModel.pause(state) },
                    onLongClick = { confirmDelete = true },
                ),
            contentAlignment = Alignment.Center,
        ) {
            val fraction = if (state.totalBytes > 0) {
                (state.downloadedBytes.toFloat() / state.totalBytes).coerceIn(0f, 1f)
            } else null
            if (fraction != null &&
                state.status in listOf(DownloadStatus.RUNNING, DownloadStatus.PREPARING)
            ) {
                CircularProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.size(26.dp),
                    strokeWidth = 2.5.dp,
                    color = MaterialTheme.colorScheme.onSurface,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
            } else {
                CircularProgressIndicator(
                    modifier = Modifier.size(26.dp),
                    strokeWidth = 2.5.dp,
                    color = MaterialTheme.colorScheme.onSurface,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
            }
            Icon(
                Icons.Rounded.Pause,
                contentDescription = stringResource(R.string.downloads_pause_download),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp),
            )
        }

        DownloadControl.RESUME -> Box(
            Modifier
                .size(48.dp)
                .focusHighlight(CircleShape)
                .dpadLongClick(longPress())
                .clip(CircleShape)
                .combinedClickable(
                    onClick = { launchDownload { viewModel.resume(state) } },
                    onLongClick = { confirmDelete = true },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Rounded.PlayArrow,
                contentDescription = stringResource(R.string.downloads_resume_download),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }

        DownloadControl.RETRY -> Box(
            Modifier
                .size(48.dp)
                .focusHighlight(CircleShape)
                .dpadLongClick(longPress())
                .clip(CircleShape)
                .combinedClickable(
                    onClick = { launchDownload { viewModel.resume(state) } },
                    onLongClick = { confirmDelete = true },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Outlined.Refresh,
                contentDescription = stringResource(R.string.common_retry),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }

        DownloadControl.DOWNLOADED -> Box(
            Modifier
                .size(48.dp)
                .focusHighlight(CircleShape)
                .dpadLongClick(longPress())
                .clip(CircleShape)
                .combinedClickable(onClick = { confirmDelete = true }, onLongClick = { confirmDelete = true }),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.DownloadDone, contentDescription = stringResource(R.string.downloads_downloaded), tint = MaterialTheme.colorScheme.onSurface)
        }

        DownloadControl.DOWNLOAD -> IconButton(
            onClick = { launchDownload(onDownload) },
            modifier = Modifier.focusHighlight(),
        ) {
            Icon(Icons.Outlined.Download, contentDescription = stringResource(R.string.downloads_download), tint = MaterialTheme.colorScheme.onSurface)
        }
    }

    if (confirmDelete) {
        DownloadDeleteDialog(state, onDismiss = { confirmDelete = false }, viewModel = viewModel)
    }
}

@Composable
internal fun DownloadDeleteDialog(
    item: Download,
    onDismiss: () -> Unit,
    viewModel: DownloadActionsViewModel = viewModel(),
) {
    var failure by remember(item.id) { mutableStateOf<UnconfirmedDeletion?>(null) }
    var deleting by remember(item.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val cancelFocus = remember { FocusRequester() }
    RequestInitialFocusOnTv(cancelFocus, failure)
    val message = when {
        failure != null -> R.string.downloads_forget_text
        item.status == DownloadStatus.DONE -> R.string.downloads_delete_file_text
        else -> R.string.downloads_delete_partial_text
    }

    val title = if (failure == null) R.string.downloads_remove_title else R.string.downloads_delete_failed
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(message, item.title)) },
        confirmButton = {
            OtvTextButton(
                enabled = !deleting,
                danger = true,
                onClick = {
                    val unconfirmed = failure
                    if (unconfirmed != null) {
                        viewModel.removeFromList(unconfirmed)
                        onDismiss()
                    } else {
                        deleting = true
                        val deletion = viewModel.delete(item)
                        scope.launch {
                            failure = deletion.await()
                            deleting = false
                            if (failure == null) onDismiss()
                        }
                    }
                },
            ) {
                if (deleting) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Text(stringResource(if (failure == null) R.string.common_delete else R.string.downloads_forget))
                }
            }
        },
        dismissButton = {
            OtvTextButton(onClick = onDismiss, modifier = Modifier.focusRequester(cancelFocus)) {
                Text(stringResource(if (deleting) R.string.common_close else R.string.common_cancel))
            }
        },
    )
}
