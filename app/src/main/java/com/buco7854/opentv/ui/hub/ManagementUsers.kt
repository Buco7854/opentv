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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.buco7854.opentv.R
import com.buco7854.opentv.contract.*
import com.buco7854.opentv.core.net.Urls
import com.buco7854.opentv.hub.HubEndpoints
import com.buco7854.opentv.ui.components.*
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

@Composable
internal fun PanelActions.Users() {
    var filter by remember { mutableStateOf("") }
    Column {
        OutlinedTextField(filter, { filter = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            singleLine = true, label = { Text(stringResource(R.string.common_search)) })
        ResourcePanel(fetch = { users() }) { users ->
            val matches = remember(filter, users) {
                users.filter { it.username.contains(filter, true) || it.displayName.contains(filter, true) }
            }
            PanelList {
                item {
                    ResourcePanel(fetch = { passwordEnabled() }) { enabled ->
                        if (enabled) OtvButton(onClick = { open(Page(Panel.CREATE)) }) {
                            Text(stringResource(R.string.m_create))
                        } else Text(stringResource(R.string.m_no_password))
                    }
                }
                if (matches.isEmpty()) item { EmptyPanel() }
                items(matches, key = { it.id }) { user ->
                    val admin = user.effectiveRole == "ADMIN"
                    val status = when (user.status) {
                        "ACTIVE" -> R.string.m_active
                        "DISABLED" -> R.string.m_disabled
                        else -> R.string.m_invited
                    }
                    val role = stringResource(if (admin) R.string.m_admin else R.string.m_member)
                    Card {
                        DestinationRow(
                            if (admin) Icons.Outlined.AdminPanelSettings else Icons.Outlined.Person,
                            user.displayName.ifBlank { user.username },
                            "@${user.username} · $role · ${stringResource(status)}",
                        ) { open(Page(Panel.EDIT, user)) }
                    }
                }
            }
        }
    }
}

private fun PanelActions.showActivation(token: String) {
    activation = HubEndpoints.webRoot(session.client.baseUrl) + "activate#token=" + Urls.percentEncode(token)
}

@Composable
internal fun PanelActions.UserForm() {
    val user = page.user
    val self = user?.id == session.me.id
    var username by remember { mutableStateOf(user?.username.orEmpty()) }
    var name by remember { mutableStateOf(user?.displayName.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var admin by remember { mutableStateOf(user?.manualRole == "ADMIN") }
    val role = if (admin) "ADMIN" else "USER"
    var status by remember { mutableStateOf(user?.status) }
    PanelList {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(username, { username = it }, Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text(stringResource(R.string.account_username)) })
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text(stringResource(R.string.m_display)) })
                if (user == null) {
                    OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        label = { Text(stringResource(R.string.playlist_field_password)) },
                        supportingText = { Text(stringResource(R.string.m_password_hint)) })
                }
                if (!self) {
                    ToggleRow(stringResource(R.string.m_admin), admin) { admin = !admin }
                    if (user != null) {
                        val next = if (status == "ACTIVE") "DISABLED" else "ACTIVE"
                        if (next in user.settableStatuses) {
                            ToggleRow(stringResource(R.string.m_active), status == "ACTIVE") { status = next }
                        }
                    }
                }
                val saveLabel = stringResource(if (user == null) R.string.m_create else R.string.common_save)
                val confirm = stringResource(R.string.m_confirm_user, username, if (admin)
                    stringResource(R.string.m_admin) else stringResource(R.string.m_member))
                OtvButton(enabled = username.isNotBlank() && !saving, onClick = {
                    val login = username.trim()
                    val display = name.trim()
                    val save = {
                        if (user == null) {
                            val request = CreateUserRequestDto(login, display, role, password.takeIf { it.isNotEmpty() })
                            submit(success = { created ->
                                password = ""
                                created.activationToken?.let { showActivation(it) } ?: back()
                            }) { create(request) }
                        } else {
                            val changes = UpdateUserRequestDto(login, display,
                                role.takeUnless { self || it == user.manualRole },
                                status.takeUnless { self || it == user.status })
                            submit(success = { back() }) { update(user.id, changes) }
                        }
                    }
                    if (admin && user?.manualRole != "ADMIN" || status == "DISABLED" && status != user?.status)
                        ask(confirm, save) else save()
                }) { Text(saveLabel) }
            }
        }
        if (user != null) {
            item {
                Card {
                    DestinationRow(Icons.AutoMirrored.Outlined.PlaylistPlay, stringResource(R.string.m_access), null) {
                        open(Page(Panel.PLAYLISTS, user))
                    }
                    ActivityLinks(user)
                }
            }
            if (!self) item {
                val reset = stringResource(R.string.m_reset_warning, user.username)
                val delete = stringResource(R.string.m_delete_warning, user.username)
                ResourcePanel(fetch = { passwordEnabled() }) { enabled ->
                    if (enabled) OtvTextButton(danger = true, onClick = {
                        ask(reset) { submit(success = { showActivation(it.setupToken) }) { reset(user.id) } }
                    }) { Text(stringResource(R.string.m_reset)) }
                }
                OtvTextButton(danger = true, onClick = {
                    ask(delete) { submit(success = { back() }) { removeUser(user.id) } }
                }) { Text(stringResource(R.string.m_delete)) }
            }
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, toggle: () -> Unit) {
    OtvTonalButton(onClick = toggle, modifier = Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f))
        Checkbox(checked, onCheckedChange = null)
    }
}

@Composable
internal fun PanelActions.PlaylistAccess() {
    val user = page.user
    ResourcePanel(fetch = {
        coroutineScope {
            val available = async { playlists() }
            val assigned = user?.let { target -> users().first { it.id == target.id }.playlistIds }
                ?: template().playlistIds
            available.await() to assigned.toSet()
        }
    }) { (playlists, assigned) ->
        var selected by remember(assigned) { mutableStateOf(assigned) }
        PanelList {
            item {
                OtvButton(onClick = {
                    val ids = selected.toList()
                    submit(success = { back() }) { assign(user?.id, ids) }
                }, enabled = selected != assigned && !saving) {
                    Text(stringResource(R.string.common_save) + " · ${selected.size}")
                }
            }
            if (playlists.isEmpty()) item { EmptyPanel() }
            items(playlists, key = { it.id }) { item ->
                ToggleRow(item.name, item.id in selected) {
                    selected = if (item.id in selected) selected - item.id else selected + item.id
                }
            }
        }
    }
}

@Composable
internal fun PanelActions.LinkIdentity(identity: PendingOidcDto) {
    ResourcePanel(fetch = { users() }) { users ->
        val source = listOfNotNull(identity.username, identity.issuer, identity.subject).joinToString(" · ")
        val warning = stringResource(if (identity.adminMapped) R.string.m_admin_mapping else R.string.m_link)
        fun link(user: AdminUserDto?) {
            ask("$warning\n$source\n${user?.username.orEmpty()}") {
                submit(success = { back() }) { approve(identity, user?.id) }
            }
        }
        PanelList {
            item { Text(source) }
            if (identity.adminMapped) item { Text(warning, color = MaterialTheme.colorScheme.error) }
            item { OtvButton(onClick = { link(null) }) { Text(stringResource(R.string.m_create)) } }
            items(users, key = { it.id }) { user ->
                Card { DestinationRow(Icons.Outlined.Person, user.username, user.displayName) { link(user) } }
            }
        }
    }
}

@Composable
internal fun PanelActions.ServerSettings() {
    ResourcePanel(fetch = { settings() }) { current ->
        var agent by remember { mutableStateOf(current.userAgent) }
        var limit by remember { mutableIntStateOf(current.downloadLimit) }
        PanelList {
            item {
                Text(stringResource(R.string.m_limit))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (n in 1..3) {
                        FilterChip(selected = n == limit, onClick = { limit = n }, label = { Text(n.toString()) })
                    }
                }
            }
            item {
                OutlinedTextField(agent, { agent = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.settings_user_agent)) },
                    supportingText = { Text(stringResource(R.string.settings_user_agent_hint)) })
            }
            item {
                OtvButton(onClick = {
                    val next = current.copy(userAgent = agent.trim(), downloadLimit = limit)
                    submit(success = { back() }) { saveSettings(next) }
                }, enabled = !saving) { Text(stringResource(R.string.common_save)) }
            }
        }
    }
}
