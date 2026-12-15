package com.buco7854.opentv.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.buco7854.opentv.OpenTvApp
import com.buco7854.opentv.source.DetailProgressState
import com.buco7854.opentv.source.DetailProgressTracker
import com.buco7854.opentv.source.SourceId
import com.buco7854.opentv.R

/** Thin "continue watching" bar; [fraction] is 0..1. */
@Composable
fun WatchProgressBar(fraction: Float, modifier: Modifier = Modifier, height: Dp = 4.dp) {
    val f = fraction.coerceIn(0f, 1f)
    OtvProgressBar(progress = { f }, modifier = modifier.height(height))
}

internal fun isWatched(fraction: Float?): Boolean = fraction != null && fraction >= 0.9f

/** Catalog lists collapse the last 10% into the same badge as a manually watched title. */
@Composable
fun ListWatchProgress(fraction: Float?, modifier: Modifier = Modifier, barHeight: Dp = 4.dp) {
    when {
        fraction == null -> Unit
        isWatched(fraction) -> WatchedBadge(modifier)
        else -> WatchProgressBar(fraction, modifier.fillMaxWidth(), barHeight)
    }
}

@Composable
fun WatchedBadge(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(colors.inverseSurface)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Check, contentDescription = null, tint = colors.inverseOnSurface, modifier = Modifier.size(14.dp))
        Text(stringResource(R.string.details_watched_status), color = colors.inverseOnSurface, style = MaterialTheme.typography.labelMedium)
    }
}


/** Refresh progress independently of retained catalog pages and their scroll position. */
@Composable
internal fun catalogWatchProgress(source: SourceId): DetailProgressState {
    val graph = OpenTvApp.graph
    val scope = rememberCoroutineScope()
    val tracker = remember(graph, source, scope) {
        DetailProgressTracker(source, graph.catalogFor(source), scope, graph.catalogProgressUpdates)
    }
    LifecycleResumeEffect(tracker) {
        tracker.refresh()
        onPauseOrDispose {}
    }
    return tracker.state.collectAsStateWithLifecycle().value
}
