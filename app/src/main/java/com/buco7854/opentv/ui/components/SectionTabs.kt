package com.buco7854.opentv.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import com.buco7854.opentv.ui.shell.libraryControl
import com.buco7854.opentv.ui.shell.libraryControlStyle
import com.buco7854.opentv.ui.theme.NavigationAccent
import androidx.compose.ui.graphics.Color

/** Horizontal, D-pad navigable tabs with independent focus and selection. */
@Composable
internal fun <T> SectionTabs(
    sections: List<T>,
    selected: T,
    horizontal: Dp,
    onSelect: (T) -> Unit,
    label: @Composable (T, Color) -> Unit,
) {
    Column(Modifier.padding(horizontal = horizontal)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            sections.forEach { value ->
                val active = selected == value
                val interaction = remember { MutableInteractionSource() }
                val style = libraryControlStyle(false, true, interaction)
                Column(Modifier.width(IntrinsicSize.Max)) {
                    Row(
                        Modifier.heightIn(min = 48.dp).libraryControl(style, interaction, active = active, role = Role.Tab, onClick = { onSelect(value) })
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        label(value, if (active) MaterialTheme.colorScheme.onSurface else style.foreground)
                    }
                    Box(Modifier.fillMaxWidth().height(2.dp).background(if (active) NavigationAccent else Color.Transparent))
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}
