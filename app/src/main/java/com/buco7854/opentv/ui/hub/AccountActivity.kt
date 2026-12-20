package com.buco7854.opentv.ui.hub

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.buco7854.opentv.R
import com.buco7854.opentv.core.log.rethrowCancellation
import com.buco7854.opentv.ui.components.*
import com.buco7854.opentv.ui.player.formatPlaybackClock
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

private data class Confirmation(val message: String, val request: AccountRequest<Unit>)

@Composable
internal fun AccountActivity(session: AccountSession, page: AccountPage) {
    var revision by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Confirmation?>(null) }
    val scope = rememberCoroutineScope()
    val ask: (Confirmation) -> Unit = { if (!saving) confirm = it }

    Column {
        if (failed) Text(stringResource(R.string.m_save_failed), Modifier.padding(12.dp),
            color = MaterialTheme.colorScheme.error)
        when (page) {
            AccountPage.DEVICES -> Devices(session, revision, ask)
            AccountPage.HISTORY -> History(session, revision, ask)
            AccountPage.OVERVIEW -> error("Overview has no activity list")
        }
    }
    if (saving) OtvProgressBar(Modifier.fillMaxWidth())
    confirm?.let { action ->
        val cancel = remember { FocusRequester() }
        RequestInitialFocusOnTv(cancel)
        AlertDialog(
            onDismissRequest = { confirm = null },
            text = { Text(action.message) },
            confirmButton = {
                OtvButton(onClick = {
                    confirm = null
                    saving = true
                    failed = false
                    scope.launch {
                        try {
                            session.request(action.request)
                            revision++
                        } catch (e: Exception) {
                            e.rethrowCancellation()
                            failed = true
                        } finally {
                            saving = false
                        }
                    }
                }) { Text(stringResource(R.string.m_confirm)) }
            },
            dismissButton = {
                OtvTextButton(onClick = { confirm = null }, modifier = Modifier.focusRequester(cancel)) {
                    Text(stringResource(R.string.common_cancel))
                }
            },
        )
    }
}

@Composable
private fun <T : Any> ActivityList(
    session: AccountSession,
    revision: Int,
    fetch: AccountRequest<T>,
    rows: LazyListScope.(T) -> Unit,
) {
    var data by remember { mutableStateOf<T?>(null) }
    var error by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(revision, retry) {
        error = false
        try {
            data = session.request(fetch)
        } catch (e: Exception) {
            e.rethrowCancellation()
            error = true
        }
    }
    if (error) AccountLoadError { retry++ }
    val value = data
    if (value != null) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) { rows(value) }
    } else if (!error) {
        PendingRows(3, Modifier.padding(top = 14.dp))
    }
}

@Composable
private fun Devices(session: AccountSession, revision: Int, ask: (Confirmation) -> Unit) {
    val date = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    ActivityList(session, revision, fetch = { credentials ->
        coroutineScope {
            val current = async { me(credentials).authSessionId }
            accountSessions(credentials) to current.await()
        }
    }) { (devices, current) ->
        if (devices.isEmpty()) item { EmptyActivity() }
        if (devices.any { it.id != current }) item {
            val label = stringResource(R.string.m_end_others)
            OtvTonalButton(onClick = { ask(Confirmation(label) { revokeOtherSessions(it) }) }) { Text(label) }
        }
        items(devices, key = { it.id }) { device ->
            val title = device.deviceName ?: device.clientKind
            ActivityCard(title, "${device.authMethod} · ${date.format(Date(device.lastSeenAtMs))}") {
                if (device.id == current) Text(stringResource(R.string.m_this_device))
                else ConfirmAction(R.string.m_end, title, ask) { revokeSession(it, device.id) }
            }
        }
    }
}

@Composable
private fun History(session: AccountSession, revision: Int, ask: (Confirmation) -> Unit) {
    ActivityList(session, revision, fetch = { accountProgress(it) }) { points ->
        if (points.isEmpty()) item { EmptyActivity() }
        else item {
            ConfirmAction(R.string.m_clear_history, session.source.accountLabel, ask) { clearMyProgress(it) }
        }
        items(points, key = { it.contentId }) { point ->
            val name = point.title ?: stringResource(R.string.m_removed)
            val details = if (point.durationMs > 0)
                "${formatPlaybackClock(point.positionMs)} / ${formatPlaybackClock(point.durationMs)}"
            else stringResource(R.string.m_watched)
            ActivityCard(name, details) {
                ConfirmAction(R.string.common_remove, name, ask) { removeProgress(it, point.contentId) }
            }
        }
    }
}

@Composable
private fun EmptyActivity() {
    Text(stringResource(R.string.m_empty), Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ActivityCard(title: String, description: String, action: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            action()
        }
    }
}

@Composable
private fun ConfirmAction(label: Int, target: String, ask: (Confirmation) -> Unit, request: AccountRequest<Unit>) {
    val text = stringResource(label)
    OtvTextButton(danger = true, onClick = { ask(Confirmation("$text · $target", request)) }) { Text(text) }
}
