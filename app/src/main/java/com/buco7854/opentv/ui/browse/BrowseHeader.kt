package com.buco7854.opentv.ui.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import com.buco7854.opentv.R
import com.buco7854.opentv.ui.components.HeaderIconButton
import com.buco7854.opentv.ui.components.ScreenHeader
import com.buco7854.opentv.ui.components.isTelevision

/** One stable lazy item: typing, loading and empty results never replace the filter's host. */
@Composable
internal fun BrowseChrome(
    title: String,
    kind: Int,
    counts: Map<Int, Int>,
    summary: String?,
    gridView: Boolean,
    filter: String,
    showFilter: Boolean,
    onBack: (() -> Unit)?,
    onKind: (Int) -> Unit,
    onToggleGridView: (() -> Unit)?,
    onFilter: (String) -> Unit,
    categories: Boolean,
) {
    // The lazy container owns its outer inset, shared by header and result items.
    Column {
        BrowseHeading(title, onBack, horizontalPadding = 0.dp)
        BrowseTabs(kind, counts, horizontalPadding = 0.dp, onSelect = onKind)
        val field: (@Composable () -> Unit)? = if (showFilter) ({
            FilterField(filter, onFilter,
                stringResource(if (categories) R.string.browse_filter_categories else R.string.browse_filter_category), horizontalPadding = 0.dp)
        }) else null
        BrowseToolbar(summary, gridView, onToggleGridView, horizontalPadding = 0.dp, filter = field)
    }
}

@Composable
internal fun BrowseHeading(title: String, onBack: (() -> Unit)?, horizontalPadding: Dp? = null) {
    BoxWithConstraints {
        val narrow = maxWidth < 640.dp
        ScreenHeader(title, onBack, horizontalPadding = horizontalPadding, titleStyle = MaterialTheme.typography.titleLarge.copy(
            fontSize = if (narrow) 20.sp else 22.sp, lineHeight = if (narrow) 28.sp else 30.sp,
        ))
    }
}

/** The catalog summary and its display control stay below the category identity and tabs. */
@Composable
internal fun BrowseToolbar(
    summary: String?,
    gridView: Boolean,
    onToggleGridView: (() -> Unit)?,
    horizontalPadding: Dp? = null,
    filter: (@Composable () -> Unit)? = null,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Keep the text field in one composition slot as a filter changes the result count.
        val inline = filter != null && isTelevision() && maxWidth >= 560.dp
        val inset = horizontalPadding ?: if (maxWidth < 640.dp) 16.dp else 24.dp
        Column {
            if (summary != null || onToggleGridView != null || inline) Row(
                Modifier.fillMaxWidth().padding(horizontal = inset, vertical = if (inline) 0.dp else 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (summary != null) Text(summary, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!inline && summary == null) Spacer(Modifier.weight(1f))
                if (inline) Column(Modifier.weight(2f)) { filter?.invoke() }
                if (onToggleGridView != null) HeaderIconButton(
                    if (gridView) Icons.AutoMirrored.Outlined.ViewList else Icons.Outlined.GridView,
                    stringResource(if (gridView) R.string.common_list_view else R.string.common_grid_view), onToggleGridView,
                )
            }
            if (!inline) filter?.invoke()
        }
    }
}
