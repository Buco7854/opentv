package com.buco7854.opentv.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.buco7854.opentv.R
import com.buco7854.opentv.data.prefs.PlayerSettings
import com.buco7854.opentv.ui.components.focusHighlight
import com.buco7854.opentv.ui.theme.NavigationAccent

@Composable
internal fun ThemePicker(selected: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier.widthIn(max = 780.dp).fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listOf(
            PlayerSettings.THEME_DARK to R.string.settings_theme_dark,
            PlayerSettings.THEME_LIGHT to R.string.settings_theme_light,
            PlayerSettings.THEME_SYSTEM to R.string.settings_auto,
        ).forEach { (value, label) ->
            val shape = RoundedCornerShape(10.dp)
            val chosen = value == selected
            Column(
                Modifier.weight(1f).focusHighlight(shape).clip(shape)
                    .selectable(chosen, role = Role.RadioButton, onClick = { onSelect(value) })
                    .padding(4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val dark = Color(0xFF222429)
                val light = Color.White
                val panel = if (value == PlayerSettings.THEME_DARK) Color.White.copy(alpha = .14f)
                    else Color.Black.copy(alpha = .14f)
                val background = when (value) {
                    PlayerSettings.THEME_LIGHT -> Brush.linearGradient(listOf(light, light))
                    PlayerSettings.THEME_DARK -> Brush.linearGradient(listOf(dark, dark))
                    else -> Brush.linearGradient(0f to light, .5f to light, .5f to dark, 1f to dark)
                }
                Canvas(
                    Modifier.fillMaxWidth().aspectRatio(1.65f).clip(shape).background(background)
                        .border(if (chosen) 2.dp else 1.dp, if (chosen) NavigationAccent else MaterialTheme.colorScheme.outline, shape)
                ) {
                    val (w, h) = size
                    val radius = CornerRadius(w * .04f)
                    drawRect(panel, size = Size(w * .25f, h))
                    drawRoundRect(
                        Brush.linearGradient(listOf(Color(0xFFCC5D49), Color(0xFFF9AF7A))),
                        Offset(w * .32f, h * .11f), Size(w * .62f, h * .49f), radius,
                    )
                    drawRoundRect(panel, Offset(w * .32f, h * .68f), Size(w * .62f, h * .22f), radius)
                }
                Text(stringResource(label), style = MaterialTheme.typography.labelMedium,
                    color = if (chosen) NavigationAccent else MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}
