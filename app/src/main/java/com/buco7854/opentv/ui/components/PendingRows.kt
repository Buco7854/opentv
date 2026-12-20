package com.buco7854.opentv.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.buco7854.opentv.R

/** Reserve the list footprint without adding dummy buttons to TV focus or TalkBack. */
@Composable
internal fun PendingRows(count: Int, modifier: Modifier = Modifier, compact: Boolean = false) {
    val label = stringResource(R.string.common_loading)
    val colors = MaterialTheme.colorScheme
    Column(
        modifier.fillMaxWidth().semantics {
            contentDescription = label
            progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
        },
        verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 12.dp),
    ) {
        repeat(count) { index ->
            val titleWidth = when (index % 3) {
                0 -> .58f
                1 -> .42f
                else -> .67f
            }
            Column(
                Modifier.fillMaxWidth()
                    .background(colors.surfaceContainer, MaterialTheme.shapes.medium)
                    .padding(horizontal = if (compact) 12.dp else 16.dp, vertical = if (compact) 17.dp else 22.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                val line = Modifier.background(colors.onSurface.copy(alpha = .08f), CircleShape)
                Spacer(Modifier.fillMaxWidth(titleWidth).height(12.dp)
                    .background(colors.onSurface.copy(alpha = .15f), CircleShape))
                Spacer(Modifier.fillMaxWidth(.32f).height(9.dp).then(line))
                if (!compact) {
                    Spacer(Modifier.height(6.dp))
                    Spacer(Modifier.width(72.dp).height(12.dp).then(line))
                }
            }
        }
    }
}
