package com.buco7854.opentv.ui.hub

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.buco7854.opentv.OpenTvApp
import com.buco7854.opentv.R
import com.buco7854.opentv.contract.AdminUserDto
import com.buco7854.opentv.contract.CurrentUserDto
import com.buco7854.opentv.contract.PendingOidcDto
import com.buco7854.opentv.core.log.rethrowCancellation
import com.buco7854.opentv.hub.*
import com.buco7854.opentv.source.catalogRead
import com.buco7854.opentv.ui.components.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class HubArea { ACCOUNT, ADMIN, PLAYBACK }

internal enum class Panel(val title: Int) {
    ACCOUNT(R.string.hub_open_account), ADMIN(R.string.hub_open_admin), PLAYBACK(R.string.hub_open_sessions),
    USERS(R.string.m_users), EDIT(R.string.m_profile), CREATE(R.string.m_create),
    PLAYLISTS(R.string.m_access), TEMPLATE(R.string.m_template), DEVICES(R.string.m_devices),
    HISTORY(R.string.m_history), SSO(R.string.m_sso), LINK(R.string.m_link),
    DOWNLOADS(R.string.m_downloads), SETTINGS(R.string.m_settings),
}

internal data class Page(
    val panel: Panel,
    val user: AdminUserDto? = null,
    val identity: PendingOidcDto? = null,
)

/** Bind the whole workspace to the account that opened it, including delayed actions. */
internal class ManagementSession(
    val client: HubClient,
    private val generation: HubCredentialGeneration,
    val me: CurrentUserDto,
) {
    suspend fun <T : Any> request(block: suspend HubManagement.() -> T): T = withContext(Dispatchers.IO) {
        catalogRead {
            var result: T? = null
            val current = client.callIfCredentialGeneration(generation) { credentials ->
                result = HubManagement(this, credentials).block()
            }
            check(current)
            checkNotNull(result)
        }
    }
}

internal class PanelActions(
    val session: ManagementSession,
    val page: Page,
    private val scope: CoroutineScope,
    val open: (Page) -> Unit,
    val back: () -> Unit,
) {
    var revision by mutableIntStateOf(0)
    var saving by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var confirm by mutableStateOf<Pair<String, () -> Unit>?>(null)
    var activation by mutableStateOf<String?>(null)

    fun <T : Any> submit(
        success: (T) -> Unit = { revision++ },
        request: suspend HubManagement.() -> T,
    ) {
        if (saving) return
        saving = true
        failed = false
        scope.launch {
            try {
                success(session.request(request))
            } catch (e: Exception) {
                e.rethrowCancellation()
                failed = true
            } finally {
                saving = false
            }
        }
    }

    fun ask(message: String, action: () -> Unit) {
        if (!saving) confirm = message to action
    }
}

@Composable
internal fun HubManagementScreen(hubId: Long, area: HubArea, onBack: () -> Unit) {
    val root = when (area) {
        HubArea.ACCOUNT -> Panel.ACCOUNT
        HubArea.ADMIN -> Panel.ADMIN
        HubArea.PLAYBACK -> Panel.PLAYBACK
    }
    var attempt by remember { mutableIntStateOf(0) }
    var session by remember { mutableStateOf<ManagementSession?>(null) }
    var failed by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(hubId, attempt, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            failed = false
            try {
                session = withContext(Dispatchers.IO) {
                    catalogRead {
                        val client = checkNotNull(OpenTvApp.graph.hubs.clientFor(hubId))
                        val generation = client.credentialGenerationSnapshot()
                        val me = client.call { me(it) }
                        check(client.isCurrentCredentialGeneration(generation.value))
                        check(area == HubArea.ACCOUNT || me.role == "ADMIN")
                        ManagementSession(client, generation, me)
                    }
                }
                kotlinx.coroutines.awaitCancellation()
            } catch (e: Exception) {
                e.rethrowCancellation()
                failed = true
            } finally {
                session = null
            }
        }
    }
    val current = session
    if (current == null) {
        Column {
            ScreenHeader(stringResource(root.title), onBack)
            if (failed) PanelError { attempt++ } else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        return
    }

    val stack = remember(current) { mutableStateListOf(Page(root)) }
    val page = stack.last()
    fun back() {
        if (stack.size == 1) onBack() else stack.removeAt(stack.lastIndex)
    }
    BackHandler { back() }
    key(page) {
        val scope = rememberCoroutineScope()
        val actions = remember { PanelActions(current, page, scope, { stack.add(it) }, ::back) }
        val focus = remember { FocusRequester() }
        RequestInitialFocusOnTv(focus)
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            ScreenHeader(
                title = stringResource(page.panel.title),
                onBack = ::back,
                supportingText = listOf("${current.client.source.name} · ${page.user?.username ?: current.me.username}"),
                backModifier = Modifier.focusRequester(focus),
                actions = {
                    if (page.panel == Panel.PLAYBACK || page.panel == Panel.USERS ||
                        page.panel == Panel.SSO || page.panel == Panel.DOWNLOADS) {
                        HeaderIconButton(Icons.Outlined.Refresh, stringResource(R.string.common_refresh), { actions.revision++ })
                    }
                },
            )
            if (actions.saving) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (actions.failed) Text(stringResource(R.string.m_save_failed), Modifier.padding(12.dp),
                color = MaterialTheme.colorScheme.error)
            Box(Modifier.widthIn(max = 800.dp).fillMaxSize()) { ManagementPanel(actions) }
        }
        actions.confirm?.let { (message, action) ->
            val cancel = remember { FocusRequester() }
            RequestInitialFocusOnTv(cancel)
            AlertDialog(
                onDismissRequest = { actions.confirm = null },
                text = { Text(message) },
                confirmButton = {
                    OtvButton(onClick = { actions.confirm = null; action() }) { Text(stringResource(R.string.m_confirm)) }
                },
                dismissButton = {
                    OtvTextButton(onClick = { actions.confirm = null }, modifier = Modifier.focusRequester(cancel)) {
                        Text(stringResource(R.string.common_cancel))
                    }
                },
            )
        }
        actions.activation?.let { url ->
            UrlQrDialog(url, stringResource(R.string.m_activation), stringResource(R.string.m_activation_hint)) {
                actions.activation = null
                back()
            }
        }
    }
}

@Composable
internal fun PanelList(content: LazyListScope.() -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
private fun PanelError(retry: () -> Unit) {
    Column(Modifier.padding(20.dp)) {
        Text(stringResource(R.string.m_load_failed))
        OtvTextButton(onClick = retry) { Text(stringResource(R.string.common_retry)) }
    }
}

@Composable
internal fun <T : Any> PanelActions.ResourcePanel(
    poll: Boolean = false,
    fetch: suspend HubManagement.() -> T,
    content: @Composable (T) -> Unit,
) {
    var data by remember { mutableStateOf<T?>(null) }
    var error by remember { mutableStateOf(false) }
    LaunchedEffect(revision) {
        error = false
        do {
            try {
                data = session.request(fetch)
            } catch (e: Exception) {
                e.rethrowCancellation()
                error = true
                return@LaunchedEffect
            }
            if (poll) delay(5_000)
        } while (poll)
    }
    Column {
        if (error) PanelError { revision++ }
        val value = data
        if (value != null) content(value)
        else if (!error) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}
