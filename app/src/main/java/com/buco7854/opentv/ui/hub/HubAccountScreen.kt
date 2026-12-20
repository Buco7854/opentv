package com.buco7854.opentv.ui.hub

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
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
import com.buco7854.opentv.core.log.rethrowCancellation
import com.buco7854.opentv.core.model.HubSource
import com.buco7854.opentv.hub.HubApi
import com.buco7854.opentv.hub.HubClient
import com.buco7854.opentv.hub.HubCredentials
import com.buco7854.opentv.hub.HubEndpoints
import com.buco7854.opentv.source.catalogRead
import com.buco7854.opentv.ui.components.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext

internal val HubSource.accountLabel: String get() = listOfNotNull(name, username).joinToString(" · ")

internal enum class AccountPage(val title: Int) {
    OVERVIEW(R.string.hub_open_account), DEVICES(R.string.m_devices), HISTORY(R.string.m_history),
}

internal typealias AccountRequest<T> = suspend HubApi.(HubCredentials) -> T

/** Capture the local identity once. Delayed actions must never use replacement credentials. */
internal class AccountSession(private val client: HubClient) {
    private val generation = client.credentialGenerationSnapshot()
    val source = client.source

    suspend fun <T : Any> request(block: AccountRequest<T>): T = withContext(Dispatchers.IO) {
        catalogRead {
            var result: T? = null
            val current = client.callIfCredentialGeneration(generation) { result = block(it) }
            check(current)
            checkNotNull(result)
        }
    }
}

@Composable
internal fun HubAccountScreen(hubId: Long, onBack: () -> Unit) {
    var attempt by remember(hubId) { mutableIntStateOf(0) }
    var session by remember(hubId) { mutableStateOf<AccountSession?>(null) }
    var failed by remember(hubId) { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(hubId, attempt, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            failed = false
            try {
                session = withContext(Dispatchers.IO) {
                    catalogRead {
                        val client = checkNotNull(OpenTvApp.graph.hubs.clientFor(hubId))
                        AccountSession(client).also { checkNotNull(it.source.userId) }
                    }
                }
                awaitCancellation()
            } catch (e: Exception) {
                e.rethrowCancellation()
                failed = true
            } finally {
                session = null
            }
        }
    }

    val current = session
    var page by remember(current) { mutableStateOf(AccountPage.OVERVIEW) }
    fun back() {
        if (page == AccountPage.OVERVIEW) onBack() else page = AccountPage.OVERVIEW
    }
    BackHandler { back() }
    val focus = remember { FocusRequester() }
    RequestInitialFocusOnTv(focus, page)
    val openBrowser = rememberHubPageOpener()
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        ScreenHeader(
            title = stringResource(page.title),
            onBack = ::back,
            supportingText = current?.source?.let { listOf(it.accountLabel) }.orEmpty(),
            backModifier = Modifier.focusRequester(focus),
        )
        Box(Modifier.widthIn(max = 800.dp).fillMaxSize().padding(horizontal = 16.dp)) {
            when {
                failed -> AccountLoadError { attempt++ }
                current == null -> PendingRows(3, Modifier.padding(top = 14.dp), compact = true)
                page == AccountPage.OVERVIEW -> AccountNavigation(
                    onSecurity = { openBrowser(current.source, HubEndpoints.webSecurity(current.source.baseUrl)) },
                    onOpen = { page = it },
                )
                else -> key(current, page) { AccountActivity(current, page) }
            }
        }
    }
}

@Composable
internal fun AccountNavigation(onSecurity: () -> Unit, onOpen: (AccountPage) -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 14.dp)) {
        Card {
            DestinationRow(Icons.Outlined.Lock, stringResource(R.string.m_security_title),
                stringResource(R.string.m_security), external = true, onClick = onSecurity)
            HorizontalDivider()
            DestinationRow(Icons.Outlined.Devices, stringResource(R.string.m_devices), null) {
                onOpen(AccountPage.DEVICES)
            }
            HorizontalDivider()
            DestinationRow(Icons.Outlined.History, stringResource(R.string.m_history), null) {
                onOpen(AccountPage.HISTORY)
            }
        }
    }
}

@Composable
internal fun AccountLoadError(retry: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 14.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.m_load_failed))
            OtvTextButton(onClick = retry) { Text(stringResource(R.string.common_retry)) }
        }
    }
}
