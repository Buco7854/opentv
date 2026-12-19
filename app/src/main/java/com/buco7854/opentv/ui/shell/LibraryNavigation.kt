package com.buco7854.opentv.ui.shell

import android.content.res.Configuration
import com.buco7854.opentv.ui.components.isTelevisionUiMode

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.VideoLibrary
import com.buco7854.opentv.core.model.ChannelKind
import com.buco7854.opentv.ui.theme.NavigationAccent
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.buco7854.opentv.R
import com.buco7854.opentv.ui.theme.LocalOtvDark
import com.buco7854.opentv.ui.theme.ViewingAccent

internal val LibraryControlShape = RoundedCornerShape(14.dp)

/** The same antenna-and-screen outline used by the web masthead. */
private val OpenTvMark = ImageVector.Builder("OpenTV", 24.dp, 24.dp, 24f, 24f).apply {
    path(fill = null, stroke = SolidColor(Color.Black), strokeLineWidth = 1.6f,
        strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
        moveTo(17f, 2f); lineTo(12f, 7f); lineTo(7f, 2f)
        moveTo(4f, 7f); horizontalLineTo(20f)
        curveTo(21.1f, 7f, 22f, 7.9f, 22f, 9f)
        verticalLineTo(20f); curveTo(22f, 21.1f, 21.1f, 22f, 20f, 22f)
        horizontalLineTo(4f); curveTo(2.9f, 22f, 2f, 21.1f, 2f, 20f)
        verticalLineTo(9f); curveTo(2f, 7.9f, 2.9f, 7f, 4f, 7f)
        close()
    }
}.build()

/** Shared with the web dock: subdued press tone, a contained focus ring, no growing targets. */
internal data class LibraryControlStyle(
    val background: Color,
    val foreground: Color,
    val focus: Color,
    val onFocusChanged: (Boolean) -> Unit,
)

@Composable
internal fun libraryControlStyle(
    active: Boolean,
    enabled: Boolean,
    interaction: MutableInteractionSource,
    base: Color = Color.Transparent,
    highlightBackground: Boolean = true,
): LibraryControlStyle {
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    var focused by remember { mutableStateOf(false) }
    val press = (if (LocalOtvDark.current) Color.White.copy(alpha = .08f) else Color.Black.copy(alpha = .06f))
        .compositeOver(MaterialTheme.colorScheme.background)
    return LibraryControlStyle(
        background = if (enabled && (pressed || (highlightBackground && (active || hovered)))) press else base,
        foreground = when {
            !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .4f)
            active -> NavigationAccent
            hovered || focused -> MaterialTheme.colorScheme.onSurface
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        focus = if (enabled && focused) ViewingAccent else Color.Transparent,
        onFocusChanged = { focused = it },
    )
}

internal fun Modifier.libraryControl(
    style: LibraryControlStyle,
    interaction: MutableInteractionSource,
    enabled: Boolean = true,
    active: Boolean = false,
    role: Role = Role.Button,
    shape: RoundedCornerShape = LibraryControlShape,
    onClick: () -> Unit,
): Modifier = clip(shape)
    .background(style.background)
    .border(2.dp, style.focus, shape)
    .onFocusChanged { style.onFocusChanged(it.isFocused) }
    .then(
        if (role == Role.Tab) Modifier.selectable(active, interaction, indication = null, enabled = enabled, role = role, onClick = onClick)
        else Modifier.clickable(interaction, indication = null, enabled = enabled, role = role, onClick = onClick),
    )
    .semantics(mergeDescendants = true) {}

enum class DockSection(val labelRes: Int) {
    HOME(R.string.common_home), BROWSE(R.string.common_browse), FAVORITES(R.string.common_favorites),
    SEARCH(R.string.common_search), MORE(R.string.common_more);

    val role get() = if (this == MORE) Role.Button else Role.Tab

    val icon get() = when (this) {
        HOME -> Icons.Outlined.Home
        BROWSE -> Icons.Outlined.GridView
        FAVORITES -> Icons.Outlined.FavoriteBorder
        SEARCH -> Icons.Outlined.Search
        MORE -> Icons.Outlined.MoreVert
    }
}

private fun DockSection.enabled(hasPlaylist: Boolean) =
    hasPlaylist || (this != DockSection.BROWSE && this != DockSection.SEARCH)

@Composable
fun OpenTvDock(
    hasActivePlaylist: Boolean,
    activeSection: DockSection?,
    onOpenPanel: () -> Unit,
    onSection: (DockSection) -> Unit,
) {
    val capsule = RoundedCornerShape(36.dp)
    Row(
        modifier = Modifier.fillMaxWidth().navigationBarsPadding()
            .padding(horizontal = if (LocalConfiguration.current.screenWidthDp < 360) 2.dp else 12.dp, vertical = 8.dp)
            .background(MaterialTheme.colorScheme.surfaceContainer, capsule)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, capsule)
            .padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DockSection.entries.forEach { section ->
            DockButton(
                section = section,
                active = activeSection == section,
                enabled = section.enabled(hasActivePlaylist),
                onClick = { if (section == DockSection.MORE) onOpenPanel() else onSection(section) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun DockButton(
    section: DockSection,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    val style = libraryControlStyle(active, enabled, interaction, highlightBackground = false)
    val control = modifier.heightIn(min = 52.dp)
        .libraryControl(style, interaction, enabled, active, section.role, onClick = onClick)
    Column(
        control.padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        Icon(section.icon, null, Modifier.size(22.dp), tint = style.foreground)
        Text(stringResource(section.labelRes), style = MaterialTheme.typography.labelSmall,
            fontSize = if (LocalConfiguration.current.screenWidthDp < 375) 10.sp else 11.sp, lineHeight = 16.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            color = style.foreground, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun LibraryBrand(onHome: () -> Unit) {
    val brandInteraction = remember { MutableInteractionSource() }
    val style = libraryControlStyle(false, true, brandInteraction)
    val description = "OpenTV · ${stringResource(R.string.common_home)}"
    Row(
        Modifier.heightIn(min = 48.dp).libraryControl(style, brandInteraction, onClick = onHome)
            .semantics { contentDescription = description }.padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(OpenTvMark, null, Modifier.size(26.dp), tint = NavigationAccent)
        Text("OpenTV", style = MaterialTheme.typography.titleMedium, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-.6).sp)
    }
}

@Composable
fun OpenTvMasthead(
    playlistTitle: String?,
    canChoosePlaylist: Boolean,
    onHome: () -> Unit,
    onChoosePlaylist: () -> Unit,
) {
    Row(
        Modifier.statusBarsPadding().fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LibraryBrand(onHome)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            PlaylistSelector(playlistTitle ?: "—", Modifier.widthIn(max = 180.dp), canChoosePlaylist, onChoosePlaylist)
        }
    }
}

internal fun useLibraryRail(config: Configuration): Boolean =
    if (isTelevisionUiMode(config.uiMode)) config.screenWidthDp >= 800
    else config.screenWidthDp >= 960 && config.fontScale < 1.5f

/** A scrollable rail keeps every destination reachable on short TVs and at larger font scales. */
@Composable
internal fun LibraryRail(
    playlistTitle: String?,
    canChoosePlaylist: Boolean,
    hasActivePlaylist: Boolean,
    activeSection: DockSection?,
    onChoosePlaylist: () -> Unit,
    onSection: (DockSection) -> Unit,
    onBrowse: (Int) -> Unit,
    onDownloads: () -> Unit,
    onSettings: () -> Unit,
    downloadsActive: Boolean,
    settingsActive: Boolean,
) {
    val config = LocalConfiguration.current
    val tv = isTelevisionUiMode(config.uiMode)
    val width = if (tv && config.screenWidthDp < 900 && config.fontScale <= 1.1f) 192.dp else 216.dp
    Column(
        Modifier.width(width).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceContainerLow)
            .verticalScroll(rememberScrollState()).padding(start = if (tv) 24.dp else 14.dp, end = 14.dp, top = 18.dp, bottom = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LibraryBrand { onSection(DockSection.HOME) }
        PlaylistSelector(playlistTitle ?: "—", Modifier.fillMaxWidth(), canChoosePlaylist, onChoosePlaylist)
        DockSection.entries.forEach { section ->
            RailShortcut(
                section.icon, section.labelRes, enabled = section.enabled(hasActivePlaylist),
                active = section == activeSection && !downloadsActive && !settingsActive,
                role = section.role, primary = true, onClick = { onSection(section) },
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        RailShortcut(Icons.Outlined.LiveTv, R.string.browse_kind_live, enabled = hasActivePlaylist) { onBrowse(ChannelKind.LIVE) }
        RailShortcut(Icons.Outlined.Movie, R.string.common_movies, enabled = hasActivePlaylist) { onBrowse(ChannelKind.MOVIE) }
        RailShortcut(Icons.Outlined.VideoLibrary, R.string.common_series, enabled = hasActivePlaylist) { onBrowse(ChannelKind.SERIES) }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        RailShortcut(Icons.Outlined.Download, R.string.common_downloads, active = downloadsActive, onClick = onDownloads)
        RailShortcut(Icons.Outlined.Settings, R.string.common_settings, active = settingsActive, onClick = onSettings)
    }
}

@Composable
private fun RailShortcut(
    icon: ImageVector,
    label: Int,
    enabled: Boolean = true,
    active: Boolean = false,
    role: Role = Role.Button,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val style = libraryControlStyle(active, enabled, interaction)
    val config = LocalConfiguration.current
    // Keep the five destinations and the three catalog shortcuts together on a 540dp TV.
    val compact = isTelevisionUiMode(config.uiMode) && (config.screenHeightDp < 720 || !primary)
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (compact) 36.dp else 48.dp)
            .libraryControl(style, interaction, enabled, active, role, onClick = onClick)
            .padding(horizontal = if (compact) 10.dp else 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = style.foreground)
        Text(stringResource(label), style = MaterialTheme.typography.labelLarge, color = if (active) MaterialTheme.colorScheme.onSurface else style.foreground)
    }
}
