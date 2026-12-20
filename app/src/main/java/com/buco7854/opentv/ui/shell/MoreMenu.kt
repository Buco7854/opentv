package com.buco7854.opentv.ui.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.buco7854.opentv.OpenTvApp
import com.buco7854.opentv.R
import com.buco7854.opentv.core.model.HubSource
import com.buco7854.opentv.ui.components.DestinationRow
import com.buco7854.opentv.ui.components.OtvTextButton
import com.buco7854.opentv.ui.components.RequestInitialFocusOnTv
import com.buco7854.opentv.ui.hub.ServerAccountLinks
import com.buco7854.opentv.ui.hub.accountLabel
import com.buco7854.opentv.ui.hub.rememberHubPageOpener

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MoreMenu(
    onOpenAccount: (Long) -> Unit,
    activeHubId: Long?,
    onDismiss: () -> Unit,
    onSettings: () -> Unit,
    onDownloads: () -> Unit,
    onLog: () -> Unit,
) {
    val hubs by OpenTvApp.graph.hubAccounts.sources.collectAsStateWithLifecycle(initialValue = emptyList())
    val openBrowser = rememberHubPageOpener()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = 460.dp,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        MoreMenuContent(
            onSettings = { onDismiss(); onSettings() },
            onDownloads = { onDismiss(); onDownloads() },
            onLog = { onDismiss(); onLog() },
            hubs = hubs,
            activeHubId = activeHubId,
            onOpenAccount = { onDismiss(); onOpenAccount(it) },
            openBrowser = openBrowser,
        )
    }
}

@Composable
internal fun MoreMenuContent(
    onSettings: () -> Unit,
    onDownloads: () -> Unit,
    onLog: () -> Unit,
    hubs: List<HubSource>,
    activeHubId: Long?,
    onOpenAccount: (Long) -> Unit,
    openBrowser: (HubSource, String) -> Unit,
) {
    val initialFocus = remember { FocusRequester() }
    RequestInitialFocusOnTv(initialFocus)
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        DestinationRow(Icons.Outlined.Settings, stringResource(R.string.common_settings), null,
            modifier = Modifier.focusRequester(initialFocus), onClick = onSettings)
        DestinationRow(Icons.Outlined.Download, stringResource(R.string.common_downloads), null, onClick = onDownloads)
        val signedIn = hubs.filter { it.userId != null }
        if (signedIn.isNotEmpty()) AccountMenu(signedIn, activeHubId, onOpenAccount, openBrowser)
        DestinationRow(Icons.Outlined.BugReport, stringResource(R.string.common_error_log), null, onClick = onLog)
    }
}

/** Switching the account here never changes the playlist being browsed. */
@Composable
private fun AccountMenu(
    hubs: List<HubSource>,
    activeHubId: Long?,
    onOpenAccount: (Long) -> Unit,
    openBrowser: (HubSource, String) -> Unit,
) {
    var selected by remember(activeHubId) { mutableStateOf(activeHubId) }
    val hub = hubs.find { it.id == selected } ?: hubs.first()
    val label = hub.accountLabel
    if (hubs.size == 1) {
        Text(label, Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    } else {
        var expanded by remember { mutableStateOf(false) }
        Box {
            OtvTextButton(onClick = { expanded = true }) {
                Text(label, modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Outlined.ExpandMore, contentDescription = null)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                hubs.forEach { source ->
                    DropdownMenuItem(
                        text = { Text(source.accountLabel) },
                        onClick = { selected = source.id; expanded = false },
                    )
                }
            }
        }
    }
    ServerAccountLinks(hub, onOpenAccount, openBrowser, compact = true)
}
