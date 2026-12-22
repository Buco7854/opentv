package com.buco7854.opentv.ui.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.buco7854.opentv.R
import com.buco7854.opentv.core.model.Playlist
import com.buco7854.opentv.maintenance.LocalRefreshSettings
import com.buco7854.opentv.maintenance.REFRESH_INTERVAL_CHOICES
import com.buco7854.opentv.ui.components.OtvTextButton
import com.buco7854.opentv.ui.components.RequestInitialFocusOnTv
import com.buco7854.opentv.ui.components.focusHighlight
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/**
 * Background refresh choices for one local playlist. Every control is a focusable chip,
 * button or toggle row, so a TV remote reaches all of it.
 */
@Composable
internal fun RefreshScheduleDialog(
    playlist: Playlist,
    initial: LocalRefreshSettings,
    onDismiss: () -> Unit,
    onSave: (LocalRefreshSettings) -> Unit,
) {
    var settings by remember(playlist.id) { mutableStateOf(initial) }
    val firstFocus = remember { FocusRequester() }
    RequestInitialFocusOnTv(firstFocus, playlist.id)
    val schedule = settings.schedule

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.refresh_schedule_title, playlist.name)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (playlist.url != null || playlist.xtreamBase != null) {
                    IntervalChoice(
                        label = stringResource(R.string.refresh_schedule_catalog),
                        selected = schedule.intervalHours,
                        firstFocus = firstFocus,
                        onSelect = { settings = settings.copy(schedule = schedule.copy(intervalHours = it)) },
                    )
                }
                if (playlist.epgUrl != null) {
                    IntervalChoice(
                        label = stringResource(R.string.refresh_schedule_guide),
                        selected = schedule.guideIntervalHours,
                        firstFocus = firstFocus.takeIf { playlist.url == null && playlist.xtreamBase == null },
                        onSelect = {
                            settings = settings.copy(schedule = schedule.copy(guideIntervalHours = it))
                        },
                    )
                }
                Text(stringResource(R.string.refresh_schedule_hour), style = MaterialTheme.typography.labelLarge)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OtvTextButton(
                        onClick = { settings = settings.copy(schedule = schedule.copy(preferredHour = (schedule.preferredHour + 23) % 24)) },
                    ) { Text(stringResource(R.string.refresh_schedule_earlier)) }
                    Text(
                        String.format(Locale.ROOT, "%02d:00", schedule.preferredHour),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                    OtvTextButton(
                        onClick = { settings = settings.copy(schedule = schedule.copy(preferredHour = (schedule.preferredHour + 1) % 24)) },
                    ) { Text(stringResource(R.string.refresh_schedule_later)) }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusHighlight()
                        .toggleable(
                            value = settings.wifiOnly,
                            role = Role.Switch,
                            onValueChange = { settings = settings.copy(wifiOnly = it) },
                        )
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.refresh_schedule_wifi_only))
                        Text(
                            stringResource(R.string.refresh_schedule_wifi_only_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    // The row owns the toggle, so the switch itself is not a second focus stop.
                    Switch(checked = settings.wifiOnly, onCheckedChange = null)
                }
                Text(
                    stringResource(R.string.refresh_schedule_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            OtvTextButton(onClick = { onSave(settings) }) { Text(stringResource(R.string.common_save)) }
        },
        dismissButton = {
            OtvTextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}

@Composable
private fun IntervalChoice(
    label: String,
    selected: Int,
    firstFocus: FocusRequester?,
    onSelect: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            REFRESH_INTERVAL_CHOICES.forEachIndexed { index, hours ->
                FilterChip(
                    selected = hours == selected,
                    onClick = { onSelect(hours) },
                    label = { Text(intervalLabel(hours)) },
                    modifier = Modifier
                        .focusHighlight()
                        .then(if (index == 0 && firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier),
                )
            }
        }
    }
}

@Composable
private fun intervalLabel(hours: Int): String =
    if (hours == 0) stringResource(R.string.refresh_schedule_off)
    else stringResource(R.string.refresh_schedule_every_hours, hours)

/** The quiet line under a local playlist: running, failed, or when it last updated. */
@Composable
internal fun maintenanceStatusText(playlist: Playlist, running: Boolean, failed: Boolean): String? = when {
    running -> stringResource(R.string.refresh_status_running)
    failed -> stringResource(R.string.refresh_status_failed)
    playlist.lastRefreshedMs > 0 -> stringResource(
        R.string.shell_updated,
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(playlist.lastRefreshedMs)),
    )
    else -> null
}
