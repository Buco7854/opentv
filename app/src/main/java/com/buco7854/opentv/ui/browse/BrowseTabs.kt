package com.buco7854.opentv.ui.browse

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.buco7854.opentv.R
import com.buco7854.opentv.core.model.ChannelKind
import com.buco7854.opentv.ui.components.SectionTabs
import java.text.NumberFormat

/** Shared web/Android tabs: content-sized labels, real gaps, a plain underline and honest counts. */
@Composable
internal fun BrowseTabs(kind: Int, counts: Map<Int, Int>, horizontalPadding: Dp? = null, onSelect: (Int) -> Unit) {
    val horizontal = horizontalPadding ?: if (LocalConfiguration.current.screenWidthDp < 640) 16.dp else 24.dp
    SectionTabs(listOf(ChannelKind.LIVE, ChannelKind.MOVIE, ChannelKind.SERIES), kind, horizontal, onSelect) { value, color ->
        Text(stringResource(when (value) {
            ChannelKind.MOVIE -> R.string.common_movies
            ChannelKind.SERIES -> R.string.common_series
            else -> R.string.common_live
        }), style = MaterialTheme.typography.labelLarge,
            color = color)
        Text(counts[value]?.let { NumberFormat.getIntegerInstance().format(it) } ?: "—",
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
