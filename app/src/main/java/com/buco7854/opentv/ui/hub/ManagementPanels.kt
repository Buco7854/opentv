package com.buco7854.opentv.ui.hub

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.buco7854.opentv.R
import com.buco7854.opentv.contract.AdminUserDto
import com.buco7854.opentv.contract.SessionCommandDto
import com.buco7854.opentv.hub.HubManagement
import com.buco7854.opentv.hub.HubEndpoints
import com.buco7854.opentv.ui.components.*
import com.buco7854.opentv.ui.player.formatPlaybackClock
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ManagementPanel(actions: PanelActions) = with(actions) {
    when (page.panel) {
        Panel.ADMIN -> PanelList {
            item { AdminNavigation { open(Page(it)) } }
        }
        Panel.ACCOUNT -> {
            val browser = rememberHubPageOpener()
            val source = session.client.source
            PanelList {
                item {
                    Card {
                        val me = session.me
                        DestinationRow(Icons.Outlined.Person, me.displayName.ifBlank { me.username },
                            stringResource(R.string.m_security), external = true) {
                            browser(source, HubEndpoints.webSecurity(source.baseUrl))
                        }
                        ActivityLinks(null)
                    }
                }
            }
        }
        Panel.USERS -> Users()
        Panel.CREATE, Panel.EDIT -> UserForm()
        Panel.TEMPLATE, Panel.PLAYLISTS -> PlaylistAccess()
        Panel.SSO -> ResourcePanel(fetch = { pending() }) { pending ->
            PanelList {
                if (pending.isEmpty()) item { EmptyPanel() }
                items(pending) { identity ->
                    Card {
                        DestinationRow(Icons.Outlined.Person, identity.displayName ?: identity.username ?: identity.subject,
                            listOfNotNull(identity.username, identity.issuer).joinToString(" · ")) {
                            open(Page(Panel.LINK, identity = identity))
                        }
                    }
                }
            }
        }
        Panel.LINK -> LinkIdentity(checkNotNull(page.identity))
        Panel.DEVICES -> Devices()
        Panel.HISTORY -> History()
        Panel.DOWNLOADS -> SharedDownloads()
        Panel.PLAYBACK -> Playback()
        Panel.SETTINGS -> ServerSettings()
    }
}

@Composable
internal fun AdminNavigation(open: (Panel) -> Unit) {
    Card {
        listOf(
            Triple(Panel.USERS, Icons.Outlined.Group, R.string.m_users_hint),
            Triple(Panel.TEMPLATE, Icons.AutoMirrored.Outlined.PlaylistPlay, R.string.m_template_hint),
            Triple(Panel.SSO, Icons.Outlined.VerifiedUser, R.string.m_sso_hint),
            Triple(Panel.PLAYBACK, Icons.Outlined.Devices, R.string.m_playback_hint),
            Triple(Panel.DOWNLOADS, Icons.Outlined.Download, R.string.m_downloads_hint),
            Triple(Panel.SETTINGS, Icons.Outlined.Settings, R.string.m_settings_hint),
        ).forEachIndexed { index, (panel, icon, hint) ->
            if (index > 0) HorizontalDivider()
            DestinationRow(icon, stringResource(panel.title), stringResource(hint)) { open(panel) }
        }
    }
}

@Composable
internal fun PanelActions.ActivityLinks(user: AdminUserDto?) {
    HorizontalDivider()
    DestinationRow(Icons.Outlined.Devices, stringResource(R.string.m_devices), null) {
        open(Page(Panel.DEVICES, user))
    }
    HorizontalDivider()
    DestinationRow(Icons.Outlined.History, stringResource(R.string.m_history), null) {
        open(Page(Panel.HISTORY, user))
    }
}

@Composable
internal fun EmptyPanel() {
    Text(stringResource(R.string.m_empty), Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun ActivityCard(title: String, description: String, actions: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            actions()
        }
    }
}

@Composable
private fun PanelActions.Devices() {
    val id = page.user?.id?.takeUnless { it == session.me.id }
    ResourcePanel(fetch = { sessions(id) }) { devices ->
        val date = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
        PanelList {
            if (devices.isEmpty()) item { EmptyPanel() }
            if (devices.any { it.id != session.me.authSessionId }) item {
                val label = stringResource(if (id == null) R.string.m_end_others else R.string.m_end_all)
                OtvTonalButton(onClick = { ask(label) { submit { revokeAll(id) } } }) { Text(label) }
            }
            items(devices, key = { it.id }) { device ->
                val title = device.deviceName ?: device.clientKind
                ActivityCard(title, "${device.authMethod} · ${date.format(Date(device.lastSeenAtMs))}") {
                    if (device.id == session.me.authSessionId) Text(stringResource(R.string.m_this_device))
                    else ConfirmAction(R.string.m_end, title) { revoke(id, device.id) }
                }
            }
        }
    }
}

@Composable
private fun PanelActions.History() {
    val id = page.user?.id
    ResourcePanel(fetch = { progress(id) }) { points ->
        PanelList {
            if (points.isEmpty()) item { EmptyPanel() }
            else if (id == null) item { ConfirmAction(R.string.m_clear_history, session.me.username) { clearMyProgress() } }
            items(points, key = { it.contentId }) { point ->
                val name = point.title ?: stringResource(R.string.m_removed)
                val details = if (point.durationMs > 0)
                    "${formatPlaybackClock(point.positionMs)} / ${formatPlaybackClock(point.durationMs)}"
                else stringResource(R.string.m_watched)
                ActivityCard(name, details) {
                    ConfirmAction(R.string.common_remove, name) { removeProgress(id, point.contentId) }
                }
            }
        }
    }
}

@Composable
private fun PanelActions.ConfirmAction(label: Int, target: String, request: suspend HubManagement.() -> Unit) {
    val text = stringResource(label)
    OtvTextButton(danger = true, onClick = { ask("$text · $target") { submit(request = request) } }) { Text(text) }
}

@Composable
private fun PanelActions.SharedDownloads() {
    ResourcePanel(fetch = { downloads().groupBy { it.blobId }.values.toList() }) { groups ->
        PanelList {
            if (groups.isEmpty()) item { EmptyPanel() }
            items(groups, key = { it.first().blobId }) { rows ->
                val file = rows.first()
                val status = stringResource(R.string.m_sharing, rows.size)
                ActivityCard(file.title, "${file.status} · $status") {
                    if (file.totalBytes > 0) LinearProgressIndicator(
                        progress = { (file.downloadedBytes.toFloat() / file.totalBytes).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    ConfirmAction(R.string.m_cancel_shared, file.title) { cancelDownload(file.blobId) }
                }
            }
        }
    }
}

@Composable
private fun PanelActions.Playback() {
    ResourcePanel(poll = true, fetch = { playback() }) { streams ->
        PanelList {
            if (streams.isEmpty()) item { EmptyPanel() }
            items(streams, key = { it.id }) { stream ->
                val time = if (stream.live) stringResource(R.string.common_live)
                    else formatPlaybackClock(stream.positionMs) + " / " + formatPlaybackClock(stream.durationMs)
                val user = stream.displayName.ifBlank { stream.username }
                ActivityCard(stream.title, "$user · ${stream.clientKind} · $time") {
                    var composing by remember { mutableStateOf(false) }
                    var text by remember { mutableStateOf("") }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OtvTonalButton(onClick = {
                            submit { control(stream.id, SessionCommandDto(if (stream.paused) "play" else "pause")) }
                        }) { Text(stringResource(if (stream.paused) R.string.common_play else R.string.common_pause)) }
                        OtvTextButton(onClick = { composing = !composing }) { Text(stringResource(R.string.m_message)) }
                        ConfirmAction(R.string.player_stop, "$user · ${stream.title}") { stop(stream.id) }
                    }
                    if (composing) {
                        OutlinedTextField(text, { text = it.take(1000) }, Modifier.fillMaxWidth(),
                            label = { Text(stringResource(R.string.m_message)) })
                        OtvButton(onClick = {
                            val message = text.trim()
                            submit(success = { text = ""; composing = false }) {
                                control(stream.id, SessionCommandDto("message", text = message))
                            }
                        }, enabled = text.isNotBlank() && !saving) { Text(stringResource(R.string.m_send)) }
                    }
                }
            }
        }
    }
}
