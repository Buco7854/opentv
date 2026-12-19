package com.buco7854.opentv.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.buco7854.opentv.R
import com.buco7854.opentv.core.model.ChannelKind
import com.buco7854.opentv.source.CatalogItem
import com.buco7854.opentv.source.encode
import com.buco7854.opentv.ui.components.OtvProgressBar
import com.buco7854.opentv.ui.components.OtvTextButton
import com.buco7854.opentv.ui.components.RequestInitialFocusOnTv
import com.buco7854.opentv.ui.components.WatchProgressBar
import com.buco7854.opentv.ui.components.focusHighlight
import com.buco7854.opentv.ui.components.kindLabel
import com.buco7854.opentv.ui.details.episodeTag
import com.buco7854.opentv.ui.details.formatDuration
import com.buco7854.opentv.ui.theme.NavigationAccent
import kotlinx.coroutines.launch

private val Tile = RoundedCornerShape(12.dp)
private val Backdrop = Color(0xFF0D0E11)
private val Scrim = Color.White.copy(alpha = .14f)
private val TileColors = listOf(0xFF962F26, 0xFF205A92, 0xFF93532B, 0xFF166960, 0xFF734182, 0xFF414486)
    .map { Color(it) }

@Composable
internal fun HomeShowcase(
    feed: HomeFeed,
    onSearch: () -> Unit,
    onLive: () -> Unit,
    onPlay: (CatalogItem) -> Unit,
    onOpen: (CatalogItem) -> Unit,
    onFavorite: (CatalogItem, Boolean) -> Unit,
    onRetry: () -> Unit,
    onSignIn: () -> Unit,
) = key(feed.source.encode()) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = maxWidth
        val wide = width >= 640.dp
        val inset = if (wide) 32.dp else 20.dp
        val gap = if (wide) 18.dp else 12.dp
        val available = width - inset * 2
        val featured = feed.featured
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            Box(Modifier.fillMaxWidth()) {
                if (featured.isNotEmpty()) {
                    val pager = rememberPagerState(pageCount = { featured.size })
                    val scope = rememberCoroutineScope()
                    HorizontalPager(
                        state = pager,
                        key = { featured[it].item.ref.homeKey },
                        modifier = Modifier.fillMaxWidth(),
                    ) { index ->
                        val title = featured[index]
                        val item = title.item
                        Hero(
                            title = title, wide = wide, inset = inset, selected = pager.currentPage == index,
                            favorite = feed.favorites?.contains(item.ref.homeKey)?.takeUnless { item.kind == ChannelKind.SERIES },
                            onPlay = { onPlay(item) },
                            onDetails = { if (item.kind == ChannelKind.LIVE) onLive() else onOpen(item) },
                            onFavorite = { onFavorite(item, it) },
                        )
                    }
                    if (featured.size > 1) {
                        Row(
                            Modifier.align(if (wide) Alignment.BottomEnd else Alignment.BottomCenter)
                                .padding(horizontal = inset, vertical = 4.dp),
                        ) {
                            repeat(featured.size) { i ->
                                val active = pager.currentPage == i
                                Box(
                                    Modifier.size(44.dp).focusHighlight(CircleShape).clip(CircleShape)
                                        .clickable(
                                            role = Role.Button,
                                            onClickLabel = stringResource(R.string.home_featured, i + 1),
                                            onClick = { scope.launch { pager.animateScrollToPage(i) } },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        Modifier.size(if (active) 24.dp else 7.dp, 7.dp)
                                            .background(Color.White.copy(alpha = if (active) 1f else .5f), CircleShape),
                                    )
                                }
                            }
                        }
                    }
                }
                val searchInk = if (featured.isEmpty()) MaterialTheme.colorScheme.onSurface else Color.White
                Row(
                    Modifier.padding(horizontal = inset, vertical = 12.dp).widthIn(max = 370.dp)
                        .fillMaxWidth().heightIn(min = 46.dp).focusHighlight(CircleShape).clip(CircleShape)
                        .background(if (featured.isEmpty()) MaterialTheme.colorScheme.surfaceContainer else Color.Black.copy(alpha = .42f))
                        .border(1.dp, searchInk.copy(alpha = .18f), CircleShape)
                        .clickable(role = Role.Button, onClick = onSearch)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Search, contentDescription = null, tint = searchInk, modifier = Modifier.size(19.dp))
                    Text(stringResource(R.string.home_search), color = searchInk, style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (feed.loading && featured.isEmpty()) OtvProgressBar(Modifier.fillMaxWidth())
            if (feed.recent.isNotEmpty()) {
                var expanded by rememberSaveable { mutableStateOf(false) }
                val count = if (wide) 4 else 2
                val tileWidth = if (wide) (available - gap * 3) / 4 else (available * .66f).coerceAtMost(290.dp)
                RowHeading(
                    stringResource(R.string.home_continue), inset,
                    if (feed.recent.size > 1) stringResource(if (expanded) R.string.common_collapse else R.string.home_view_all) else null,
                ) { expanded = !expanded }
                if (expanded) {
                    feed.recent.chunked(count).forEach { entries ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = inset, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(gap)) {
                            entries.forEach { entry ->
                                ResumeCard(entry, (available - gap * (count - 1)) / count) { onPlay(entry.item) }
                            }
                        }
                    }
                } else {
                    LazyRow(contentPadding = PaddingValues(horizontal = inset), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        items(feed.recent, key = { it.item.ref.homeKey }) { entry ->
                            ResumeCard(entry, tileWidth) { onPlay(entry.item) }
                        }
                    }
                }
            }
            if (feed.live.isNotEmpty()) {
                RowHeading(stringResource(R.string.home_on_now), inset, stringResource(R.string.home_guide), onLive)
                val widthPerChannel = if (wide) ((available - gap * 5) / 6).coerceAtLeast(132.dp) else 136.dp
                LazyRow(contentPadding = PaddingValues(horizontal = inset), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    items(feed.live, key = { it.ref.homeKey }) { item ->
                        LiveCard(item, widthPerChannel, feed.favorites?.contains(item.ref.homeKey) == true) { onPlay(item) }
                    }
                }
            }
            if (feed.signedOut || (feed.failed && !feed.loading && featured.isEmpty())) {
                Column(Modifier.padding(horizontal = inset, vertical = 12.dp)) {
                    Text(stringResource(if (feed.signedOut) R.string.source_signed_out_title else R.string.source_load_failed))
                    OtvTextButton(onClick = if (feed.signedOut) onSignIn else onRetry) {
                        Text(stringResource(if (feed.signedOut) R.string.hub_sign_in_again else R.string.common_retry))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Hero(
    title: HomeTitle,
    wide: Boolean,
    inset: Dp,
    selected: Boolean,
    favorite: Boolean?,
    onPlay: () -> Unit,
    onDetails: () -> Unit,
    onFavorite: (Boolean) -> Unit,
) {
    val item = title.item
    val isLive = item.kind == ChannelKind.LIVE
    val focus = remember { FocusRequester() }
    if (selected) RequestInitialFocusOnTv(focus)
    Box(
        Modifier.fillMaxWidth().heightIn(min = if (wide) 386.dp else 368.dp)
            .background(Brush.linearGradient(listOf(Color(0xFF572E22), Backdrop))),
        contentAlignment = if (wide) Alignment.CenterStart else Alignment.BottomCenter,
    ) {
        if (!item.imageUrl.isNullOrBlank()) {
            AsyncImage(
                model = item.imageUrl, contentDescription = null,
                contentScale = if (isLive) ContentScale.Fit else ContentScale.Crop,
                alignment = androidx.compose.ui.BiasAlignment(0f, -.6f),
                modifier = Modifier.matchParentSize().then(if (wide) Modifier.padding(start = 180.dp) else Modifier),
            )
        }
        Box(
            Modifier.matchParentSize()
                .background(Brush.verticalGradient(0f to Color.Black.copy(alpha = .44f),
                    .32f to Color.Transparent, .68f to Backdrop.copy(alpha = .73f), 1f to Backdrop))
                .then(if (wide) Modifier.background(Brush.horizontalGradient(
                    0f to Backdrop, .48f to Backdrop.copy(alpha = .76f), 1f to Color.Transparent)) else Modifier),
        )
        Column(
            Modifier.fillMaxWidth(if (wide) .62f else 1f)
                .padding(start = inset, end = inset, top = if (wide) 84.dp else 148.dp, bottom = 54.dp),
            horizontalAlignment = if (wide) Alignment.Start else Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(item.title, fontWeight = FontWeight.Bold, color = Color.White,
                fontSize = if (wide) 38.sp else 30.sp, lineHeight = if (wide) 44.sp else 34.sp,
                letterSpacing = (-1).sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                textAlign = if (wide) TextAlign.Start else TextAlign.Center)
            val context = listOfNotNull(
                item.airDate?.take(4)?.takeIf { it.length == 4 && it.all(Char::isDigit) },
                episodeTag(item) ?: item.genre ?: kindLabel(item.kind),
                title.remainingMs?.let { timeLeft(it) } ?: item.durationSecs?.takeIf { it > 0 }?.let(::formatDuration),
            )
            Text(context.joinToString("   ·   "), style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = .9f),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (wide && !title.description.isNullOrBlank()) {
                Text(title.description, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge, color = Color.White.copy(alpha = .86f))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(9.dp, if (wide) Alignment.Start else Alignment.CenterHorizontally)) {
                HeroAction(
                    stringResource(if (title.remainingMs != null) R.string.common_resume else R.string.common_play),
                    Modifier.focusRequester(focus), primary = true, onClick = onPlay,
                ) { Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp)) }
                HeroAction(stringResource(if (isLive) R.string.home_guide else R.string.home_details), onClick = onDetails) {
                    Icon(Icons.Outlined.Info, null, Modifier.size(19.dp))
                }
                if (favorite != null) {
                    Box(
                        Modifier.size(48.dp).focusHighlight(CircleShape).clip(CircleShape).background(Scrim)
                            .clickable(role = Role.Button) { onFavorite(!favorite) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (favorite) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
                            stringResource(if (favorite) R.string.common_remove_favorite else R.string.common_add_favorite),
                            tint = if (favorite) Color(0xFFFF9575) else Color.White,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroAction(
    label: String, modifier: Modifier = Modifier, primary: Boolean = false,
    onClick: () -> Unit, icon: @Composable () -> Unit,
) {
    Row(
        modifier.heightIn(min = 48.dp).focusHighlight(CircleShape).clip(CircleShape)
            .background(if (primary) Color.White else Scrim)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 15.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides if (primary) Backdrop else Color.White) {
            icon()
            Text(label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun RowHeading(label: String, inset: Dp, action: String?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = inset, end = inset, top = 14.dp, bottom = 5.dp).heightIn(min = 46.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(label, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold, letterSpacing = (-.6).sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (action != null) {
            Row(
                Modifier.focusHighlight(Tile).clip(Tile).clickable(role = Role.Button, onClick = onClick)
                    .heightIn(min = 46.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(action, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp), tint = NavigationAccent)
            }
        }
    }
}

@Composable
private fun timeLeft(ms: Long): String =
    stringResource(R.string.home_left, formatDuration(((ms + 59_999) / 60_000).toInt() * 60))

@Composable
private fun ResumeCard(title: HomeTitle, width: Dp, onClick: () -> Unit) {
    val item = title.item
    Column(
        Modifier.width(width).focusHighlight(Tile).clip(Tile).clickable(role = Role.Button, onClick = onClick),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(Tile)
                .background(Brush.linearGradient(listOf(Color(0xFF393D49), Backdrop))),
            contentAlignment = Alignment.Center,
        ) {
            if (item.imageUrl.isNullOrBlank()) {
                Icon(Icons.Outlined.Movie, null, Modifier.size(36.dp), tint = Color.White.copy(alpha = .35f))
            } else {
                AsyncImage(item.imageUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Box(
                Modifier.align(Alignment.BottomStart).padding(10.dp).size(32.dp)
                    .background(Color.Black.copy(alpha = .62f), CircleShape).border(1.dp, Scrim, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp), tint = Color.White)
            }
            item.progress?.let { WatchProgressBar(it, Modifier.align(Alignment.BottomCenter).fillMaxWidth()) }
        }
        Text(item.title, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(listOfNotNull(episodeTag(item), title.remainingMs?.let { timeLeft(it) }).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun LiveCard(item: CatalogItem, width: Dp, favorite: Boolean, onPlay: () -> Unit) {
    val color = TileColors[item.title.hashCode().mod(TileColors.size)]
    Column(
        Modifier.width(width).focusHighlight(Tile).clip(Tile).background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(role = Role.Button, onClick = onPlay),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1.95f)
                .background(Brush.linearGradient(listOf(color, color.copy(alpha = .67f)))),
            contentAlignment = Alignment.Center,
        ) {
            if (item.imageUrl.isNullOrBlank()) {
                Icon(Icons.Outlined.LiveTv, null, tint = Color.White)
            } else {
                AsyncImage(item.imageUrl, contentDescription = null, modifier = Modifier.fillMaxSize().padding(13.dp),
                    contentScale = ContentScale.Fit)
            }
            if (favorite) Icon(Icons.Rounded.Favorite, null,
                Modifier.align(Alignment.TopEnd).padding(7.dp).size(14.dp), tint = Color.White)
        }
        Column(Modifier.padding(10.dp)) {
            Text(item.nowAiring?.title ?: item.title, style = MaterialTheme.typography.titleSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (item.nowAiring != null) item.title else item.group ?: kindLabel(item.kind),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
